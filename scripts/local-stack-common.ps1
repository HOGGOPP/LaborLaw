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

function Assert-LocalDatabaseTarget {
    $databaseUrl = [Environment]::GetEnvironmentVariable(
        'DB_URL', 'Process')
    $expectedTarget =
        '^jdbc:mysql://127[.]0[.]0[.]1:3306/legal_contract_assistant(?:[?].*)?$'
    if ([string]::IsNullOrWhiteSpace($databaseUrl) -or
        $databaseUrl -cnotmatch $expectedTarget) {
        throw 'DB_URL must target 127.0.0.1:3306/legal_contract_assistant.'
    }
}

function Assert-LocalElasticsearchTarget {
    $elasticsearchUrl = [Environment]::GetEnvironmentVariable(
        'RAG_AI_ELASTICSEARCH_URL', 'Process')
    if ($elasticsearchUrl -cne 'http://127.0.0.1:9200') {
        throw ('RAG_AI_ELASTICSEARCH_URL must be ' +
            'http://127.0.0.1:9200.')
    }
    $knowledgeIndex = [Environment]::GetEnvironmentVariable(
        'RAG_AI_KNOWLEDGE_INDEX', 'Process')
    if (@('legal_knowledge_index_v1', 'legal_knowledge_index_v2') -cnotcontains $knowledgeIndex) {
        throw ('RAG_AI_KNOWLEDGE_INDEX must be ' +
            'legal_knowledge_index_v1 or legal_knowledge_index_v2.')
    }
}

