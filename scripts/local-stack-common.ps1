$ErrorActionPreference = 'Stop'

$script:ProjectRoot = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
$script:LocalRoot = [IO.Path]::GetFullPath((Join-Path $script:ProjectRoot '.local'))

function Assert-UnderLocalRoot([string]$Path) {
    $resolvedLocal = [IO.Path]::GetFullPath($script:LocalRoot)
    $resolvedTarget = [IO.Path]::GetFullPath($Path)
    if (-not $resolvedTarget.StartsWith(
        $resolvedLocal + [IO.Path]::DirectorySeparatorChar,
        [StringComparison]::OrdinalIgnoreCase)) {
        throw "Path is outside project .local: $resolvedTarget"
    }
    return $resolvedTarget
}

function Initialize-LocalRoot {
    $resolved = [IO.Path]::GetFullPath($script:LocalRoot)
    $expected = [IO.Path]::GetFullPath((Join-Path $script:ProjectRoot '.local'))
    if (-not $resolved.Equals($expected, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing unexpected local root: $resolved"
    }
    [IO.Directory]::CreateDirectory($resolved) | Out-Null
}

function Ensure-LocalDirectory([string]$Path) {
    $safePath = Assert-UnderLocalRoot $Path
    [IO.Directory]::CreateDirectory($safePath) | Out-Null
    return $safePath
}

function Write-Utf8NoBomFile([string]$Path, [string]$Content) {
    $safePath = Assert-UnderLocalRoot $Path
    Ensure-LocalDirectory (Split-Path -Parent $safePath) | Out-Null
    [IO.File]::WriteAllText(
        $safePath, $Content, [Text.UTF8Encoding]::new($false))
}

function ConvertTo-PortablePath([string]$Path) {
    return ([IO.Path]::GetFullPath($Path) -replace '\\', '/')
}

function Quote-CommandArgument([string]$Value) {
    if ($Value.Contains('"')) {
        throw 'Command arguments containing double quotes are not supported.'
    }
    return '"' + $Value + '"'
}

function Assert-RequiredEnvironment([string[]]$Names, [switch]$RejectPlaceholders) {
    foreach ($name in $Names) {
        $value = [Environment]::GetEnvironmentVariable($name, 'Process')
        if ([string]::IsNullOrWhiteSpace($value)) {
            throw "Required local environment value is empty: $name"
        }
        if ($RejectPlaceholders -and $value -match '(?i)(replace-with-|your-[a-z0-9-]*api-key)') {
            throw "Replace the placeholder local environment value: $name"
        }
    }
}

function Import-LocalEnvironment([switch]$RejectPlaceholders) {
    $environmentPath = Assert-UnderLocalRoot((Join-Path $script:LocalRoot 'dev.env.ps1'))
    if (-not (Test-Path -LiteralPath $environmentPath -PathType Leaf)) {
        throw ('Missing .local/dev.env.ps1. Run scripts/setup-local-deps.ps1 ' +
            'and replace every placeholder before starting the stack.')
    }
    . $environmentPath
    if ($RejectPlaceholders) {
        Assert-RequiredEnvironment -RejectPlaceholders -Names @(
            'DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'ADMIN_API_TOKEN',
            'ZAI_API_KEY', 'RAG_AI_ELASTICSEARCH_URL', 'RAG_AI_KNOWLEDGE_INDEX',
            'RAG_AI_EMBEDDING_BASE_URL', 'RAG_AI_EMBEDDING_API_KEY',
            'RAG_AI_EMBEDDING_MODEL', 'RAG_AI_EMBEDDING_DIMENSION',
            'RAG_AI_CHAT_BASE_URL', 'RAG_AI_CHAT_API_KEY', 'RAG_AI_CHAT_MODEL',
            'RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE',
            'LOCAL_KNOWLEDGE_DATA_DIR', 'VITE_API_BASE_URL',
            'VITE_ADMIN_API_TOKEN'
        )
    }
}

function Assert-ZhipuLocalContract {
    $expectedValues = [ordered]@{
        RAG_AI_EMBEDDING_BASE_URL =
            'https://open.bigmodel.cn/api/paas/v4'
        RAG_AI_EMBEDDING_MODEL = 'embedding-3'
        RAG_AI_EMBEDDING_DIMENSION = '2048'
        RAG_AI_CHAT_BASE_URL =
            'https://open.bigmodel.cn/api/paas/v4'
        RAG_AI_CHAT_MODEL = 'glm-4.7'
        RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE = 'JSON_OBJECT'
    }
    foreach ($entry in $expectedValues.GetEnumerator()) {
        $actual = [Environment]::GetEnvironmentVariable(
            $entry.Key, 'Process')
        if ($actual -cne $entry.Value) {
            throw "Local Zhipu contract mismatch: $($entry.Key)"
        }
    }
    foreach ($keyName in @(
        'RAG_AI_EMBEDDING_API_KEY',
        'RAG_AI_CHAT_API_KEY'
    )) {
        $actualKey = [Environment]::GetEnvironmentVariable(
            $keyName, 'Process')
        if ($actualKey -cne $env:ZAI_API_KEY) {
            throw "Local Zhipu contract mismatch: $keyName"
        }
    }
}

function Assert-AsciiMySqlPassword([string]$Password) {
    if ([string]::IsNullOrWhiteSpace($Password)) {
        throw 'DB_PASSWORD must be non-empty.'
    }
    foreach ($character in $Password.ToCharArray()) {
        $codePoint = [int][char]$character
        if ($codePoint -lt 33 -or $codePoint -gt 126) {
            throw ('DB_PASSWORD must contain ASCII characters only ' +
                '(printable characters without spaces).')
        }
    }
    return $Password
}

function Get-MySqlStartupMode(
    [bool]$Tracked,
    [bool]$Provisioned,
    [bool]$NewDataDirectory = $false
) {
    if ($NewDataDirectory) { $Provisioned = $false }
    if ($Tracked -and $Provisioned) { return 'VerifyReady' }
    if ($Tracked) { return 'ResumeProvisioning' }
    if ($Provisioned) { return 'StartAndVerify' }
    return 'StartAndProvision'
}

function Complete-MySqlProvisioning(
    [scriptblock]$Provision,
    [scriptblock]$WaitUntilReady,
    [scriptblock]$WriteMarker
) {
    & $Provision
    & $WaitUntilReady
    & $WriteMarker
}

function Invoke-WithElasticsearchEnvironment(
    [string]$JavaHome,
    [string]$ConfigPath,
    [scriptblock]$Action
) {
    $environmentNames = @('ES_JAVA_HOME', 'ES_PATH_CONF', 'ES_JAVA_OPTS')
    $originalValues = @{}
    foreach ($name in $environmentNames) {
        $originalValues[$name] =
            [Environment]::GetEnvironmentVariable($name, 'Process')
    }
    try {
        [Environment]::SetEnvironmentVariable(
            'ES_JAVA_HOME', $JavaHome, 'Process')
        [Environment]::SetEnvironmentVariable(
            'ES_PATH_CONF', $ConfigPath, 'Process')
        [Environment]::SetEnvironmentVariable(
            'ES_JAVA_OPTS', $null, 'Process')
        & $Action
    } finally {
        foreach ($name in $environmentNames) {
            [Environment]::SetEnvironmentVariable(
                $name, $originalValues[$name], 'Process')
        }
    }
}

function Ensure-ElasticsearchConfigFiles(
    [string]$DistributionConfigDirectory,
    [string]$RuntimeConfigDirectory
) {
    $requiredFiles = @('jvm.options', 'log4j2.properties')
    $validatedFiles = @()
    foreach ($fileName in $requiredFiles) {
        $sourcePath = Join-Path $DistributionConfigDirectory $fileName
        if (-not (Test-Path -LiteralPath $sourcePath -PathType Leaf)) {
            throw "Required Elasticsearch distribution config file not found: $sourcePath"
        }
        $targetPath = Join-Path $RuntimeConfigDirectory $fileName
        if ((Test-Path -LiteralPath $targetPath) -and
            -not (Test-Path -LiteralPath $targetPath -PathType Leaf)) {
            throw "Elasticsearch runtime config path is not a file: $targetPath"
        }
        $validatedFiles += [pscustomobject]@{
            Source = $sourcePath
            Target = $targetPath
        }
    }
    foreach ($file in $validatedFiles) {
        if (-not (Test-Path -LiteralPath $file.Target)) {
            [IO.File]::Copy($file.Source, $file.Target, $false)
        }
    }
}
function Test-IsAllowedFrontendEnvironmentName([string]$Name) {
    return @('VITE_API_BASE_URL', 'VITE_ADMIN_API_TOKEN') -contains $Name
}

function Test-IsManagedFrontendEnvironmentName([string]$Name) {
    if (Test-IsAllowedFrontendEnvironmentName -Name $Name) { return $true }
    if ($Name -eq 'MYSQL_PWD') { return $true }
    return $Name -match '(?i)^(RAG_AI_|DB_|ZAI_|OPENAI_|ADMIN_|VITE_)'
}

function Test-ShouldScrubFrontendEnvironmentName([string]$Name) {
    return (Test-IsManagedFrontendEnvironmentName -Name $Name) -and
        -not (Test-IsAllowedFrontendEnvironmentName -Name $Name)
}

function Invoke-WithFrontendEnvironment([scriptblock]$Action) {
    $originalValues = @{}
    $before = [Environment]::GetEnvironmentVariables('Process')
    foreach ($entryName in @($before.Keys)) {
        $name = [string]$entryName
        if (Test-IsManagedFrontendEnvironmentName -Name $name) {
            $originalValues[$name] = [string]$before[$entryName]
        }
        if (Test-ShouldScrubFrontendEnvironmentName -Name $name) {
            [Environment]::SetEnvironmentVariable($name, $null, 'Process')
        }
    }
    try {
        & $Action
    } finally {
        $after = [Environment]::GetEnvironmentVariables('Process')
        foreach ($entryName in @($after.Keys)) {
            $name = [string]$entryName
            if (Test-IsManagedFrontendEnvironmentName -Name $name) {
                [Environment]::SetEnvironmentVariable($name, $null, 'Process')
            }
        }
        foreach ($name in $originalValues.Keys) {
            [Environment]::SetEnvironmentVariable(
                [string]$name, [string]$originalValues[$name], 'Process')
        }
    }
}

function Test-TcpPort([string]$HostName, [int]$Port) {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $result = $client.BeginConnect($HostName, $Port, $null, $null)
        if (-not $result.AsyncWaitHandle.WaitOne(500)) { return $false }
        $client.EndConnect($result)
        return $true
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

function Wait-TcpPort(
    [string]$HostName, [int]$Port, [int]$TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $client = [Net.Sockets.TcpClient]::new()
        try {
            $client.Connect($HostName, $Port)
            return
        } catch {
            Start-Sleep -Milliseconds 500
        } finally {
            $client.Dispose()
        }
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for ${HostName}:$Port"
}

function Test-HttpStatusAccepted(
    [int]$ActualStatusCode,
    [int]$ExpectedStatusCode = 0
) {
    if ($ExpectedStatusCode -gt 0) {
        return $ActualStatusCode -eq $ExpectedStatusCode
    }
    return $ActualStatusCode -ge 200 -and $ActualStatusCode -lt 300
}
function Wait-HttpEndpoint(
    [string]$Uri,
    [int]$TimeoutSeconds,
    [int]$RequestTimeoutSeconds = 5,
    [int]$ExpectedStatusCode = 0
) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        try {
            $response = Invoke-WebRequest -UseBasicParsing -Uri $Uri `
                -TimeoutSec $RequestTimeoutSeconds
            $accepted = Test-HttpStatusAccepted `
                -ActualStatusCode $response.StatusCode `
                -ExpectedStatusCode $ExpectedStatusCode
            if ($accepted) { return $response }
        } catch {
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for HTTP endpoint: $Uri"
}

function Assert-PortAvailable([string]$HostName, [int]$Port, [string]$Component) {
    if (Test-TcpPort -HostName $HostName -Port $Port) {
        throw ("$Component cannot start because ${HostName}:$Port is already " +
            'in use by a process not verified by this project.')
    }
}

function Get-PidRecordPath([string]$Name) {
    $runDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'run'))
    return Assert-UnderLocalRoot((Join-Path $runDirectory "$Name.json"))
}

function Get-ProcessIdentity([int]$ProcessId) {
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if (-not $process) { return $null }
    $cimProcess = Get-CimInstance -ClassName Win32_Process -Filter "ProcessId = $ProcessId" -ErrorAction Stop
    if (-not $cimProcess -or [string]::IsNullOrWhiteSpace($cimProcess.ExecutablePath) -or
        [string]::IsNullOrWhiteSpace($cimProcess.CommandLine)) {
        throw "Cannot verify process identity for PID $ProcessId."
    }
    return [pscustomobject]@{
        Pid = $ProcessId
        ExecutablePath = [IO.Path]::GetFullPath($cimProcess.ExecutablePath)
        CommandLine = [string]$cimProcess.CommandLine
        StartedAtUtc = $process.StartTime.ToUniversalTime().ToString('o')
    }
}

function Test-CommandLineHasExactToken(
    [string]$CommandLine,
    [string]$Token
) {
    if ([string]::IsNullOrWhiteSpace($Token)) { return $false }
    $escapedToken = [regex]::Escape($Token)
    $alternatives = @()
    $alternatives += '"' + $escapedToken + '"'
    $alternatives += $escapedToken
    $equalsIndex = $Token.IndexOf('=')
    if ($equalsIndex -gt 0) {
        $key = [regex]::Escape($Token.Substring(0, $equalsIndex + 1))
        $value = [regex]::Escape($Token.Substring($equalsIndex + 1))
        $alternatives += $key + '"' + $value + '"'
    }
    $pattern = '(?i)(?:^|\s)(?:' + ($alternatives -join '|') + ')(?=\s|$)'
    return [regex]::IsMatch($CommandLine, $pattern)
}

function Assert-ComponentProcessIdentity(
    [object]$Identity,
    [string]$ExpectedExecutable,
    [string[]]$RequiredCommandLineTokens,
    [string]$Component
) {
    if (-not $Identity) { throw "$Component process identity is missing." }
    $actualExecutable = [IO.Path]::GetFullPath([string]$Identity.ExecutablePath)
    $expectedPath = [IO.Path]::GetFullPath($ExpectedExecutable)
    if (-not $actualExecutable.Equals(
        $expectedPath, [StringComparison]::OrdinalIgnoreCase)) {
        throw "$Component process executable mismatch: $actualExecutable"
    }
    foreach ($token in $RequiredCommandLineTokens) {
        if (-not (Test-CommandLineHasExactToken `
            -CommandLine ([string]$Identity.CommandLine) -Token $token)) {
            throw "$Component process command line mismatch: missing exact token $token"
        }
    }
    return $Identity
}

