$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

function Start-LocalBackend {
    $healthUri = 'http://127.0.0.1:8080/api/health'
    if (Test-TrackedProcess -Name 'backend') {
        Wait-HttpEndpoint -Uri $healthUri -TimeoutSeconds 60 | Out-Null
        Write-Output 'Project-local backend is already running.'
        return
    }
    Assert-PortAvailable -HostName '127.0.0.1' -Port 8080 -Component 'Backend'
    $targetDirectory = Join-Path $script:ProjectRoot 'backend/target'
    $jars = @(Get-ChildItem -LiteralPath $targetDirectory -Filter '*.jar' -File `
        -ErrorAction SilentlyContinue | Where-Object {
            $_.Name -notmatch '(?i)(sources|javadoc)\.jar$'
        })
    if ($jars.Count -ne 1) {
        throw ('Expected exactly one runnable backend JAR under backend/target. ' +
            'Build the backend before starting the local stack.')
    }
    $javaCommand = Get-Command 'java.exe' -ErrorAction Stop
    $javaPath = [IO.Path]::GetFullPath($javaCommand.Source)
    $logDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'logs/backend'))

    Start-TrackedProcess -Name 'backend' -FilePath $javaPath -ArgumentList @(
        '-jar', (Quote-CommandArgument $jars[0].FullName),
        '--spring.flyway.enabled=true') `
        -WorkingDirectory (Join-Path $script:ProjectRoot 'backend') `
        -StandardOutputPath (Join-Path $logDirectory 'backend.out.log') `
        -StandardErrorPath (Join-Path $logDirectory 'backend.err.log') | Out-Null
    $response = Wait-HttpEndpoint -Uri $healthUri -TimeoutSeconds 120
    try { $health = $response.Content | ConvertFrom-Json }
    catch { throw 'Backend health endpoint returned invalid JSON.' }
    if ($health.code -ne 0 -or $health.data.status -ne 'ok') {
        throw 'Backend health endpoint did not report ok.'
    }
    Write-Output 'Started project-local backend on 127.0.0.1:8080.'
}

function Start-LocalFrontend {
    $frontendUri = 'http://127.0.0.1:5173/'
    if (Test-TrackedProcess -Name 'frontend') {
        Wait-HttpEndpoint -Uri $frontendUri -TimeoutSeconds 30 `
            -ExpectedStatusCode 200 | Out-Null
        Write-Output 'Project-local frontend is already running.'
        return
    }
    Assert-PortAvailable -HostName '127.0.0.1' -Port 5173 -Component 'Frontend'
    $frontendDirectory = Join-Path $script:ProjectRoot 'frontend'
    $vitePath = Join-Path $frontendDirectory 'node_modules/vite/bin/vite.js'
    if (-not (Test-Path -LiteralPath $vitePath -PathType Leaf)) {
        throw ('Frontend dependencies are missing. Run npm install in frontend ' +
            'before starting the local stack.')
    }
    $nodeCommand = Get-Command 'node.exe' -ErrorAction Stop
    $nodePath = [IO.Path]::GetFullPath($nodeCommand.Source)
    $logDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'logs/frontend'))
    Invoke-WithFrontendEnvironment -Action {
        Start-TrackedProcess -Name 'frontend' -FilePath $nodePath -ArgumentList @(
            (Quote-CommandArgument $vitePath), '--host', '127.0.0.1',
            '--port', '5173', '--strictPort') `
            -WorkingDirectory $frontendDirectory `
            -StandardOutputPath (Join-Path $logDirectory 'frontend.out.log') `
            -StandardErrorPath (Join-Path $logDirectory 'frontend.err.log') | Out-Null
    }
    Wait-HttpEndpoint -Uri $frontendUri -TimeoutSeconds 60 `
        -ExpectedStatusCode 200 | Out-Null
    Write-Output 'Started project-local frontend on 127.0.0.1:5173.'
}

Initialize-LocalRoot
Import-LocalEnvironment -RejectPlaceholders
Assert-ZhipuLocalContract
$components = @(
    [pscustomobject]@{
        Name = 'mysql'
        IsRunning = { Test-TrackedProcess -Name 'mysql' }
        Start = { & (Join-Path $PSScriptRoot 'start-local-mysql.ps1') }
        Stop = { Stop-VerifiedProcess -Name 'mysql' }
    },
    [pscustomobject]@{
        Name = 'elasticsearch'
        IsRunning = { Test-TrackedProcess -Name 'elasticsearch' }
        Start = { & (Join-Path $PSScriptRoot 'start-local-elasticsearch.ps1') }
        Stop = { Stop-VerifiedProcess -Name 'elasticsearch' }
    },
    [pscustomobject]@{
        Name = 'backend'
        IsRunning = { Test-TrackedProcess -Name 'backend' }
        Start = { Start-LocalBackend }
        Stop = { Stop-VerifiedProcess -Name 'backend' }
    },
    [pscustomobject]@{
        Name = 'frontend'
        IsRunning = { Test-TrackedProcess -Name 'frontend' }
        Start = { Start-LocalFrontend }
        Stop = { Stop-VerifiedProcess -Name 'frontend' }
    }
)
Invoke-LocalStackStart -Components $components
Write-Output 'Portable local stack is ready.'