function Assert-LocalMutationTargets {
    Assert-LocalDatabaseTarget
    Assert-LocalElasticsearchTarget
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

function Test-IsManagedApplicationEnvironmentName([string]$Name) {
    if ($Name -eq 'MYSQL_PWD') { return $true }
    return $Name -match ('(?i)^(DB_|ADMIN_|APP_|ZAI_|RAG_|OPENAI_|' +
        'ANTHROPIC_|VITE_|LOCAL_KNOWLEDGE_|ES_|FLYWAY_|' +
        'SPRING_|SERVER_|JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|' +
        'MANAGEMENT_|LOGGING_|MYBATIS_)')
}
function Invoke-WithScopedApplicationEnvironment(
    [string[]]$AllowedNames,
    [hashtable]$Values,
    [scriptblock]$Action
) {
    if (-not $Action) { throw 'Scoped environment action is required.' }
    $allowed = New-Object 'Collections.Generic.HashSet[string]' (
        [StringComparer]::OrdinalIgnoreCase)
    foreach ($name in @($AllowedNames)) {
        if ([string]::IsNullOrWhiteSpace($name)) { continue }
        $allowed.Add($name) | Out-Null
    }
    foreach ($entryName in @($Values.Keys)) {
        if (-not $allowed.Contains([string]$entryName)) {
            throw "Scoped environment value is not allowlisted: $entryName"
        }
    }
    $before = [Environment]::GetEnvironmentVariables('Process')
    $originalValues = @{}
    foreach ($entryName in @($before.Keys)) {
        $name = [string]$entryName
        if (Test-IsManagedApplicationEnvironmentName -Name $name) {
            $originalValues[$name] = [string]$before[$entryName]
        }
    }
    try {
        foreach ($name in $originalValues.Keys) {
            [Environment]::SetEnvironmentVariable([string]$name, $null, 'Process')
        }
        foreach ($entryName in @($Values.Keys)) {
            [Environment]::SetEnvironmentVariable(
                [string]$entryName, [string]$Values[$entryName], 'Process')
        }
        & $Action
    } finally {
        $after = [Environment]::GetEnvironmentVariables('Process')
        foreach ($entryName in @($after.Keys)) {
            $name = [string]$entryName
            if (Test-IsManagedApplicationEnvironmentName -Name $name) {
                [Environment]::SetEnvironmentVariable($name, $null, 'Process')
            }
        }
        foreach ($name in $originalValues.Keys) {
            [Environment]::SetEnvironmentVariable(
                [string]$name, [string]$originalValues[$name], 'Process')
        }
    }
}

function Invoke-WithElasticsearchEnvironment(
    [string]$JavaHome,
    [string]$ConfigPath,
    [scriptblock]$Action
) {
    $values = @{
        ES_JAVA_HOME = $JavaHome
        ES_PATH_CONF = $ConfigPath
    }
    Invoke-WithScopedApplicationEnvironment `
        -AllowedNames @('ES_JAVA_HOME', 'ES_PATH_CONF') `
        -Values $values -Action $Action
}

function Invoke-WithMySqlServerEnvironment([scriptblock]$Action) {
    Invoke-WithScopedApplicationEnvironment `
        -AllowedNames @() -Values @{} -Action $Action
}

function Invoke-WithMySqlClientEnvironment(
    [string]$Password,
    [scriptblock]$Action
) {
    $values = @{}
    if (-not [string]::IsNullOrEmpty($Password)) {
        $values.MYSQL_PWD = $Password
    }
    Invoke-WithScopedApplicationEnvironment `
        -AllowedNames @('MYSQL_PWD') -Values $values -Action $Action
}

function Invoke-WithBackendEnvironment([scriptblock]$Action) {
    $allowedNames = @(
        'DB_URL',
        'DB_USERNAME',
        'DB_PASSWORD',
        'ADMIN_ACCOUNTS',
        'ADMIN_API_TOKEN',
        'RAG_AI_ELASTICSEARCH_URL',
        'RAG_AI_ELASTICSEARCH_USERNAME',
        'RAG_AI_ELASTICSEARCH_PASSWORD',
        'RAG_AI_KNOWLEDGE_INDEX',
        'RAG_AI_EMBEDDING_BASE_URL',
        'RAG_AI_EMBEDDING_API_KEY',
        'RAG_AI_EMBEDDING_MODEL',
        'RAG_AI_EMBEDDING_DIMENSION',
        'RAG_AI_CHAT_BASE_URL',
        'RAG_AI_CHAT_API_KEY',
        'RAG_AI_CHAT_MODEL',
        'RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE',
        'RAG_QA_TOP_K',
        'RAG_RETRIEVAL_MODE',
        'RAG_RETRIEVAL_MAX_CHUNKS_PER_VERSION',
        'RAG_QA_MIN_SCORE',
        'RAG_QA_MAX_QUOTE_CHARS',
        'RAG_QA_MAX_CONTEXT_CHARS',
        'RAG_QA_SESSION_DAYS',
        'RAG_QA_SEQUENCE_RETRIES',
        'RAG_QA_STALE_AFTER',
        'RAG_AGENT_ENABLED',
        'RAG_AGENT_TOOLS_ENABLED',
        'RAG_AGENT_TOTAL_BUDGET',
        'RAG_AGENT_MAX_RETRIEVAL_STEPS',
        'RAG_AGENT_MAX_CONCURRENCY',
        'RAG_AGENT_BM25_LONG_QUERY_ENABLED',
        'RAG_AGENT_BM25_LONG_QUERY_THRESHOLD',
        'RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT',
        'RAG_CONTRACT_REVIEW_ENABLED',
        'LOCAL_KNOWLEDGE_IMPORT_ENABLED',
        'LOCAL_KNOWLEDGE_DATA_DIR',
        'SPRING_DATASOURCE_PASSWORD',
        'SPRING_FLYWAY_PASSWORD'
    )
    $values = @{}
    foreach ($name in $allowedNames) {
        $value = [Environment]::GetEnvironmentVariable($name, 'Process')
        if ($null -ne $value) {
            $values[$name] = $value
        }
    }
    $databasePassword = [Environment]::GetEnvironmentVariable(
        'DB_PASSWORD', 'Process')
    if ($null -ne $databasePassword) {
        $values.SPRING_DATASOURCE_PASSWORD = $databasePassword
        $values.SPRING_FLYWAY_PASSWORD = $databasePassword
    }
    Invoke-WithScopedApplicationEnvironment `
        -AllowedNames $allowedNames -Values $values -Action $Action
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
    return @('VITE_API_BASE_URL', 'VITE_ADMIN_API_TOKEN', 'VITE_CONTRACT_REVIEW_ENABLED') -contains $Name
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
    $processHandle = $null
    try {
        $processHandle = $process.SafeHandle
        if (-not $processHandle -or $processHandle.IsInvalid -or
            $processHandle.IsClosed) {
            throw "Cannot acquire a stable process handle for PID $ProcessId."
        }
        $cimProcess = Get-CimInstance -ClassName Win32_Process `
            -Filter "ProcessId = $ProcessId" -ErrorAction Stop
        if (-not $cimProcess -or
            [string]::IsNullOrWhiteSpace($cimProcess.ExecutablePath) -or
            [string]::IsNullOrWhiteSpace($cimProcess.CommandLine)) {
            throw "Cannot verify process identity for PID $ProcessId."
        }
        return [pscustomobject]@{
            Pid = $ProcessId
            Process = $process
            ProcessHandle = $processHandle
            ExecutablePath = [IO.Path]::GetFullPath($cimProcess.ExecutablePath)
            CommandLine = [string]$cimProcess.CommandLine
            StartedAtUtc = $process.StartTime.ToUniversalTime().ToString('o')
        }
    } catch {
        if ($processHandle -and -not $processHandle.IsClosed) {
            $processHandle.Dispose()
        }
        $process.Dispose()
        throw
    }
}

function Close-ProcessIdentity([object]$Identity) {
    if (-not $Identity) { return }
    if ($Identity.ProcessHandle -and -not $Identity.ProcessHandle.IsClosed) {
        $Identity.ProcessHandle.Dispose()
    }
    if ($Identity.Process) {
        $Identity.Process.Dispose()
    }
}

