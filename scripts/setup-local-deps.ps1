$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'local-stack-common.ps1')
Add-Type -AssemblyName System.IO.Compression.FileSystem

$mysqlVersion = '8.4.10'
$mysqlArchive = "mysql-$mysqlVersion-winx64.zip"
$mysqlUrl = "https://cdn.mysql.com/Downloads/MySQL-8.4/$mysqlArchive"
$expectedMysqlSha256 =
    '3b950db31c33fb59252568c012bd9ee5fac50811e778ca7c8f1a0dc91686cd6f'
$esVersion = '8.19.0'
$esArchive = "elasticsearch-$esVersion-windows-x86_64.zip"
$esUrl = "https://artifacts.elastic.co/downloads/elasticsearch/$esArchive"
$esChecksumUrl = "$esUrl.sha512"

function Receive-Archive([string]$Uri, [string]$Destination) {
    $safeDestination = Assert-UnderLocalRoot $Destination
    if (Test-Path -LiteralPath $safeDestination -PathType Leaf) {
        Write-Output "Using existing download: $safeDestination"
        return
    }
    $curl = Get-Command 'curl.exe' -ErrorAction Stop
    $partial = Assert-UnderLocalRoot("$safeDestination.partial")
    if (-not (Test-Path -LiteralPath $partial -PathType Leaf)) {
        [IO.File]::Create($partial).Dispose()
        Write-Output "Downloading official archive: $Uri"
    } else {
        Write-Output "Resuming official archive download: $Uri"
    }
    & $curl.Source @(
        '-L',
        '--fail',
        '--retry', '5',
        '--retry-all-errors',
        '--continue-at', '-',
        '--output', $partial,
        $Uri
    )
    if ($LASTEXITCODE -ne 0) {
        throw ('Official archive download failed; rerun setup to resume the ' +
            "project-local partial file: $partial")
    }
    if ((Get-Item -LiteralPath $partial).Length -le 0) {
        throw "Official archive download was empty: $partial"
    }
    Move-Item -LiteralPath $partial -Destination $safeDestination
}

function Remove-InvalidDownload([string]$Destination) {
    $safeDestination = Assert-UnderLocalRoot $Destination
    $partial = Assert-UnderLocalRoot("$safeDestination.partial")
    foreach ($candidate in @($safeDestination, $partial)) {
        if ([IO.File]::Exists($candidate)) {
            [IO.File]::Delete($candidate)
        }
    }
}

function Receive-VerifiedDownload(
    [string]$Uri,
    [string]$Destination,
    [scriptblock]$Validate,
    [int]$MaxAttempts = 2
) {
    if ($MaxAttempts -lt 1) {
        throw 'MaxAttempts must be at least one.'
    }
    $safeDestination = Assert-UnderLocalRoot $Destination
    if (Test-Path -LiteralPath $safeDestination -PathType Leaf) {
        try {
            & $Validate $safeDestination | Out-Null
            Write-Output "Using verified existing download: $safeDestination"
            return
        } catch {
            Write-Warning ("Discarding invalid cached download: $safeDestination. " +
                $_.Exception.Message)
            Remove-InvalidDownload -Destination $safeDestination
        }
    }

    for ($attempt = 1; $attempt -le $MaxAttempts; $attempt++) {
        Receive-Archive -Uri $Uri -Destination $safeDestination
        try {
            & $Validate $safeDestination | Out-Null
            return
        } catch {
            $verificationError = $_
            Remove-InvalidDownload -Destination $safeDestination
            if ($attempt -eq $MaxAttempts) {
                throw ("Download verification failed after $MaxAttempts fresh " +
                    "attempt(s): $safeDestination. " +
                    $verificationError.Exception.Message)
            }
            Write-Warning ("Downloaded file failed verification; retrying from " +
                "a clean file: $safeDestination")
        }
    }
}

