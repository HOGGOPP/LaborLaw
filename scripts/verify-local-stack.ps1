$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

function Invoke-MySqlQuery([string]$Sql) {
    $mysqlClient = Assert-UnderLocalRoot((Join-Path $script:LocalRoot `
        'mysql/mysql-8.4.10-winx64/bin/mysql.exe'))
    if (-not (Test-Path -LiteralPath $mysqlClient -PathType Leaf)) {
        throw 'Project-local MySQL client is missing.'
    }
    $arguments = @(
        '--protocol=TCP',
        '--host=127.0.0.1',
        '--port=3306',
        "--user=$($env:DB_USERNAME)",
        '--database=legal_contract_assistant',
        '--batch',
        '--skip-column-names',
        '--silent'
    )
    return @(Invoke-WithMySqlClientEnvironment `
        -Password $env:DB_PASSWORD -Action {
            $result = @($Sql | & $mysqlClient $arguments 2>$null)
            if ($LASTEXITCODE -ne 0) {
                throw 'Project-local MySQL verification query failed.'
            }
            return $result
        })
}
function Get-SuccessfulFlywayVersions {
    return @(Invoke-MySqlQuery -Sql @'
SELECT version
FROM flyway_schema_history
WHERE success = 1 AND version IS NOT NULL
ORDER BY installed_rank;
'@ | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ })
}

function Get-PersistedChatModel([string]$PublicAnswerId) {
    if ($PublicAnswerId -cnotmatch '^[0-9A-HJKMNP-TV-Z]{26}$') {
        throw 'QA answer id is not a valid public ULID.'
    }
    $models = @(Invoke-MySqlQuery -Sql @"
SELECT run.model_name
FROM ai_generation_run run
JOIN qa_answer answer_record
    ON answer_record.id = run.answer_id
WHERE answer_record.public_id = '$PublicAnswerId'
ORDER BY run.id DESC
LIMIT 1;
"@ | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ })
    if ($models.Count -ne 1) {
        throw 'QA generation did not persist exactly one current chat model.'
    }
    return $models[0]
}

function Get-LocalImportState {
    return @(Invoke-MySqlQuery -Sql @"
SELECT CONCAT_WS('|',
    ld.group_code,
    ld.id,
    link.document_id,
    d.current_version_id,
    d.status,
    v.id,
    v.validity_status,
    v.review_status,
    v.content_sha256,
    j.id,
    j.job_key,
    j.status,
    j.chunks_total,
    j.chunks_indexed,
    (SELECT COUNT(*) FROM kb_document_version all_versions
        WHERE all_versions.document_id = d.id),
    (SELECT COUNT(*) FROM kb_ingestion_job all_jobs
        JOIN kb_document_version job_version
            ON job_version.id = all_jobs.document_version_id
        WHERE job_version.document_id = d.id),
    (SELECT COUNT(*) FROM kb_chunk_ref all_chunks
        JOIN kb_document_version chunk_version
            ON chunk_version.id = all_chunks.document_version_id
        WHERE chunk_version.document_id = d.id),
    (SELECT COUNT(*) FROM kb_chunk_ref active_chunks
        WHERE active_chunks.document_version_id = v.id
          AND active_chunks.status = 'ACTIVE'))
FROM legal_document ld
JOIN kb_legacy_import_link link
    ON link.legacy_document_id = ld.id
JOIN kb_document d
    ON d.id = link.document_id
JOIN kb_document_version v
    ON v.id = d.current_version_id
   AND v.document_id = d.id
JOIN kb_ingestion_job j
    ON j.document_version_id = v.id
   AND j.status = 'SUCCEEDED'
WHERE ld.group_code LIKE 'local-json:%'
  AND d.status = 'PUBLISHED'
  AND v.validity_status = 'EFFECTIVE'
  AND v.review_status = 'APPROVED'
  AND j.chunks_total = j.chunks_indexed
  AND j.chunks_indexed = (
      SELECT COUNT(*) FROM kb_chunk_ref current_chunks
      WHERE current_chunks.document_version_id = v.id
        AND current_chunks.status = 'ACTIVE')
ORDER BY ld.group_code;
"@ | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ })
}

function Invoke-LocalKnowledgeImport {
    return Invoke-RequiredRestMethod -Boundary 'Local knowledge reimport' `
        -Parameters @{
            Uri = 'http://127.0.0.1:8080/api/admin/local/knowledge/import'
            Method = 'Post'
            Headers = @{ 'X-Admin-Token' = $env:ADMIN_API_TOKEN }
            TimeoutSec = 1800
        }
}

function Assert-LocalKnowledgeImport(
    [object]$Response,
    [string[]]$ExpectedSourceKeys
) {
    if ($Response.code -ne 0) {
        throw 'Local knowledge reimport returned an unsuccessful API response.'
    }
    $rows = @($Response.data)
    if ($rows.Count -ne $ExpectedSourceKeys.Count) {
        throw 'Local knowledge reimport did not return exactly eight sources.'
    }
    foreach ($sourceKey in $ExpectedSourceKeys) {
        $matchingRows = @($rows | Where-Object { $_.key -ceq $sourceKey })
        if ($matchingRows.Count -ne 1) {
            throw "Local knowledge reimport did not return source: $sourceKey."
        }
        if ($matchingRows[0].status -ne 'SUCCEEDED' -or
            [string]::IsNullOrWhiteSpace([string]$matchingRows[0].jobKey) -or
            [long]$matchingRows[0].documentId -le 0 -or
            [long]$matchingRows[0].documentVersionId -le 0 -or
            [int]$matchingRows[0].chunksTotal -le 0 -or
            [int]$matchingRows[0].chunksIndexed -ne
                [int]$matchingRows[0].chunksTotal) {
            throw "Local knowledge reimport failed for source: $sourceKey."
        }
    }
    return $rows
}

function Get-LocalImportSignature([object[]]$Rows) {
    return @($Rows | Sort-Object key | ForEach-Object {
        @(
            $_.key,
            $_.status,
            $_.jobKey,
            $_.documentId,
            $_.documentVersionId,
            $_.chunksTotal,
            $_.chunksIndexed
        ) -join '|'
    })
}

function Invoke-RequiredRestMethod([hashtable]$Parameters, [string]$Boundary) {
    try {
        return Invoke-RestMethod @Parameters
    } catch {
        throw "$Boundary request failed."
    }
}

function ConvertTo-Utf8JsonBody([object]$Value) {
    $json = $Value | ConvertTo-Json -Compress
    Write-Output -NoEnumerate (
        [Text.Encoding]::UTF8.GetBytes($json))
}

function New-DifferentSessionToken([string]$IssuedToken) {
    do {
        $bytes = New-Object byte[] 32
        $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $generator.GetBytes($bytes)
        } finally {
            $generator.Dispose()
        }
        $candidate = [Convert]::ToBase64String($bytes).TrimEnd('=').
            Replace('+', '-').Replace('/', '_')
    } while ($candidate -ceq $IssuedToken)
    return $candidate
}

Import-LocalEnvironment -RejectPlaceholders
Assert-ZhipuLocalContract
Assert-AsciiMySqlPassword -Password $env:DB_PASSWORD | Out-Null
Assert-LocalMutationTargets
Initialize-LocalRoot

$health = Invoke-RequiredRestMethod -Boundary 'Backend health' -Parameters @{
    Uri = 'http://127.0.0.1:8080/api/health'
    Method = 'Get'
    TimeoutSec = 15
}
if ($health.code -ne 0 -or $health.data.status -ne 'ok') {
    throw 'Backend health failed.'
}

$ai = Invoke-RequiredRestMethod -Boundary 'AI dependency ping' -Parameters @{
    Uri = 'http://127.0.0.1:8080/api/ai/ping'
    Method = 'Get'
    TimeoutSec = 600
}
if ($ai.code -ne 0) {
    throw 'AI dependency ping returned an unsuccessful API response.'
}
foreach ($name in 'elasticsearch', 'embedding', 'chat') {
    if (-not $ai.data.$name.success) {
        throw "AI dependency failed: $name"
    }
}

$flywayVersionsBefore = @(Get-SuccessfulFlywayVersions)
foreach ($requiredVersion in '1', '2', '3', '4', '5', '6', '7', '8') {
    if ($flywayVersionsBefore -notcontains $requiredVersion) {
        throw "Missing successful Flyway migration V$requiredVersion."
    }
}

$mappingBase = $env:RAG_AI_ELASTICSEARCH_URL.TrimEnd('/')
$indexName = $env:RAG_AI_KNOWLEDGE_INDEX.Trim()
$mapping = Invoke-RequiredRestMethod -Boundary 'Elasticsearch mapping' -Parameters @{
    Uri = "$mappingBase/$indexName/_mapping"
    Method = 'Get'
    TimeoutSec = 30
}
$indexMapping = $mapping.PSObject.Properties[$indexName].Value
if ($null -eq $indexMapping) {
    throw 'The formal Elasticsearch index mapping is missing.'
}
$vectorMapping = $indexMapping.mappings.properties.content_vector
if ($null -eq $vectorMapping -or [int]$vectorMapping.dims -ne 2048) {
    throw 'The formal content_vector mapping must have dims 2048.'
}

$expectedSourceKeys = @(
    'labor-contract-law',
    'labor-law',
    'labor-dispute-arbitration',
    'labor-contract-regulation',
    'work-injury-insurance',
    'social-insurance-law',
    'labor-dispute-interpretation-1',
    'labor-dispute-interpretation-2'
)
$localImportStateBefore = @(Get-LocalImportState)
if ($localImportStateBefore.Count -ne $expectedSourceKeys.Count) {
    throw ('Run the local knowledge import before verification; the database ' +
        'does not contain eight fully activated local sources.')
}

$firstReimport = Invoke-LocalKnowledgeImport
$firstImportRows = @(Assert-LocalKnowledgeImport `
    -Response $firstReimport -ExpectedSourceKeys $expectedSourceKeys)
$firstImportSignature = @(Get-LocalImportSignature -Rows $firstImportRows)
$localImportStateAfterFirst = @(Get-LocalImportState)

$secondReimport = Invoke-LocalKnowledgeImport
$secondImportRows = @(Assert-LocalKnowledgeImport `
    -Response $secondReimport -ExpectedSourceKeys $expectedSourceKeys)
$secondImportSignature = @(Get-LocalImportSignature -Rows $secondImportRows)
$localImportStateAfterSecond = @(Get-LocalImportState)

if (($firstImportSignature -join "`n") -cne
    ($secondImportSignature -join "`n")) {
    throw 'Repeated local imports returned different stable identities.'
}
$stateBeforeText = $localImportStateBefore -join "`n"
$stateAfterFirstText = $localImportStateAfterFirst -join "`n"
$stateAfterSecondText = $localImportStateAfterSecond -join "`n"
if ($stateBeforeText -cne $stateAfterFirstText -or
    $stateAfterFirstText -cne $stateAfterSecondText) {
    throw ('Repeated local imports changed document, version, job, chunk, or ' +
        'activation state.')
}

$flywayVersionsAfter = @(Get-SuccessfulFlywayVersions)
if ($flywayVersionsAfter.Count -ne $flywayVersionsBefore.Count) {
    throw 'Local knowledge reimport changed the successful Flyway version count.'
}

$expectedGroupCodes = @($expectedSourceKeys | ForEach-Object { "local-json:$_" })
$actualGroupCodes = @(Invoke-MySqlQuery -Sql @'
SELECT group_code
FROM legal_document
WHERE group_code LIKE 'local-json:%'
ORDER BY group_code;
'@ | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ })
if ($actualGroupCodes.Count -ne $expectedGroupCodes.Count) {
    throw 'The database does not contain exactly eight stable local-json sources.'
}
foreach ($groupCode in $expectedGroupCodes) {
    if (@($actualGroupCodes | Where-Object { $_ -ceq $groupCode }).Count -ne 1) {
        throw "Missing stable local knowledge source: $groupCode."
    }
}

$publicKnowledge = Invoke-RequiredRestMethod -Boundary 'Public knowledge' `
    -Parameters @{
        Uri = 'http://127.0.0.1:8080/api/knowledge/documents?page_no=1&page_size=1'
        Method = 'Get'
        TimeoutSec = 30
    }
if ($publicKnowledge.code -ne 0 -or [long]$publicKnowledge.data.total -le 0) {
    throw 'Public knowledge document count must be non-zero.'
}

$clientRequestId = [guid]::NewGuid().ToString()
$question = '入职两个月仍未签订书面劳动合同，可以主张什么权利？'
$askPayload = @{
    clientRequestId = $clientRequestId
    question = $question
    jurisdictionCode = 'CN'
}
$ask = Invoke-RequiredRestMethod -Boundary 'QA ask' -Parameters @{
    Uri = 'http://127.0.0.1:8080/api/qa/ask'
    Method = 'Post'
    ContentType = 'application/json; charset=utf-8'
    Body = ConvertTo-Utf8JsonBody -Value $askPayload
    TimeoutSec = 240
}
if ($ask.code -ne 0 -or
    [string]::IsNullOrWhiteSpace([string]$ask.data.sessionId) -or
    [string]::IsNullOrWhiteSpace([string]$ask.data.answerId) -or
    [string]::IsNullOrWhiteSpace([string]$ask.data.sessionToken)) {
    throw 'QA ask did not issue a complete new-session response.'
}

$sessionId = [string]$ask.data.sessionId
$sessionToken = [string]$ask.data.sessionToken
$answerId = [string]$ask.data.answerId
if ($sessionToken -notmatch '^[A-Za-z0-9_-]{43}$') {
    throw 'QA ask issued a malformed session token.'
}

$deadline = (Get-Date).AddMinutes(5)
while ($ask.data.status -eq 'GENERATING' -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    $askPayload.sessionId = $sessionId
    $ask = Invoke-RequiredRestMethod -Boundary 'QA polling' -Parameters @{
        Uri = 'http://127.0.0.1:8080/api/qa/ask'
        Method = 'Post'
        Headers = @{ 'X-QA-Session-Token' = $sessionToken }
        ContentType = 'application/json; charset=utf-8'
        Body = ConvertTo-Utf8JsonBody -Value $askPayload
        TimeoutSec = 240
    }
    if ($ask.code -ne 0 -or $ask.data.sessionId -cne $sessionId -or
        $ask.data.answerId -cne $answerId) {
        throw 'QA polling did not preserve the original request identity.'
    }
}

$terminalStatus = [string]$ask.data.status
if ($terminalStatus -notin @('COMPLETED', 'INSUFFICIENT')) {
    throw "QA did not reach an accepted terminal status: $terminalStatus."
}
if ($terminalStatus -eq 'COMPLETED' -and @($ask.data.citations).Count -lt 1) {
    throw 'A completed QA answer must contain at least one citation.'
}

$history = Invoke-RequiredRestMethod -Boundary 'QA session history' -Parameters @{
    Uri = "http://127.0.0.1:8080/api/qa/sessions/$sessionId/answers?page_no=1&page_size=100"
    Method = 'Get'
    Headers = @{ 'X-QA-Session-Token' = $sessionToken }
    TimeoutSec = 30
}
if ($history.code -ne 0) {
    throw 'QA session history returned an unsuccessful API response.'
}
$historyAnswer = @($history.data.records |
    Where-Object { $_.answerId -ceq $answerId } |
    Select-Object -First 1)
if ($historyAnswer.Count -ne 1 -or
    $historyAnswer[0].status -cne $terminalStatus -or
    $historyAnswer[0].answer.conclusionSummary -cne
        $ask.data.answer.conclusionSummary) {
    throw 'QA session history did not contain the same terminal answer.'
}

$differentToken = New-DifferentSessionToken -IssuedToken $sessionToken
$actualChatModel = Get-PersistedChatModel -PublicAnswerId $answerId
if ($actualChatModel -cne 'glm-4.7') {
    throw "QA generation used unexpected chat model: $actualChatModel"
}

$forbiddenStatus = 0
try {
    Invoke-RestMethod `
        -Uri "http://127.0.0.1:8080/api/qa/sessions/$sessionId/answers" `
        -Method Get `
        -Headers @{ 'X-QA-Session-Token' = $differentToken } `
        -TimeoutSec 30 | Out-Null
} catch {
    if ($null -ne $_.Exception.Response -and
        $null -ne $_.Exception.Response.StatusCode) {
        $forbiddenStatus = [int]$_.Exception.Response.StatusCode
    }
}
if ($forbiddenStatus -ne 403) {
    throw 'A different valid-shaped session token did not return HTTP 403.'
}

Write-Output 'Local real-stack verification passed.'
Write-Output ("Successful Flyway versions: " +
    ($flywayVersionsAfter -join ', '))
Write-Output "Stable local knowledge sources: $($actualGroupCodes.Count)"
Write-Output "Public knowledge documents: $($publicKnowledge.data.total)"
Write-Output "QA terminal status: $terminalStatus"
Write-Output 'QA chat model: glm-4.7'
