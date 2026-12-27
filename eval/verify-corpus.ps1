# Read-only audit of MySQL fragment identities and ES text against the eval dataset labels.
param(
    [int]$ExpectedActiveCount = 537,
    [string]$IndexName = '',
    [string]$EvalDataset = 'eval/labor_law_eval_v2.json'
)
$ErrorActionPreference='Stop'

function Assert-CorpusDatasetAnchors {
    param(
        [Parameter(Mandatory = $true)]$Dataset,
        [Parameter(Mandatory = $true)][hashtable]$Docs,
        [Parameter(Mandatory = $true)][string]$IndexName,
        [Parameter(Mandatory = $true)][string]$EvalDatasetPath
    )
    $cases = @()
    if($null -ne $Dataset.cases){ $cases = @($Dataset.cases) }
    $datasetVersion = [string]$Dataset.version
    $mappingStatus = [string]$Dataset.mappingStatus
    $isVerifiedMapping = ($mappingStatus -ceq 'VERIFIED')
    $allowPendingAnchors = (-not $isVerifiedMapping) -and (($datasetVersion -cne 'v1') -or ($IndexName -cne 'legal_knowledge_index_v1'))

    $activeVersions = New-Object 'System.Collections.Generic.HashSet[int]'
    $docsByTitleArticle = @{}
    foreach($doc in $Docs.Values){
        [void]$activeVersions.Add([int]$doc.document_version_id)
        $key = "$($doc.source_title)|$($doc.article_no)"
        if(-not $docsByTitleArticle.ContainsKey($key)){
            $docsByTitleArticle[$key] = New-Object System.Collections.ArrayList
        }
        [void]$docsByTitleArticle[$key].Add($doc)
    }

    function Format-CandidateHint([string]$sourceTitle, [string]$articleNo){
        $key = "$sourceTitle|$articleNo"
        if(-not $docsByTitleArticle.ContainsKey($key)){
            return ''
        }
        $ordered = @($docsByTitleArticle[$key] | Sort-Object { [int]$_.document_version_id }, { [int]$_.chunk_ref_id })
        $cands = ($ordered | ForEach-Object { "id=$($_.chunk_ref_id),ver=$($_.document_version_id)" }) -join ';'
        return " (candidates: $cands)"
    }

    $labels = 0
    $pendingLabels = 0
    $pendingCases = 0
    $supersededLabels = 0
    $pendingMessages = New-Object System.Collections.ArrayList

    foreach($case in $cases){
        $expectedIds = @()
        if($null -ne $case.expectedChunkIds){ $expectedIds = @($case.expectedChunkIds) }
        $expectedArticles = @()
        if($null -ne $case.expectedArticles){ $expectedArticles = @($case.expectedArticles) }
        $isCasePending = [bool]$case.chunkIdPending
        $caseHasPending = $false

        if($isVerifiedMapping -and $isCasePending){
            throw "dataset mappingStatus is VERIFIED but case $($case.id) still has chunkIdPending=true"
        }

        if($expectedIds.Count -eq 0){
            if($expectedArticles.Count -gt 0){
                if(-not $allowPendingAnchors){
                    throw "missing expectedChunkIds for $($case.id)"
                }
                foreach($label in $expectedArticles){
                    $hint = Format-CandidateHint ([string]$label.sourceTitle) ([string]$label.articleNo)
                    [void]$pendingMessages.Add("PENDING: $($case.id) $($label.sourceTitle) $($label.articleNo) has no chunkRefId yet$hint")
                    $pendingLabels++
                }
                $caseHasPending = $true
            }
            if($caseHasPending){ $pendingCases++ }
            continue
        }

        if($expectedArticles.Count -ne $expectedIds.Count){
            throw "expectedChunkIds/expectedArticles count mismatch for $($case.id): ids=$($expectedIds.Count), articles=$($expectedArticles.Count)"
        }

        for($i = 0; $i -lt $expectedIds.Count; $i++){
            $rawId = $expectedIds[$i]
            $label = $expectedArticles[$i]
            if($null -eq $rawId -or [string]::IsNullOrWhiteSpace([string]$rawId)){
                if(-not $allowPendingAnchors){
                    throw "empty chunk id at index $i for $($case.id)"
                }
                $hint = Format-CandidateHint ([string]$label.sourceTitle) ([string]$label.articleNo)
                [void]$pendingMessages.Add("PENDING: $($case.id) $($label.sourceTitle) $($label.articleNo) has empty chunkRefId at index $i$hint")
                $pendingLabels++
                $caseHasPending = $true
                continue
            }

            $chunkId = [int]$rawId
            $doc = $Docs[$chunkId]
            if($null -eq $doc){
                $hasLabelVer = ($null -ne $label.documentVersionId) -and (-not [string]::IsNullOrWhiteSpace([string]$label.documentVersionId))
                $labelVer = if($hasLabelVer){ [int]$label.documentVersionId } else { -1 }
                $isSupersededVersion = $hasLabelVer -and (-not $activeVersions.Contains($labelVer))
                if($allowPendingAnchors -and ($isCasePending -or $isSupersededVersion)){
                    $hint = Format-CandidateHint ([string]$label.sourceTitle) ([string]$label.articleNo)
                    $reason = if($isSupersededVersion){
                        "references superseded document_version_id=$labelVer"
                    } else {
                        'chunkIdPending=true'
                    }
                    [void]$pendingMessages.Add("PENDING: $($case.id) chunk id $chunkId ($($label.sourceTitle) $($label.articleNo)) not in $IndexName; $reason$hint")
                    $pendingLabels++
                    if($isSupersededVersion){ $supersededLabels++ }
                    $caseHasPending = $true
                    continue
                }
                throw "missing chunk id $chunkId for $($case.id)"
            }

            if($null -eq $label.documentVersionId -or [string]::IsNullOrWhiteSpace([string]$label.documentVersionId)){
                throw "label mismatch: $($case.id) chunk=$chunkId missing documentVersionId"
            }
            if($label.sourceTitle -cne $doc.source_title -or $label.articleNo -cne $doc.article_no -or
               [int]$label.documentVersionId -ne [int]$doc.document_version_id){
                throw "label mismatch: $($case.id) chunk=$chunkId expected=($($label.documentVersionId),$($label.sourceTitle),$($label.articleNo)) actual=($($doc.document_version_id),$($doc.source_title),$($doc.article_no))"
            }
            $labels++
        }
        if($caseHasPending){ $pendingCases++ }
    }

    return [pscustomobject]@{
        Labels           = $labels
        Cases            = $cases.Count
        PendingLabels    = $pendingLabels
        PendingCases     = $pendingCases
        SupersededLabels = $supersededLabels
        PendingMessages  = @($pendingMessages)
        MappingStatus    = $mappingStatus
        EvalDataset      = $EvalDatasetPath
    }
}