function Get-ElasticsearchChecksum(
    [string]$ChecksumPath,
    [string]$ArchiveName
) {
    $safeChecksumPath = Assert-UnderLocalRoot $ChecksumPath
    $checksumText = Get-Content -Raw -LiteralPath $safeChecksumPath
    $pattern = '(?i)\A\s*([0-9a-f]{128})\s+\*?' +
        [regex]::Escape($ArchiveName) + '\s*\z'
    $checksumMatch = [regex]::Match($checksumText, $pattern)
    if (-not $checksumMatch.Success) {
        throw ("Invalid Elasticsearch SHA-512 file for ${ArchiveName}: " +
            $safeChecksumPath)
    }
    return $checksumMatch.Groups[1].Value.ToLowerInvariant()
}

function Receive-VerifiedElasticsearchArchive(
    [string]$Uri,
    [string]$Destination,
    [string]$ChecksumUri,
    [string]$ChecksumDestination,
    [string]$ArchiveName,
    [int]$MaxAttempts = 2
) {
    if ($MaxAttempts -lt 1) {
        throw 'MaxAttempts must be at least one.'
    }
    for ($attempt = 1; $attempt -le $MaxAttempts; $attempt++) {
        try {
            $checksumValidator = {
                param($checksumPath)
                Get-ElasticsearchChecksum `
                    -ChecksumPath $checksumPath `
                    -ArchiveName $ArchiveName | Out-Null
            }
            Receive-VerifiedDownload `
                -Uri $ChecksumUri `
                -Destination $ChecksumDestination `
                -Validate $checksumValidator `
                -MaxAttempts 1
            $expectedSha512 = Get-ElasticsearchChecksum `
                -ChecksumPath $ChecksumDestination `
                -ArchiveName $ArchiveName
            $archiveValidator = {
                param($archivePath)
                Assert-ZipIntegrity -ArchivePath $archivePath
                $actualSha512 = (Get-FileHash -LiteralPath $archivePath `
                    -Algorithm SHA512).Hash.ToLowerInvariant()
                if ($actualSha512 -cne $expectedSha512) {
                    throw 'Elasticsearch archive SHA-512 verification failed.'
                }
            }
            Receive-VerifiedDownload `
                -Uri $Uri `
                -Destination $Destination `
                -Validate $archiveValidator `
                -MaxAttempts 1
            return
        } catch {
            $verificationError = $_
            Remove-InvalidDownload -Destination $ChecksumDestination
            Remove-InvalidDownload -Destination $Destination
            if ($attempt -eq $MaxAttempts) {
                throw ("Elasticsearch archive verification failed after " +
                    "$MaxAttempts coordinated attempt(s): " +
                    $verificationError.Exception.Message)
            }
            Write-Warning ('Elasticsearch archive/checksum verification failed; ' +
                'refreshing both official files together.')
        }
    }
}
function Assert-ZipIntegrity([string]$ArchivePath) {
    $safeArchive = Assert-UnderLocalRoot $ArchivePath
    $archive = [IO.Compression.ZipFile]::OpenRead($safeArchive)
    try {
        if ($archive.Entries.Count -eq 0) { throw "ZIP archive is empty: $safeArchive" }
    } finally {
        $archive.Dispose()
    }
}

function Install-VerifiedArchive(
    [string]$ArchivePath,
    [string]$ArchiveRootName,
    [string]$FinalDirectory,
    [string]$RequiredExecutable
) {
    $safeFinal = Assert-UnderLocalRoot $FinalDirectory
    $finalExecutable = Join-Path $safeFinal $RequiredExecutable
    if (Test-Path -LiteralPath $finalExecutable -PathType Leaf) {
        Write-Output "Verified install already exists: $safeFinal"
        return
    }
    if (Test-Path -LiteralPath $safeFinal) {
        throw ('Refusing to overwrite an incomplete or unverified install: ' + $safeFinal)
    }
    $tempRoot = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'temp'))
    $safeStagingDirectory = Assert-UnderLocalRoot((Join-Path $tempRoot (
        "$ArchiveRootName-$([Guid]::NewGuid().ToString('N'))")))
    [IO.Directory]::CreateDirectory($safeStagingDirectory) | Out-Null
    try {
        [IO.Compression.ZipFile]::ExtractToDirectory(
            (Assert-UnderLocalRoot $ArchivePath), $safeStagingDirectory)
        $extractedRoot = Assert-UnderLocalRoot((Join-Path `
            $safeStagingDirectory $ArchiveRootName))
        $extractedExecutable = Join-Path $extractedRoot $RequiredExecutable
        if (-not (Test-Path -LiteralPath $extractedExecutable -PathType Leaf)) {
            throw ("Archive did not contain $RequiredExecutable beneath " +
                "${ArchiveRootName}: $ArchivePath")
        }
        Ensure-LocalDirectory (Split-Path -Parent $safeFinal) | Out-Null
        Move-Item -LiteralPath $extractedRoot -Destination $safeFinal
        Write-Output "Installed verified archive at: $safeFinal"
    } finally {
        if ([IO.Directory]::Exists($safeStagingDirectory)) {
            $safeStagingDirectory = Assert-UnderLocalRoot $safeStagingDirectory
            [IO.Directory]::Delete($safeStagingDirectory, $true)
        }
    }
}

Initialize-LocalRoot
$downloads = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'downloads'))
$environmentTarget = Assert-UnderLocalRoot((Join-Path $script:LocalRoot 'dev.env.ps1'))
if (-not (Test-Path -LiteralPath (Join-Path $script:LocalRoot 'dev.env.ps1'))) {
    Copy-Item -LiteralPath (Join-Path $script:ProjectRoot 'config/dev.env.example.ps1') `
        -Destination $environmentTarget
    Write-Output ('Created .local/dev.env.ps1. Replace every placeholder before ' +
        'starting the stack.')
} else {
    Write-Output 'Preserving existing .local/dev.env.ps1.'
}

$mysqlDownload = Assert-UnderLocalRoot((Join-Path $downloads $mysqlArchive))
Receive-VerifiedDownload -Uri $mysqlUrl -Destination $mysqlDownload -Validate {
    param($archivePath)
    Assert-ZipIntegrity -ArchivePath $archivePath
    $mysqlSha256 = (Get-FileHash -LiteralPath $archivePath `
        -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($mysqlSha256 -ne $expectedMysqlSha256) {
        throw 'MySQL archive SHA-256 verification failed.'
    }
}
Write-Output ('Verified MySQL archive against the project-pinned SHA-256 ' +
    '(upstream checksum is not published at this endpoint).')