function Write-PidRecord(
    [string]$Name,
    [int]$ProcessId,
    [string]$ExpectedExecutable = '',
    [string[]]$RequiredCommandLineTokens = @()
) {
    $identity = $null
    $deadline = (Get-Date).AddSeconds(5)
    do {
        $identity = Get-ProcessIdentity -ProcessId $ProcessId
        if (-not $identity) { Start-Sleep -Milliseconds 100 }
    } while (-not $identity -and (Get-Date) -lt $deadline)
    if (-not $identity) { throw "Cannot record $Name because PID $ProcessId exited during startup." }
    if (-not [string]::IsNullOrWhiteSpace($ExpectedExecutable)) {
        Assert-ComponentProcessIdentity -Identity $identity `
            -ExpectedExecutable $ExpectedExecutable `
            -RequiredCommandLineTokens $RequiredCommandLineTokens `
            -Component $Name | Out-Null
    } elseif ($identity.CommandLine.IndexOf(
        $script:ProjectRoot, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw ("Cannot record $Name because its command line does not contain " +
            "this project root: $($identity.CommandLine)")
    }
    $record = [ordered]@{
        Pid = $identity.Pid
        ExecutablePath = $identity.ExecutablePath
        CommandLine = $identity.CommandLine
        ProjectRoot = $script:ProjectRoot
        StartedAtUtc = $identity.StartedAtUtc
    }
    $recordPath = Get-PidRecordPath -Name $Name
    $record | ConvertTo-Json | Set-Content -LiteralPath $recordPath -Encoding UTF8
    return [pscustomobject]$record
}

function Read-PidRecord([string]$Name) {
    $recordPath = Get-PidRecordPath -Name $Name
    if (-not (Test-Path -LiteralPath $recordPath -PathType Leaf)) { return $null }
    try {
        $record = Get-Content -Raw -LiteralPath $recordPath | ConvertFrom-Json
    } catch {
        throw "Invalid PID metadata for ${Name}: $recordPath"
    }
    foreach ($field in @('Pid', 'ExecutablePath', 'CommandLine', 'ProjectRoot', 'StartedAtUtc')) {
        if ($null -eq $record.$field -or [string]::IsNullOrWhiteSpace([string]$record.$field)) {
            throw "Invalid PID metadata for $Name; missing $field."
        }
    }
    if ([int]$record.Pid -le 0) { throw "Invalid PID metadata for $Name; PID must be positive." }
    return $record
}

function Assert-ProcessMatchesRecord([string]$Name, [object]$Record) {
    $identity = Get-ProcessIdentity -ProcessId ([int]$Record.Pid)
    if (-not $identity) { return $null }
    $currentExecutable = [IO.Path]::GetFullPath($identity.ExecutablePath)
    $recordedExecutable = [IO.Path]::GetFullPath([string]$Record.ExecutablePath)
    $currentCommandLine = [string]$identity.CommandLine
    $recordedProjectRoot = [IO.Path]::GetFullPath([string]$Record.ProjectRoot)
    $recordedStartTime = [string]$Record.StartedAtUtc
    $matches = $currentExecutable.Equals($recordedExecutable, [StringComparison]::OrdinalIgnoreCase) -and
        $recordedProjectRoot.Equals($script:ProjectRoot, [StringComparison]::OrdinalIgnoreCase) -and
        $currentCommandLine.Equals([string]$Record.CommandLine, [StringComparison]::Ordinal) -and
        ($currentCommandLine.IndexOf($script:ProjectRoot, [StringComparison]::OrdinalIgnoreCase) -ge 0) -and
        $identity.StartedAtUtc.Equals($recordedStartTime, [StringComparison]::Ordinal)
    if (-not $matches) {
        throw ("PID identity mismatch for $Name. Refusing to stop or replace " +
            "PID $($Record.Pid).")
    }
    return $identity
}

function Test-TrackedProcess([string]$Name) {
    $record = Read-PidRecord -Name $Name
    if (-not $record) { return $false }
    $identity = Assert-ProcessMatchesRecord -Name $Name -Record $record
    if ($identity) { return $true }
    $recordPath = Get-PidRecordPath -Name $Name
    Remove-Item -LiteralPath $recordPath -Force
    return $false
}

function Start-TrackedProcess(
    [string]$Name,
    [string]$FilePath,
    [string[]]$ArgumentList,
    [string]$WorkingDirectory,
    [string]$StandardOutputPath,
    [string]$StandardErrorPath
) {
    $safeOutput = Assert-UnderLocalRoot $StandardOutputPath
    $safeError = Assert-UnderLocalRoot $StandardErrorPath
    Ensure-LocalDirectory (Split-Path -Parent $safeOutput) | Out-Null
    Ensure-LocalDirectory (Split-Path -Parent $safeError) | Out-Null
    $process = Start-Process -FilePath $FilePath -ArgumentList $ArgumentList `
        -WorkingDirectory $WorkingDirectory -RedirectStandardOutput $safeOutput `
        -RedirectStandardError $safeError -WindowStyle Hidden -PassThru
    try {
        Write-PidRecord -Name $Name -ProcessId $process.Id | Out-Null
    } catch {
        Stop-Process -Id $process.Id -ErrorAction SilentlyContinue
        throw
    }
    return $process
}

function Normalize-ProcessPathEnvironment {
    $environment = [Environment]::GetEnvironmentVariables('Process')
    $pathEntries = @(
        $environment.GetEnumerator() |
            Where-Object { [string]$_.Key -ieq 'path' }
    )
    if ($pathEntries.Count -eq 0) {
        throw 'The process environment does not contain a Path variable.'
    }
    if ($pathEntries.Count -eq 1) { return }

    $segments = New-Object Collections.Generic.List[string]
    $seen = New-Object 'Collections.Generic.HashSet[string]' (
        [StringComparer]::OrdinalIgnoreCase)
    foreach ($entry in $pathEntries) {
        foreach ($segment in ([string]$entry.Value -split ';')) {
            if (-not [string]::IsNullOrWhiteSpace($segment) -and
                $seen.Add($segment)) {
                $segments.Add($segment)
            }
        }
    }
    foreach ($entry in $pathEntries) {
        [Environment]::SetEnvironmentVariable(
            [string]$entry.Key, $null, 'Process')
    }
    [Environment]::SetEnvironmentVariable(
        'Path', ($segments -join ';'), 'Process')
}


function Invoke-LocalStackStart([object[]]$Components) {
    Normalize-ProcessPathEnvironment
    $newlyStarted = New-Object Collections.Generic.List[object]
    try {
        foreach ($component in $Components) {
            foreach ($property in @('Name', 'IsRunning', 'Start', 'Stop')) {
                if ($null -eq $component.$property) {
                    throw "Invalid local-stack component; missing $property."
                }
            }
            $wasRunning = [bool](& $component.IsRunning)
            try {
                & $component.Start
            } catch {
                if (-not $wasRunning) {
                    try {
                        if ([bool](& $component.IsRunning)) {
                            $newlyStarted.Add($component)
                        }
                    } catch {
                    }
                }
                throw
            }
            $isRunning = [bool](& $component.IsRunning)
            if (-not $isRunning) {
                throw "$($component.Name) did not produce verified PID metadata."
            }
            if (-not $wasRunning) { $newlyStarted.Add($component) }
        }
    } catch {
        $startupError = $_
        $rollbackErrors = New-Object Collections.Generic.List[string]
        for ($index = $newlyStarted.Count - 1; $index -ge 0; $index--) {
            try {
                & $newlyStarted[$index].Stop
            } catch {
                $rollbackErrors.Add(
                    "$($newlyStarted[$index].Name): $($_.Exception.Message)")
            }
        }
        if ($rollbackErrors.Count -gt 0) {
            throw ("$($startupError.Exception.Message) Rollback failure(s): " +
                ($rollbackErrors -join '; '))
        }
        throw $startupError
    }
}

function Stop-VerifiedProcess([string]$Name) {
    $record = Read-PidRecord -Name $Name
    if (-not $record) {
        Write-Output "$Name is not recorded as running."
        return
    }
    $identity = Assert-ProcessMatchesRecord -Name $Name -Record $record
    $recordPath = Get-PidRecordPath -Name $Name
    if (-not $identity) {
        Remove-Item -LiteralPath $recordPath -Force
        Write-Output "Removed stale PID metadata for $Name."
        return
    }
    Stop-Process -Id ([int]$record.Pid) -ErrorAction Stop
    $process = Get-Process -Id ([int]$record.Pid) -ErrorAction SilentlyContinue
    if ($process -and -not $process.WaitForExit(15000)) {
        throw "Timed out stopping verified process $Name."
    }
    Remove-Item -LiteralPath $recordPath -Force
    Write-Output "Stopped $Name (PID $($record.Pid))."
}
