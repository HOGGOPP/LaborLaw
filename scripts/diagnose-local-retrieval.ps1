$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

function Get-ResponseStatusCode([object]$Exception) {
    if ($null -ne $Exception -and
        $null -ne $Exception.Response -and
        $null -ne $Exception.Response.StatusCode) {
        return [int]$Exception.Response.StatusCode
    }
    return 0
}

function Invoke-SafeJsonRequest(
    [string]$Name,
    [hashtable]$Parameters
) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing @Parameters
        return [pscustomobject]@{
            StatusCode = [int]$response.StatusCode
            Data = $response.Content | ConvertFrom-Json
        }
    } catch {
        $statusCode = Get-ResponseStatusCode -Exception $_.Exception
        throw "$Name request failed (HTTP $statusCode)."
    }
}

function ConvertTo-Utf8JsonBody(
    [object]$Value,
    [int]$Depth = 2
) {
    $json = $Value | ConvertTo-Json -Depth $Depth -Compress
    Write-Output -NoEnumerate (
        [Text.Encoding]::UTF8.GetBytes($json))
}

Import-LocalEnvironment -RejectPlaceholders
Assert-ZhipuLocalContract
Assert-LocalElasticsearchTarget

$question = '入职两个月仍未签订书面劳动合同，可以主张什么权利？'
$embeddingPayload = @{
    model = 'embedding-3'
    input = $question
    dimensions = 2048
}
$embeddingResult = Invoke-SafeJsonRequest -Name 'Embedding' -Parameters @{
    Uri = 'https://open.bigmodel.cn/api/paas/v4/embeddings'
    Method = 'Post'
    Headers = @{ Authorization = "Bearer $($env:ZAI_API_KEY)" }
    ContentType = 'application/json; charset=utf-8'
    Body = ConvertTo-Utf8JsonBody -Value $embeddingPayload
    TimeoutSec = 180
}
$vector = @($embeddingResult.Data.data[0].embedding)
if ($vector.Count -ne 2048) {
    throw "Embedding response dimension mismatch: $($vector.Count)."
}
foreach ($value in $vector) {
    $number = [double]$value
    if ([double]::IsNaN($number) -or [double]::IsInfinity($number)) {
        throw 'Embedding response contains a non-finite value.'
    }
}

$candidateLimit = 20
$searchPayload = @{
    size = $candidateLimit
    knn = @{
        field = 'content_vector'
        query_vector = $vector
        k = $candidateLimit
        num_candidates = 40
    }
    _source = @(
        'document_version_id',
        'document_status',
        'jurisdiction_code',
        'effective_from',
        'effective_to',
        'content'
    )
}
$searchHeaders = @{}
if (-not [string]::IsNullOrWhiteSpace($env:RAG_AI_ELASTICSEARCH_USERNAME) -and
    -not [string]::IsNullOrWhiteSpace($env:RAG_AI_ELASTICSEARCH_PASSWORD)) {
    $rawAuth = "$($env:RAG_AI_ELASTICSEARCH_USERNAME):" +
        $env:RAG_AI_ELASTICSEARCH_PASSWORD
    $encodedAuth = [Convert]::ToBase64String(
        [Text.Encoding]::UTF8.GetBytes($rawAuth))
    $searchHeaders.Authorization = "Basic $encodedAuth"
}
$searchBase = $env:RAG_AI_ELASTICSEARCH_URL.TrimEnd('/')
$indexName = $env:RAG_AI_KNOWLEDGE_INDEX.Trim()
$searchResult = Invoke-SafeJsonRequest -Name 'Elasticsearch' -Parameters @{
    Uri = "$searchBase/$indexName/_search"
    Method = 'Post'
    Headers = $searchHeaders
    ContentType = 'application/json'
    Body = ConvertTo-Utf8JsonBody -Value $searchPayload -Depth 6
    TimeoutSec = 30
}

$hits = @($searchResult.Data.hits.hits)
$minScore = 0.55
if (-not [string]::IsNullOrWhiteSpace($env:RAG_QA_MIN_SCORE)) {
    $minScore = [double]::Parse(
        $env:RAG_QA_MIN_SCORE,
        [Globalization.CultureInfo]::InvariantCulture)
}
$asOfDate = [DateTime]::UtcNow.Date
$scoreHits = @($hits | Where-Object { [double]$_._score -ge $minScore })
$publishedHits = @($scoreHits | Where-Object {
    [string]$_.('_source').document_status -ceq 'PUBLISHED'
})
$jurisdictionHits = @($publishedHits | Where-Object {
    [string]$_.('_source').jurisdiction_code -ceq 'CN'
})
$effectiveHits = @($jurisdictionHits | Where-Object {
    $source = $_.('_source')
    $fromAccepted = [string]::IsNullOrWhiteSpace(
        [string]$source.effective_from) -or
        ([DateTime]$source.effective_from).Date -le $asOfDate
    $toAccepted = [string]::IsNullOrWhiteSpace(
        [string]$source.effective_to) -or
        ([DateTime]$source.effective_to).Date -ge $asOfDate
    $fromAccepted -and $toAccepted
})
$topScores = @($hits | Select-Object -First 10 | ForEach-Object {
    ([double]$_._score).ToString(
        '0.000000',
        [Globalization.CultureInfo]::InvariantCulture)
})

Write-Output "embeddingHttpStatus=$($embeddingResult.StatusCode)"
Write-Output "embeddingDimensions=$($vector.Count)"
Write-Output "searchHttpStatus=$($searchResult.StatusCode)"
Write-Output "rawHitCount=$($hits.Count)"
Write-Output "topScores=$($topScores -join ',')"
Write-Output "minScore=$($minScore.ToString(
    '0.00', [Globalization.CultureInfo]::InvariantCulture))"
Write-Output "scorePassCount=$($scoreHits.Count)"
Write-Output "publishedPassCount=$($publishedHits.Count)"
Write-Output "jurisdictionPassCount=$($jurisdictionHits.Count)"
Write-Output "effectiveDatePassCount=$($effectiveHits.Count)"