$esDownload = Assert-UnderLocalRoot((Join-Path $downloads $esArchive))
$esChecksumDownload = Assert-UnderLocalRoot((Join-Path $downloads "$esArchive.sha512"))
Receive-VerifiedElasticsearchArchive -Uri $esUrl `
    -Destination $esDownload `
    -ChecksumUri $esChecksumUrl `
    -ChecksumDestination $esChecksumDownload `
    -ArchiveName $esArchive
Write-Output 'Verified Elasticsearch archive against the official SHA-512.'
Install-VerifiedArchive -ArchivePath $mysqlDownload `
    -ArchiveRootName "mysql-$mysqlVersion-winx64" `
    -FinalDirectory (Join-Path $script:LocalRoot "mysql/mysql-$mysqlVersion-winx64") `
    -RequiredExecutable 'bin/mysqld.exe'
Install-VerifiedArchive -ArchivePath $esDownload `
    -ArchiveRootName "elasticsearch-$esVersion" `
    -FinalDirectory (Join-Path $script:LocalRoot "elasticsearch/elasticsearch-$esVersion") `
    -RequiredExecutable 'bin/elasticsearch.bat'
Write-Output ('Portable dependencies are ready. Edit .local/dev.env.ps1, then run ' +
    'scripts/start-local-stack.ps1.')