$repoRoot = Split-Path -Parent $PSScriptRoot
$resolvedEvalDataset = if([IO.Path]::IsPathRooted($EvalDataset)){
    $EvalDataset
} elseif(Test-Path -LiteralPath $EvalDataset){
    (Resolve-Path -LiteralPath $EvalDataset).Path
} else {
    Join-Path $repoRoot $EvalDataset
}
Set-Location -LiteralPath $repoRoot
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
if(-not (Test-Path -LiteralPath $resolvedEvalDataset)){
    throw "eval dataset not found: $resolvedEvalDataset"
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
$dataset = Get-Content -Raw -Encoding UTF8 -LiteralPath $resolvedEvalDataset | ConvertFrom-Json
$audit = Assert-CorpusDatasetAnchors -Dataset $dataset -Docs $docs -IndexName $IndexName -EvalDatasetPath $EvalDataset
foreach($msg in $audit.PendingMessages){
    Write-Output $msg
}
$summary = "verified $($docs.Count) active/published chunks in $IndexName, $($audit.Labels) labels, $($audit.Cases) cases ($EvalDataset"
if(-not [string]::IsNullOrWhiteSpace($audit.MappingStatus)){
    $summary += ", mappingStatus=$($audit.MappingStatus)"
}
$summary += ')'
if($audit.PendingLabels -gt 0){
    $summary += "; PENDING=$($audit.PendingLabels) labels across $($audit.PendingCases) cases"
    if($audit.SupersededLabels -gt 0){
        $summary += " (superseded=$($audit.SupersededLabels))"
    }
}
$summary += "; primary qa_answer count=$($raw[-1])"
$summary
