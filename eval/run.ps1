param(
  [Parameter(Mandatory=$true)][ValidateSet('retrieval','e2e','regression')][string]$Mode,
  [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9_-]{1,64}$')][string]$Run
)
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$out=Join-Path $PSScriptRoot "runs/$Run"
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.Encoding]::UTF8
$OutputEncoding=[Text.Encoding]::UTF8
. ./scripts/local-stack-common.ps1
if ($PSVersionTable.PSVersion.Major -ne 5) { throw 'requires Windows PowerShell' }
Import-LocalEnvironment -RejectPlaceholders
Assert-ZhipuLocalContract
Assert-LocalMutationTargets
$env:PYTHONUTF8='1'
if($Mode -eq 'retrieval'){
  python -B eval/evaluate.py retrieval $out
  exit $LASTEXITCODE
}
$base=(Resolve-Path '.local/mysql/mysql-8.4.10-winx64').Path
$bin=Join-Path $base 'bin'
$jarDir=if($Mode -eq 'regression'){'backend/target/regression'}else{'backend/target'}
$jar=(Get-Item "$jarDir/*.jar").FullName
$target=(Resolve-Path 'backend/target').Path
$stage=Join-Path $target ('hybrid-e2e-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
$data=Join-Path $stage 'data'
$port=13307
$address='http://127.0.0.1:18081'
$es='http://127.0.0.1:9200/legal_knowledge_index_v1'
Assert-PortAvailable -HostName '127.0.0.1' -Port 13307 -Component 'test MySQL'
Assert-PortAvailable -HostName '127.0.0.1' -Port 18081 -Component 'test backend'
$mysqlArgs=@('--no-defaults','--protocol=TCP','--host=127.0.0.1','--port=13307','--user=root','--connect-expired-password','--default-character-set=utf8mb4','--batch','--skip-column-names')
$mysqlPass='T!9'+[guid]::NewGuid().ToString('N')
$dumpFile=Join-Path $stage 'knowledge.sql'
$step='check index'
$before=Invoke-RestMethod "$es/_stats/docs" -TimeoutSec 10
function Query-Stage([string]$statement,[string]$pwdValue) {
  Invoke-WithMySqlClientEnvironment -Password $pwdValue -Action {
    $result=$statement | & "$bin\mysql.exe" @mysqlArgs 2>$null
    if ($LASTEXITCODE -ne 0) {throw 'isolated query failed'}
    $result
  }
}
$backend=$db=$dbServer=$null
$completed=$false
try {
  $step='snapshot knowledge'
  $dbUserArg='--user='+$env:DB_USERNAME
  Invoke-WithMySqlClientEnvironment -Password $env:DB_PASSWORD -Action {
    & "$bin\mysqldump.exe" --no-defaults --protocol=TCP --host=127.0.0.1 --port=3306 $dbUserArg --no-create-info --single-transaction --skip-triggers --skip-lock-tables --skip-add-locks --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 "--result-file=$dumpFile" legal_contract_assistant kb_document kb_document_version kb_ingestion_job kb_chunk_ref 2>$null
    if ($LASTEXITCODE -ne 0){throw 'read-only dump failed'}
  }
  $step='mysql init'
  $dbArgs=@('--no-defaults',"--basedir=$base","--datadir=$data",'--console','--mysqlx=OFF','--skip-log-bin')
  $init=New-Object Diagnostics.ProcessStartInfo
  $init.FileName="$bin\mysqld.exe"
  $init.Arguments=($dbArgs -join ' ')+' --initialize'
  $init.WorkingDirectory=$stage
  $init.UseShellExecute=$false
  $init.CreateNoWindow=$true
  $init.RedirectStandardError=$true
  $proc=[Diagnostics.Process]::Start($init)
  $res=$proc.StandardError.ReadToEnd()
  $proc.WaitForExit()
  if($proc.ExitCode -ne 0 -or $res -notmatch 'temporary password is generated for root@localhost: (\S+)'){throw 'MySQL init failed'}
  $tempPass=$Matches[1]
  $step='mysql start'
  $db=Start-Process -FilePath "$bin\mysqld.exe" -ArgumentList ($dbArgs+@('--port=13307','--bind-address=127.0.0.1')) -WorkingDirectory $stage -WindowStyle Hidden -PassThru -RedirectStandardError "$stage\db.err" -RedirectStandardOutput "$stage\db.log"
  $handle=$db.SafeHandle
  $listener=$null
  for($i=0;$i -lt 30 -and !$listener;$i++){
    Start-Sleep -Milliseconds 500
    if($db.HasExited){throw 'isolated mysql stopped'}
    $listener=Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $port -State Listen -ErrorAction SilentlyContinue
  }
  if(!$listener){throw 'no mysql listener'}
  $child=Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
  if(($child.ProcessId -ne $db.Id -and $child.ParentProcessId -ne $db.Id) -or !$child.CommandLine.Contains($data)){throw 'unexpected db identity'}
  $dbServer=Get-Process -Id $child.ProcessId
  $serverHandle=$dbServer.SafeHandle
  $step='stage credentials'
  Query-Stage "ALTER USER 'root'@'localhost' IDENTIFIED BY '$mysqlPass';CREATE DATABASE legal_contract_assistant CHARACTER SET utf8mb4;" $tempPass
  $tempPass=$null
  $env:DB_URL=$env:DB_URL.Replace('127.0.0.1:3306/','127.0.0.1:13307/')
  if($env:DB_URL -notlike 'jdbc:mysql://127.0.0.1:13307/legal_contract_assistant*'){throw 'wrong isolated URL'}
  $env:DB_USERNAME='root'
  $env:DB_PASSWORD=$mysqlPass
  $env:LOCAL_KNOWLEDGE_IMPORT_ENABLED='false'
  $env:RAG_RETRIEVAL_MODE='hybrid'
  $env:RAG_RETRIEVAL_MAX_CHUNKS_PER_VERSION='3'
  $env:RAG_QA_TOP_K='5'
  $env:RAG_QA_MIN_SCORE='0.55'
  $step='backend start'
  $java=(Get-Command java.exe).Source
  $backend=Invoke-WithBackendEnvironment -Action {
    Start-Process -FilePath $java -ArgumentList @('-jar',$jar,'--server.address=127.0.0.1','--server.port=18081','--spring.flyway.enabled=true','--spring.sql.init.mode=never','--spring.flyway.clean-disabled=true') -WindowStyle Hidden -PassThru -WorkingDirectory $stage -RedirectStandardOutput "$stage\app.log" -RedirectStandardError "$stage\app.err"
  }
  $backendHandle=$backend.SafeHandle
  for($i=0;$i -lt 100;$i++){
    if($backend.HasExited){throw 'test backend stopped'}
    try{$health=Invoke-RestMethod "$address/api/health" -TimeoutSec 3; if($health.data.status -eq 'ok'){break}}catch{}
    Start-Sleep -Milliseconds 500
  }
  if($health.data.status -ne 'ok'){throw 'missing health'}
  if((Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort 18081 -State Listen).OwningProcess -ne $backend.Id){throw 'unexpected backend'}
  $step='restore knowledge'
  $restore=Invoke-WithMySqlClientEnvironment -Password $mysqlPass -Action {
    Start-Process -FilePath "$bin\mysql.exe" -ArgumentList ($mysqlArgs+@('legal_contract_assistant')) -WorkingDirectory $stage -WindowStyle Hidden -PassThru -Wait -RedirectStandardInput $dumpFile -RedirectStandardError "$stage\restore.err" -RedirectStandardOutput "$stage\restore.out"
  }
  if($restore.ExitCode -ne 0){throw 'isolated restore failed'}
  $check=Query-Stage 'USE legal_contract_assistant; SELECT COUNT(*) FROM kb_chunk_ref;' $mysqlPass
  if($check -ne 534){throw 'invalid count'}
  "PS 5.1 | test MySQL=$port | test backend=18081 | kb_chunk_ref=$check | ES=legal_knowledge_index_v1"
  $step='isolated QA evaluation'
  $env:EVAL_STAGE_PASSWORD=$mysqlPass
  $env:EVAL_ISOLATED='18081:13307'
  if($Mode -eq 'regression'){
    $step='verify knowledge views'
    foreach($path in @('knowledge/documents','knowledge/chunk-refs','admin/knowledge/documents')){
      $headers=@{}
      if($path.StartsWith('admin/')){$headers['X-Admin-Token']=$env:VITE_ADMIN_API_TOKEN}
      $page=Invoke-RestMethod "$address/api/$path" -Headers $headers -TimeoutSec 10
      if(!$page.data.records.Count){throw 'empty knowledge view'}
      "GET $path total=$($page.data.total)"
    }
    $step='isolated regression'
  }
  python -B eval/evaluate.py $Mode $out
  if($LASTEXITCODE -ne 0){throw 'QA evaluation failed'}
  $completed=$true
}catch{
  "stage failure: $step; line=$($_.InvocationInfo.ScriptLineNumber); type=$($_.Exception.GetType().Name)"
}finally{
  $env:EVAL_STAGE_PASSWORD=$null
  if($backend -and !$backend.HasExited){$backend.Kill();$backend.WaitForExit(8000)|Out-Null}
  if($dbServer -and !$dbServer.HasExited){
    try{Query-Stage 'SHUTDOWN;' $mysqlPass}catch{}
    if(!$dbServer.WaitForExit(10000)){$dbServer.Kill()}
  }
  if($db -and !$db.HasExited -and !$db.WaitForExit(5000)){$db.Kill()}
  if(Test-Path "$stage\app.log"){
    Get-Content "$stage\app.log" -Encoding utf8 | ForEach-Object { if($_ -match 'retrieval mode=\w+ chunkIds=\[[0-9, ]*\]|chat attempt=\d+ (httpStatus=\d+ )?diagnostic=[A-Z_]+'){ $Matches[0] }}
  }
  $after=Invoke-RestMethod "$es/_stats/docs" -TimeoutSec 10
  "ES docs $($before._all.primaries.docs.count) -> $($after._all.primaries.docs.count)"
  $actual=(Resolve-Path -LiteralPath $stage).Path
  if((Split-Path -Parent $actual) -ne $target -or (Split-Path -Leaf $actual) -notmatch '^hybrid-e2e-[0-9a-f]{32}$' -or
     (Get-Item -LiteralPath $actual).LinkType -or (Get-ChildItem -LiteralPath $actual -Recurse -Force -Attributes ReparsePoint)){
    throw 'refusing unsafe cleanup'
  }
  if(($dbServer -and !$dbServer.HasExited) -or ($backend -and !$backend.HasExited)){throw 'test processes still active'}
  Remove-Item -LiteralPath $actual -Recurse -Force
  'temporary stage removed'
}
if(!$completed){exit 1}