function Stop-ValidatedProcessIdentity(
    [object]$Identity,
    [string]$Component
) {
    if (-not $Identity -or -not $Identity.Process -or
        -not $Identity.ProcessHandle -or $Identity.ProcessHandle.IsInvalid -or
        $Identity.ProcessHandle.IsClosed) {
        throw "$Component validated process handle is missing or invalid."
    }
    $process = $Identity.Process
    try {
        $process.Refresh()
        if ($process.HasExited) { return }
        $process.Kill()
        if (-not $process.WaitForExit(15000)) {
            throw "Timed out stopping validated process $Component."
        }
    } finally {
        Close-ProcessIdentity -Identity $Identity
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
    try {
        $actualExecutable = [IO.Path]::GetFullPath(
            [string]$Identity.ExecutablePath)
        $expectedPath = [IO.Path]::GetFullPath($ExpectedExecutable)
        if (-not $actualExecutable.Equals(
            $expectedPath, [StringComparison]::OrdinalIgnoreCase)) {
            throw "$Component process executable mismatch: $actualExecutable"
        }
        foreach ($token in $RequiredCommandLineTokens) {
            if (-not (Test-CommandLineHasExactToken `
                -CommandLine ([string]$Identity.CommandLine) -Token $token)) {
                throw ("$Component process command line mismatch: " +
                    "missing exact token $token")
            }
        }
        return $Identity
    } catch {
        Close-ProcessIdentity -Identity $Identity
        throw
    }
}
function Write-PidRecord(
    [string]$Name,
    [int]$ProcessId,
    [string]$ExpectedExecutable = '',
    [string[]]$RequiredCommandLineTokens = @()
) {
    $identity = $null
    try {
        $deadline = (Get-Date).AddSeconds(5)
        do {
            $identity = Get-ProcessIdentity -ProcessId $ProcessId
            if (-not $identity) { Start-Sleep -Milliseconds 100 }
        } while (-not $identity -and (Get-Date) -lt $deadline)
        if (-not $identity) {
            throw "Cannot record $Name because PID $ProcessId exited during startup."
        }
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
        $record | ConvertTo-Json |
            Set-Content -LiteralPath $recordPath -Encoding UTF8
        return [pscustomobject]$record
    } finally {
        if ($identity) {
            Close-ProcessIdentity -Identity $identity
        }
    }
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
    try {
        $currentExecutable = [IO.Path]::GetFullPath($identity.ExecutablePath)
        $recordedExecutable = [IO.Path]::GetFullPath(
            [string]$Record.ExecutablePath)
        $currentCommandLine = [string]$identity.CommandLine
        $recordedProjectRoot = [IO.Path]::GetFullPath(
            [string]$Record.ProjectRoot)
        $recordedStartTime = [string]$Record.StartedAtUtc
        $matches = $currentExecutable.Equals(
            $recordedExecutable, [StringComparison]::OrdinalIgnoreCase) -and
            $recordedProjectRoot.Equals(
                $script:ProjectRoot, [StringComparison]::OrdinalIgnoreCase) -and
            $currentCommandLine.Equals(
                [string]$Record.CommandLine, [StringComparison]::Ordinal) -and
            ($currentCommandLine.IndexOf(
                $script:ProjectRoot,
                [StringComparison]::OrdinalIgnoreCase) -ge 0) -and
            $identity.StartedAtUtc.Equals(
                $recordedStartTime, [StringComparison]::Ordinal)
        if (-not $matches) {
            throw ("PID identity mismatch for $Name. Refusing to stop or replace " +
                "PID $($Record.Pid).")
        }
        return $identity
    } catch {
        Close-ProcessIdentity -Identity $identity
        throw
    }
}
function Test-TrackedProcess([string]$Name) {
    $record = Read-PidRecord -Name $Name
    if (-not $record) { return $false }
    $identity = $null
    try {
        $identity = Assert-ProcessMatchesRecord -Name $Name -Record $record
        if ($identity) { return $true }
        $recordPath = Get-PidRecordPath -Name $Name
        Remove-Item -LiteralPath $recordPath -Force
        return $false
    } finally {
        if ($identity) {
            Close-ProcessIdentity -Identity $identity
        }
    }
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
    $startupIdentity = $null
    try {
        $processHandle = $process.SafeHandle
        if (-not $processHandle -or $processHandle.IsInvalid -or
            $processHandle.IsClosed) {
            throw "Cannot acquire a stable startup handle for $Name."
        }
        $startupIdentity = [pscustomobject]@{
            Pid = $process.Id
            Process = $process
            ProcessHandle = $processHandle
        }
        Write-PidRecord -Name $Name -ProcessId $process.Id | Out-Null
    } catch {
        $recordingError = $_
        $cleanupErrors = [Collections.Generic.List[string]]::new()
        if ($startupIdentity) {
            try {
                Stop-ValidatedProcessIdentity -Identity $startupIdentity `
                    -Component "$Name startup cleanup"
            } catch {
                $cleanupErrors.Add($_.Exception.Message)
            }
        } else {
            try {
                $process.Dispose()
            } catch {
                $cleanupErrors.Add($_.Exception.Message)
            }
        }
        if ($cleanupErrors.Count -gt 0) {
            throw ($recordingError.Exception.Message + ' Cleanup failure(s): ' +
                ($cleanupErrors -join '; '))
        }
        throw $recordingError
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
    Stop-ValidatedProcessIdentity -Identity $identity -Component $Name
    Remove-Item -LiteralPath $recordPath -Force
    Write-Output "Stopped $Name (PID $($record.Pid))."
}
