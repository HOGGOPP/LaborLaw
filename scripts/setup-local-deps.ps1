$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'local-stack-common.ps1')
Add-Type -AssemblyName System.IO.Compression.FileSystem

$mysqlVersion = '8.4.10'
$mysqlArchive = "mysql-$mysqlVersion-winx64.zip"
$mysqlUrl = "https://cdn.mysql.com/Downloads/MySQL-8.4/$mysqlArchive"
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
    $partial = Assert-UnderLocalRoot(
        "$safeDestination.partial-$([Guid]::NewGuid().ToString('N'))")
    Write-Output "Downloading official archive: $Uri"
    Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $partial
    Move-Item -LiteralPath $partial -Destination $safeDestination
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
    $stagingDirectory = Assert-UnderLocalRoot((Join-Path $tempRoot (
        "$ArchiveRootName-$([Guid]::NewGuid().ToString('N'))")))
    [IO.Directory]::CreateDirectory($stagingDirectory) | Out-Null
    [IO.Compression.ZipFile]::ExtractToDirectory(
        (Assert-UnderLocalRoot $ArchivePath), $stagingDirectory)
    $extractedRoot = Assert-UnderLocalRoot((Join-Path $stagingDirectory $ArchiveRootName))
    $extractedExecutable = Join-Path $extractedRoot $RequiredExecutable
    if (-not (Test-Path -LiteralPath $extractedExecutable -PathType Leaf)) {
        throw ("Archive did not contain $RequiredExecutable beneath " +
            "${ArchiveRootName}: $ArchivePath")
    }
    Ensure-LocalDirectory (Split-Path -Parent $safeFinal) | Out-Null
    Move-Item -LiteralPath $extractedRoot -Destination $safeFinal
    if (Test-Path -LiteralPath $stagingDirectory) {
        Remove-Item -LiteralPath $stagingDirectory -Force
    }
    Write-Output "Installed verified archive at: $safeFinal"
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
Receive-Archive -Uri $mysqlUrl -Destination $mysqlDownload
Assert-ZipIntegrity -ArchivePath $mysqlDownload
$mysqlSha256 = (Get-FileHash -LiteralPath $mysqlDownload -Algorithm SHA256).Hash.ToLowerInvariant()
$mysqlHashRecord = Assert-UnderLocalRoot("$mysqlDownload.sha256")
"$mysqlSha256  $mysqlArchive" | Set-Content -LiteralPath $mysqlHashRecord -Encoding ASCII
Write-Output "MySQL archive SHA-256 (locally computed; upstream checksum is not published at this endpoint): $mysqlSha256"

$esDownload = Assert-UnderLocalRoot((Join-Path $downloads $esArchive))
$esChecksumDownload = Assert-UnderLocalRoot((Join-Path $downloads "$esArchive.sha512"))
Receive-Archive -Uri $esUrl -Destination $esDownload
Receive-Archive -Uri $esChecksumUrl -Destination $esChecksumDownload
$checksumText = Get-Content -Raw -LiteralPath $esChecksumDownload
$checksumMatch = [regex]::Match($checksumText, '(?i)\b[0-9a-f]{128}\b')
if (-not $checksumMatch.Success) {
    throw "Invalid Elasticsearch SHA-512 file: $esChecksumDownload"
}
$expectedEsSha512 = $checksumMatch.Value.ToLowerInvariant()
$actualEsSha512 = (Get-FileHash -LiteralPath $esDownload -Algorithm SHA512).Hash.ToLowerInvariant()
if ($actualEsSha512 -ne $expectedEsSha512) {
    throw 'Elasticsearch archive SHA-512 verification failed.'
}
Write-Output 'Verified Elasticsearch archive against the official SHA-512.'
Assert-ZipIntegrity -ArchivePath $esDownload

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
