# Read-only audit of MySQL fragment identities and ES text against the frozen labels.
param(
    [int]$ExpectedActiveCount = 537,
    [string]$IndexName = ''
)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
. ./scripts/local-stack-common.ps1
Import-LocalEnvironment -RejectPlaceholders
Assert-LocalMutationTargets
if([string]::IsNullOrWhiteSpace($IndexName)){
    $IndexName = if(-not [string]::IsNullOrWhiteSpace($env:RAG_AI_KNOWLEDGE_INDEX)){
        $env:RAG_AI_KNOWLEDGE_INDEX.Trim()
    } else {
        'legal_knowledge_index_v2'
    }
}
$env:PYTHONUTF8='1'
$client=(Resolve-Path .local/mysql/mysql-8.4.10-winx64/bin/mysql.exe).Path
$userArg='--user='+$env:DB_USERNAME
$sql="SELECT id, document_version_id, HEX(article_no), content_sha256 FROM kb_chunk_ref WHERE status='ACTIVE' ORDER BY id; SELECT COUNT(*) FROM qa_answer;"
$raw=@(Invoke-WithMySqlClientEnvironment -Password $env:DB_PASSWORD -Action {
    $sql | & $client --no-defaults --protocol=TCP --host=127.0.0.1 --port=3306 $userArg --batch --skip-column-names legal_contract_assistant 2>$null
    if($LASTEXITCODE){throw 'audit query failed'}
})
$expectedRows = $ExpectedActiveCount + 1
if($raw.Count -ne $expectedRows){throw "expected $ExpectedActiveCount rows and one count, got $($raw.Count)"}
$db=@{}
if($ExpectedActiveCount -gt 0){
    foreach($row in $raw[0..($ExpectedActiveCount - 1)]){
        $id, $version, $article, $digest = $row -split "\t"
        $db[[int]$id] = @([int]$version, $article, $digest)
    }
}
function Get-UpperHex([byte[]]$bytes){ [BitConverter]::ToString($bytes).Replace('-','') }
$endpoint="http://127.0.0.1:9200/$IndexName/_search"
$searchBody=@{
    size=1000
    _source=@('chunk_ref_id','document_version_id','article_no','content','source_title','document_status')
    query=@{
        term=@{
            document_status='PUBLISHED'
        }
    }
}|ConvertTo-Json -Depth 5 -Compress
$resp=Invoke-WebRequest -UseBasicParsing -Method Post -Uri $endpoint -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($searchBody)) -TimeoutSec 15
$hits=([Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())|ConvertFrom-Json).hits
$sha=[Security.Cryptography.SHA256]::Create()
$docs=@{}
foreach($hit in $hits.hits){
    $d=$hit._source
    $id=[int]$d.chunk_ref_id
    $hash=Get-UpperHex ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($d.content)))
    $number=Get-UpperHex ([Text.Encoding]::UTF8.GetBytes($d.article_no))
    if(!$db.ContainsKey($id) -or $docs.ContainsKey($id) -or $d.document_status -cne 'PUBLISHED' -or
       $db[$id][0] -ne $d.document_version_id -or $db[$id][1] -ne $number -or $db[$id][2] -ne $hash){
        throw "MySQL / ES mismatch at $id"
    }
    $docs[$id]=$d
}
$sha.Dispose()
if($docs.Count -ne $ExpectedActiveCount -or $hits.total.value -ne $ExpectedActiveCount){throw "index size mismatch: docs=$($docs.Count), total=$($hits.total.value), expected=$ExpectedActiveCount"}
$cases=(Get-Content -Raw -Encoding UTF8 eval/labor_law_eval_v1.json|ConvertFrom-Json).cases
$labels=0
foreach($case in $cases){
    for($i=0;$i -lt $case.expectedChunkIds.Count;$i++){
        $doc=$docs[[int]$case.expectedChunkIds[$i]]
        if($null -eq $doc){throw "missing chunk id $($case.expectedChunkIds[$i]) for $($case.id)"}
        $label=$case.expectedArticles[$i]
        if($label.sourceTitle -cne $doc.source_title -or $label.articleNo -cne $doc.article_no -or
           $label.documentVersionId -ne $doc.document_version_id){throw "label mismatch: $($case.id)"}
        $labels++
    }
}
"verified $($docs.Count) active/published chunks in $IndexName, $labels labels, $($cases.Count) cases; primary qa_answer count=$($raw[-1])"
