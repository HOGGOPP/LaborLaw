param(
  [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9_-]{1,64}$')][string]$RunId,
  [string[]]$Groups = @('G0','G1','G2','G3'),
  [string]$KnowledgeIndex = 'legal_knowledge_index_v2',
  [ValidateRange(1,2000)][int]$Bm25LongQueryThreshold = 80,
  [ValidateRange(1,100)][int]$Bm25LongQueryMinMatchPercent = 30,
  [string]$AsOfDate = '2026-12-26',
  [string]$BaseUrl = 'http://127.0.0.1:18081',
  [string]$ChatModel = 'glm-4.7',
  [string]$CaseIds = '',
  [bool]$SupportsAgentTrace = $true,
  [switch]$IncludeNonE2e,
  [switch]$SkipBackendStart,
  [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$OutputEncoding = [Text.UTF8Encoding]::new($false)
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)

if ($PSVersionTable.PSVersion.Major -ne 5) {
  throw 'requires Windows PowerShell 5.1'
}

$GroupMatrix = [ordered]@{
  'G0' = @{
    Label = 'Static Baseline'
    RAG_AGENT_ENABLED = 'false'
    RAG_AGENT_TOOLS_ENABLED = 'false'
    RAG_AGENT_BM25_LONG_QUERY_ENABLED = 'false'
  }
  'G1' = @{
    Label = '+BM25 Long Query Fix'
    RAG_AGENT_ENABLED = 'false'
    RAG_AGENT_TOOLS_ENABLED = 'false'
    RAG_AGENT_BM25_LONG_QUERY_ENABLED = 'true'
  }
  'G2' = @{
    Label = '+Plan-and-Execute'
    RAG_AGENT_ENABLED = 'true'
    RAG_AGENT_TOOLS_ENABLED = 'false'
    RAG_AGENT_BM25_LONG_QUERY_ENABLED = 'true'
  }
  'G3' = @{
    Label = '+Tool Use'
    RAG_AGENT_ENABLED = 'true'
    RAG_AGENT_TOOLS_ENABLED = 'true'
    RAG_AGENT_BM25_LONG_QUERY_ENABLED = 'true'
  }
}

foreach ($g in $Groups) {
  if (-not $GroupMatrix.Contains($g)) {
    throw "Unsupported group: $g (expected one of G0, G1, G2, G3)"
  }
}

function Get-Sha256Hex([string]$Path) {
  if (-not (Test-Path -LiteralPath $Path)) { return $null }
  return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Query-Stage([string]$BinDir, [string[]]$MysqlArgs, [string]$Statement, [string]$PwdValue) {
  Invoke-WithMySqlClientEnvironment -Password $PwdValue -Action {
    $result = $Statement | & "$BinDir\mysql.exe" @MysqlArgs 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'isolated query failed' }
    $result
  }
}

$runsBase = Join-Path $PSScriptRoot 'runs'
$runRoot = Join-Path $runsBase $RunId
$v2Path = Join-Path $PSScriptRoot 'labor_law_eval_v2.json'
$agentPath = Join-Path $PSScriptRoot 'agent_cases.json'
$v1Path = Join-Path $PSScriptRoot 'labor_law_eval_v1.json'
$jarFile = Get-ChildItem -Path 'backend/target/*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
$gitCommit = $null
try {
  $gitCommit = (git rev-parse HEAD 2>$null).Trim()
} catch {
  $gitCommit = $null
}

$runMeta = [ordered]@{
  runId = $RunId
  version = 'v2'
  groups = @($Groups)
  knowledgeIndex = $KnowledgeIndex
  chatModel = $ChatModel
  asOfDate = $AsOfDate
  baseUrl = $BaseUrl
  supportsAgentTrace = $SupportsAgentTrace
  bm25LongQueryThreshold = $Bm25LongQueryThreshold
  bm25LongQueryMinMatchPercent = $Bm25LongQueryMinMatchPercent
  caseIds = $CaseIds
  includeNonE2e = [bool]$IncludeNonE2e
  dryRun = [bool]$DryRun
  gitCommit = $gitCommit
  v1DatasetSha256 = Get-Sha256Hex $v1Path
  v2DatasetSha256 = Get-Sha256Hex $v2Path
  agentDatasetSha256 = Get-Sha256Hex $agentPath
  jarSha256 = if ($jarFile) { Get-Sha256Hex $jarFile.FullName } else { $null }
  startedUtc = (Get-Date).ToUniversalTime().ToString('o')
}

if ($DryRun) {
  Write-Output ("[DRY-RUN] runId={0} runRoot={1} index={2} model={3} asOfDate={4}" -f $RunId, $runRoot, $KnowledgeIndex, $ChatModel, $AsOfDate)
  foreach ($g in $Groups) {
    $cfg = $GroupMatrix[$g]
    $groupDir = Join-Path $runRoot $g
    Write-Output ("[DRY-RUN] {0} ({1}) -> {2} | RAG_AGENT_ENABLED={3} RAG_AGENT_TOOLS_ENABLED={4} RAG_AGENT_BM25_LONG_QUERY_ENABLED={5} THRESHOLD={6} MIN_MATCH={7} INDEX={8}" -f `
      $g, $cfg.Label, $groupDir, $cfg.RAG_AGENT_ENABLED, $cfg.RAG_AGENT_TOOLS_ENABLED, `
      $cfg.RAG_AGENT_BM25_LONG_QUERY_ENABLED, $Bm25LongQueryThreshold, $Bm25LongQueryMinMatchPercent, $KnowledgeIndex)
  }
  Write-Output ($runMeta | ConvertTo-Json -Depth 5)
  exit 0
}

if (Test-Path -LiteralPath $runRoot) {
  throw "Run directory already exists: $runRoot (choose a new RunId)"
}
New-Item -ItemType Directory -Path $runRoot -Force | Out-Null
$runMeta | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $runRoot 'run-meta.json') -Encoding UTF8

