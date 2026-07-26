$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

function Wait-PidFile([string]$Path, [int]$TimeoutSeconds) {
    $safePath = Assert-UnderLocalRoot $Path
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        if (Test-Path -LiteralPath $safePath -PathType Leaf) {
            $value = (Get-Content -Raw -LiteralPath $safePath).Trim()
            $parsedPid = 0
            if ([int]::TryParse($value, [ref]$parsedPid) -and $parsedPid -gt 0) {
                return $parsedPid
            }
        }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for Elasticsearch PID file: $safePath"
}

Initialize-LocalRoot
$elasticsearchHome = Assert-UnderLocalRoot(
    (Join-Path $script:LocalRoot 'elasticsearch/elasticsearch-8.19.0'))
$elasticsearchBat = Join-Path $elasticsearchHome 'bin/elasticsearch.bat'
$elasticsearchJdk = Join-Path $elasticsearchHome 'jdk'
$elasticsearchJava = Join-Path $elasticsearchJdk 'bin/java.exe'
foreach ($executable in @($elasticsearchBat, $elasticsearchJava)) {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        throw "Elasticsearch executable not found: $executable"
    }
}
$configurationDirectory = Ensure-LocalDirectory(
    (Join-Path $script:LocalRoot 'elasticsearch-config'))
$distributionConfigDirectory = Join-Path $elasticsearchHome 'config'
Ensure-ElasticsearchConfigFiles `
    -DistributionConfigDirectory $distributionConfigDirectory `
    -RuntimeConfigDirectory $configurationDirectory
$dataDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'elasticsearch-data'))
$logDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'logs/elasticsearch'))
$runDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'run'))
$configurationPath = Assert-UnderLocalRoot(
    (Join-Path $configurationDirectory 'elasticsearch.yml'))
$serverPidPath = Assert-UnderLocalRoot(
    (Join-Path $runDirectory 'elasticsearch-server.pid'))
$dataPathValue = ConvertTo-PortablePath $dataDirectory
$logPathValue = ConvertTo-PortablePath $logDirectory
@"
cluster.name: laborlaw-local
node.name: laborlaw-local-1
network.host: 127.0.0.1
http.port: 9200
discovery.type: single-node
xpack.security.enabled: false
path.data: $dataPathValue
path.logs: $logPathValue
"@ | Set-Content -LiteralPath $configurationPath -Encoding UTF8

$healthUri = 'http://127.0.0.1:9200/_cluster/health?wait_for_status=yellow'
if (Test-TrackedProcess -Name 'elasticsearch') {
    Wait-HttpEndpoint -Uri $healthUri -TimeoutSeconds 60 | Out-Null
    Write-Output 'Project-local Elasticsearch is already running.'
    return
}
Assert-PortAvailable -HostName '127.0.0.1' -Port 9200 -Component 'Elasticsearch'
if (Test-Path -LiteralPath $serverPidPath) {
    Remove-Item -LiteralPath $serverPidPath -Force
}
$standardOutput = Assert-UnderLocalRoot((Join-Path $logDirectory 'elasticsearch.out.log'))
$standardError = Assert-UnderLocalRoot((Join-Path $logDirectory 'elasticsearch.err.log'))
$launcher = $null
$serverPid = $null
$launcher = Invoke-WithElasticsearchEnvironment `
    -JavaHome $elasticsearchJdk `
    -ConfigPath $configurationDirectory `
    -Action {
        Start-Process -FilePath $elasticsearchBat -ArgumentList @(
            '-p', (Quote-CommandArgument $serverPidPath)) `
            -WorkingDirectory $elasticsearchHome -RedirectStandardOutput $standardOutput `
            -RedirectStandardError $standardError -WindowStyle Hidden -PassThru
    }
try {
    $serverPid = Wait-PidFile -Path $serverPidPath -TimeoutSeconds 30
    $identityTokens = @(
        "-Des.path.home=$elasticsearchHome",
        "-Des.path.conf=$configurationDirectory",
        'org.elasticsearch.launcher.CliToolLauncher'
    )
    Write-PidRecord -Name 'elasticsearch' -ProcessId $serverPid `
        -ExpectedExecutable $elasticsearchJava `
        -RequiredCommandLineTokens $identityTokens | Out-Null
} catch {
    if ($launcher) { Stop-Process -Id $launcher.Id -ErrorAction SilentlyContinue }
    throw
}
Wait-HttpEndpoint -Uri $healthUri -TimeoutSeconds 120 | Out-Null
Write-Output 'Started project-local Elasticsearch on 127.0.0.1:9200.'
