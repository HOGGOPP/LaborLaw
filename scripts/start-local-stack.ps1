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
    [Environment]::SetEnvironmentVariable('FLYWAY_ENABLED', 'true', 'Process')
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
        Wait-HttpEndpoint -Uri $frontendUri -TimeoutSeconds 30 | Out-Null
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
    $secretNames = @(
        'ZAI_API_KEY', 'RAG_AI_EMBEDDING_API_KEY', 'RAG_AI_CHAT_API_KEY',
        'DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'ADMIN_API_TOKEN')
    $savedValues = @{}
    try {
        foreach ($name in $secretNames) {
            $savedValues[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
            [Environment]::SetEnvironmentVariable($name, $null, 'Process')
        }
        Start-TrackedProcess -Name 'frontend' -FilePath $nodePath -ArgumentList @(
            (Quote-CommandArgument $vitePath), '--host', '127.0.0.1',
            '--port', '5173', '--strictPort') `
            -WorkingDirectory $frontendDirectory `
            -StandardOutputPath (Join-Path $logDirectory 'frontend.out.log') `
            -StandardErrorPath (Join-Path $logDirectory 'frontend.err.log') | Out-Null
    } finally {
        foreach ($name in $secretNames) {
            [Environment]::SetEnvironmentVariable($name, $savedValues[$name], 'Process')
        }
    }
    Wait-HttpEndpoint -Uri $frontendUri -TimeoutSeconds 60 | Out-Null
    Write-Output 'Started project-local frontend on 127.0.0.1:5173.'
}

Initialize-LocalRoot
Import-LocalEnvironment -RejectPlaceholders
& (Join-Path $PSScriptRoot 'start-local-mysql.ps1')
& (Join-Path $PSScriptRoot 'start-local-elasticsearch.ps1')
Start-LocalBackend
Start-LocalFrontend
Write-Output 'Portable local stack is ready.'