. ./scripts/local-stack-common.ps1
Import-LocalEnvironment -RejectPlaceholders
Assert-ZhipuLocalContract
Assert-LocalMutationTargets
$env:PYTHONUTF8 = '1'
$env:PYTHONPATH = 'eval'

$esUrl = "http://127.0.0.1:9200/$KnowledgeIndex"
$corpusSha = 'UNKNOWN'
try {
  $statsBefore = Invoke-RestMethod "$esUrl/_stats/docs" -TimeoutSec 10
  $esDocsBefore = $statsBefore._all.primaries.docs.count
  $corpusSearch = Invoke-RestMethod "$esUrl/_search?size=0" -TimeoutSec 10
  $corpusRaw = "{0}:{1}:{2}" -f $KnowledgeIndex, $esDocsBefore, $corpusSearch.hits.total.value
  $shaAlg = [Security.Cryptography.SHA256]::Create()
  try {
    $bytes = [Text.Encoding]::UTF8.GetBytes($corpusRaw)
    $corpusSha = ([BitConverter]::ToString($shaAlg.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
  } finally {
    $shaAlg.Dispose()
  }
} catch {
  throw "Unable to inspect ES index '$KnowledgeIndex' at $esUrl"
}
$env:EVAL_CORPUS_SHA256 = $corpusSha

function Invoke-EvalGroup([string]$GroupName, [string]$StageDir, [string]$RestoreDumpFile = '', [string]$MysqlBinDir = '', [string[]]$MysqlCliArgs = @(), [string]$MysqlPwd = '') {
  $cfg = $GroupMatrix[$GroupName]
  $groupDir = Join-Path $runRoot $GroupName
  New-Item -ItemType Directory -Path $groupDir -Force | Out-Null

  $env:RAG_AGENT_ENABLED = $cfg.RAG_AGENT_ENABLED
  $env:RAG_AGENT_TOOLS_ENABLED = $cfg.RAG_AGENT_TOOLS_ENABLED
  $env:RAG_AGENT_BM25_LONG_QUERY_ENABLED = $cfg.RAG_AGENT_BM25_LONG_QUERY_ENABLED
  $env:RAG_AGENT_BM25_LONG_QUERY_THRESHOLD = [string]$Bm25LongQueryThreshold
  $env:RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT = [string]$Bm25LongQueryMinMatchPercent
  $env:RAG_AI_KNOWLEDGE_INDEX = $KnowledgeIndex
  $env:RAG_AI_CHAT_MODEL = $ChatModel
  $env:RAG_RETRIEVAL_MODE = 'hybrid'
  $env:RAG_RETRIEVAL_MAX_CHUNKS_PER_VERSION = '3'
  $env:RAG_QA_TOP_K = '5'
  $env:RAG_QA_MIN_SCORE = '0.55'

  $pyArgs = @(
    '-B', 'eval/evaluate_v2.py', 'run', $groupDir,
    '--group', $GroupName,
    '--base-url', $BaseUrl,
    '--index', $KnowledgeIndex,
    '--model', $ChatModel,
    '--as-of-date', $AsOfDate,
    '--agent-enabled', $cfg.RAG_AGENT_ENABLED,
    '--tools-enabled', $cfg.RAG_AGENT_TOOLS_ENABLED,
    '--bm25-long-query-enabled', $cfg.RAG_AGENT_BM25_LONG_QUERY_ENABLED,
    '--supports-agent-trace', $SupportsAgentTrace.ToString().ToLowerInvariant()
  )
  if ($CaseIds) {
    $pyArgs += @('--case-ids', $CaseIds)
  }
  if ($IncludeNonE2e) {
    $pyArgs += '--include-non-e2e'
  }

  $backend = $null
  $completed = $false
  try {
    if (-not $SkipBackendStart) {
      if (-not $jarFile) { throw 'backend/target/*.jar not found' }
      Assert-PortAvailable -HostName '127.0.0.1' -Port 18081 -Component 'test backend'
      $java = (Get-Command java.exe).Source
      $backend = Invoke-WithBackendEnvironment -Action {
        Start-Process -FilePath $java `
          -ArgumentList @('-jar', $jarFile.FullName, '--server.address=127.0.0.1', '--server.port=18081', '--spring.flyway.enabled=true', '--spring.sql.init.mode=never', '--spring.flyway.clean-disabled=true') `
          -WindowStyle Hidden -PassThru -WorkingDirectory $StageDir `
          -RedirectStandardOutput "$groupDir\app.log" -RedirectStandardError "$groupDir\app.err"
      }
      $health = $null
      for ($i = 0; $i -lt 100; $i++) {
        if ($backend.HasExited) { throw "test backend stopped during $GroupName" }
        try {
          $health = Invoke-RestMethod "$BaseUrl/api/health" -TimeoutSec 3
          if ($health.data.status -eq 'ok') { break }
        } catch {}
        Start-Sleep -Milliseconds 500
      }
      if (-not $health -or $health.data.status -ne 'ok') {
        throw "backend health check failed for $GroupName"
      }
      if ($RestoreDumpFile -and $MysqlBinDir -and $MysqlPwd) {
        $kCount = Query-Stage $MysqlBinDir $MysqlCliArgs 'USE legal_contract_assistant; SELECT COUNT(*) FROM kb_chunk_ref;' $MysqlPwd
        if ([int]$kCount -eq 0) {
          $restore = Invoke-WithMySqlClientEnvironment -Password $MysqlPwd -Action {
            Start-Process -FilePath "$MysqlBinDir\mysql.exe" -ArgumentList ($MysqlCliArgs + @('legal_contract_assistant')) `
              -WorkingDirectory $StageDir -WindowStyle Hidden -PassThru -Wait `
              -RedirectStandardInput $RestoreDumpFile -RedirectStandardError "$StageDir\restore.err" -RedirectStandardOutput "$StageDir\restore.out"
          }
          if ($restore.ExitCode -ne 0) { throw 'isolated knowledge restore failed' }
          $kCount = Query-Stage $MysqlBinDir $MysqlCliArgs 'USE legal_contract_assistant; SELECT COUNT(*) FROM kb_chunk_ref;' $MysqlPwd
        }
        Write-Output "Isolated MySQL knowledge snapshot ready: kb_chunk_ref=$kCount"
        # Clear QA/generation rows before each group so every group starts from a clean slate without altering Flyway tables.
        $qaTables = Query-Stage $MysqlBinDir $MysqlCliArgs "SELECT table_name FROM information_schema.tables WHERE table_schema='legal_contract_assistant' AND (table_name LIKE 'qa_%' OR table_name='ai_generation_run');" $MysqlPwd
        if ($qaTables) {
          $deleteSql = 'SET FOREIGN_KEY_CHECKS=0; ' + ((@($qaTables) | ForEach-Object { "DELETE FROM legal_contract_assistant.``$_``;" }) -join ' ') + ' SET FOREIGN_KEY_CHECKS=1;'
          Query-Stage $MysqlBinDir $MysqlCliArgs $deleteSql $MysqlPwd | Out-Null
        }
      }
    }

    python @pyArgs
    if ($LASTEXITCODE -ne 0) {
      throw "evaluate_v2.py failed for group $GroupName (exit=$LASTEXITCODE)"
    }
    $completed = $true
  } finally {
    if ($backend -and -not $backend.HasExited) {
      $backend.Kill()
      $backend.WaitForExit(8000) | Out-Null
    }
  }
  if (-not $completed) { exit 1 }
}

if ($SkipBackendStart) {
  foreach ($g in $Groups) {
    Write-Output "=== Running $g ($($GroupMatrix[$g].Label)) against existing backend ==="
    Invoke-EvalGroup -GroupName $g -StageDir $runRoot
  }
} else {
  $base = (Resolve-Path '.local/mysql/mysql-8.4.10-winx64').Path
  $bin = Join-Path $base 'bin'
  $target = (Resolve-Path 'backend/target').Path
  $stage = Join-Path $target ('eval-v2-' + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $stage | Out-Null
  $data = Join-Path $stage 'data'
  $dumpFile = Join-Path $stage 'knowledge.sql'
  $mysqlPass = 'T!9' + [guid]::NewGuid().ToString('N')
  $mysqlArgs = @('--no-defaults','--protocol=TCP','--host=127.0.0.1','--port=13307','--user=root','--connect-expired-password','--default-character-set=utf8mb4','--batch','--skip-column-names')
  $db = $dbServer = $null
  $originalDbUrl = $env:DB_URL
  $originalDbUser = $env:DB_USERNAME
  $originalDbPass = $env:DB_PASSWORD
  try {
    Assert-PortAvailable -HostName '127.0.0.1' -Port 13307 -Component 'test MySQL'
    $dbUserArg = '--user=' + $env:DB_USERNAME
    Invoke-WithMySqlClientEnvironment -Password $env:DB_PASSWORD -Action {
      & "$bin\mysqldump.exe" --no-defaults --protocol=TCP --host=127.0.0.1 --port=3306 $dbUserArg `
        --no-create-info --single-transaction --skip-triggers --skip-lock-tables --skip-add-locks `
        --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 `
        "--result-file=$dumpFile" legal_contract_assistant kb_document kb_document_version kb_ingestion_job kb_chunk_ref 2>$null
      if ($LASTEXITCODE -ne 0) { throw 'read-only dump failed' }
    }
    $dbArgs = @('--no-defaults',"--basedir=$base","--datadir=$data",'--console','--mysqlx=OFF','--skip-log-bin')
    $init = New-Object Diagnostics.ProcessStartInfo
    $init.FileName = "$bin\mysqld.exe"
    $init.Arguments = ($dbArgs -join ' ') + ' --initialize'
    $init.WorkingDirectory = $stage
    $init.UseShellExecute = $false
    $init.CreateNoWindow = $true
    $init.RedirectStandardError = $true
    $proc = [Diagnostics.Process]::Start($init)
    $res = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    if ($proc.ExitCode -ne 0 -or $res -notmatch 'temporary password is generated for root@localhost: (\S+)') {
      throw 'MySQL init failed'
    }
    $tempPass = $Matches[1]
    $db = Start-Process -FilePath "$bin\mysqld.exe" -ArgumentList ($dbArgs + @('--port=13307','--bind-address=127.0.0.1')) `
      -WorkingDirectory $stage -WindowStyle Hidden -PassThru `
      -RedirectStandardError "$stage\db.err" -RedirectStandardOutput "$stage\db.log"
    $listener = $null
    for ($i = 0; $i -lt 30 -and -not $listener; $i++) {
      Start-Sleep -Milliseconds 500
      if ($db.HasExited) { throw 'isolated mysql stopped' }
      $listener = Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort 13307 -State Listen -ErrorAction SilentlyContinue
    }
    if (-not $listener) { throw 'no mysql listener on 13307' }
    $child = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
    $dbServer = Get-Process -Id $child.ProcessId
    Query-Stage $bin $mysqlArgs "ALTER USER 'root'@'localhost' IDENTIFIED BY '$mysqlPass';CREATE DATABASE legal_contract_assistant CHARACTER SET utf8mb4;" $tempPass
    $tempPass = $null

    $env:DB_URL = $originalDbUrl.Replace('127.0.0.1:3306/', '127.0.0.1:13307/')
    $env:DB_USERNAME = 'root'
    $env:DB_PASSWORD = $mysqlPass
    $env:LOCAL_KNOWLEDGE_IMPORT_ENABLED = 'false'
    $env:EVAL_STAGE_PASSWORD = $mysqlPass
    $env:EVAL_ISOLATED = '18081:13307'

    foreach ($g in $Groups) {
      Write-Output "=== Running $g ($($GroupMatrix[$g].Label)) ==="
      Invoke-EvalGroup -GroupName $g -StageDir $stage -RestoreDumpFile $dumpFile -MysqlBinDir $bin -MysqlCliArgs $mysqlArgs -MysqlPwd $mysqlPass
    }
  } finally {
    $env:EVAL_STAGE_PASSWORD = $null
    $env:EVAL_ISOLATED = $null
    $env:DB_URL = $originalDbUrl
    $env:DB_USERNAME = $originalDbUser
    $env:DB_PASSWORD = $originalDbPass
    if ($dbServer -and -not $dbServer.HasExited) {
      try { Query-Stage $bin $mysqlArgs 'SHUTDOWN;' $mysqlPass } catch {}
      if (-not $dbServer.WaitForExit(10000)) { $dbServer.Kill() }
    }
    if ($db -and -not $db.HasExited -and -not $db.WaitForExit(5000)) { $db.Kill() }
    $actual = (Resolve-Path -LiteralPath $stage).Path
    if ((Split-Path -Parent $actual) -eq $target -and (Split-Path -Leaf $actual) -match '^eval-v2-[0-9a-f]{32}$') {
      Remove-Item -LiteralPath $actual -Recurse -Force
    }
  }
}

$statsAfter = Invoke-RestMethod "$esUrl/_stats/docs" -TimeoutSec 10
Write-Output ("ES docs {0} -> {1}" -f $esDocsBefore, $statsAfter._all.primaries.docs.count)

python -B eval/evaluate_v2.py ablation $runRoot --run-id $RunId
if ($LASTEXITCODE -ne 0) {
  throw "ablation aggregation failed (exit=$LASTEXITCODE)"
}
