$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

function Read-ProjectFile([string]$RelativePath) {
    $content = Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $projectRoot $RelativePath)
    return $content.Replace("`r`n", "`n")
}

function Assert-Contains(
    [string]$Content,
    [string]$Pattern,
    [string]$Message
) {
    if ($Content -notmatch $Pattern) {
        throw $Message
    }
}

function Assert-Ordered(
    [string]$Content,
    [string[]]$Markers,
    [string]$Message
) {
    $lastIndex = -1
    foreach ($marker in $Markers) {
        $index = $Content.LastIndexOf($marker, [StringComparison]::OrdinalIgnoreCase)
        if ($index -lt 0 -or $index -le $lastIndex) {
            throw "$Message Missing or out-of-order marker: $marker"
        }
        $lastIndex = $index
    }
}

function Assert-ThrowsLike(
    [scriptblock]$Action,
    [string]$ExpectedMessage,
    [string]$FailureMessage
) {
    $thrown = $null
    try { & $Action } catch { $thrown = $_ }
    if (-not $thrown) { throw $FailureMessage }
    if ($thrown.Exception.Message -notlike $ExpectedMessage) {
        throw ("$FailureMessage Unexpected message: " + $thrown.Exception.Message)
    }
}

function Get-CommandParameterNames(
    [string]$RelativePath,
    [string]$CommandName
) {
    $tokens = $null
    $errors = $null
    $ast = [Management.Automation.Language.Parser]::ParseFile(
        (Join-Path $projectRoot $RelativePath), [ref]$tokens, [ref]$errors)
    if ($errors.Count -gt 0) {
        throw "Cannot inspect invalid PowerShell file: $RelativePath"
    }
    $commands = @($ast.FindAll({
        param($node)
        $node -is [Management.Automation.Language.CommandAst] -and
            $node.GetCommandName() -eq $CommandName
    }, $true))
    return @($commands | ForEach-Object {
        $_.CommandElements |
            Where-Object {
                $_ -is [Management.Automation.Language.CommandParameterAst]
            } |
            ForEach-Object { $_.ParameterName }
    })
}
function Get-CommandStartOffsets(
    [string]$RelativePath,
    [string]$CommandName
) {
    $tokens = $null
    $errors = $null
    $ast = [Management.Automation.Language.Parser]::ParseFile(
        (Join-Path $projectRoot $RelativePath), [ref]$tokens, [ref]$errors)
    if ($errors.Count -gt 0) {
        throw "Cannot inspect invalid PowerShell file: $RelativePath"
    }
    return @($ast.FindAll({
        param($node)
        $node -is [Management.Automation.Language.CommandAst] -and
            $node.GetCommandName() -eq $CommandName
    }, $true) | ForEach-Object { $_.Extent.StartOffset })
}
$required = @(
    'config/dev.env.example.ps1',
    'scripts/local-stack-common.ps1',
    'scripts/setup-local-deps.ps1',
    'scripts/start-local-mysql.ps1',
    'scripts/start-local-elasticsearch.ps1',
    'scripts/start-local-stack.ps1',
    'scripts/import-local-knowledge.ps1',
    'scripts/verify-local-stack.ps1',
    'scripts/stop-local-stack.ps1'
)
foreach ($path in $required) {
    if (-not (Test-Path -LiteralPath (Join-Path $projectRoot $path))) {
        throw "Missing local-stack file: $path"
    }
}

$gitignore = Read-ProjectFile '.gitignore'
Assert-Contains $gitignore '(?m)^\.local/$' `
    'Project-local runtime state must be ignored by Git.'

$environmentTemplate = Read-ProjectFile 'config/dev.env.example.ps1'
$zaiPlaceholder = 'replace-with-your-' + 'zhipu-api-key'
$requiredEnvironmentLines = @(
    "`$env:DB_URL='jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'",
    "`$env:DB_USERNAME='laborlaw_app'",
    "`$env:DB_PASSWORD='replace-with-a-local-non-empty-password'",
    "`$env:ADMIN_API_TOKEN='replace-with-a-local-admin-token'",
    "`$env:ZAI_API_KEY='$zaiPlaceholder'",
    "`$env:RAG_AI_ELASTICSEARCH_URL='http://127.0.0.1:9200'",
    "`$env:RAG_AI_KNOWLEDGE_INDEX='legal_knowledge_index_v1'",
    "`$env:RAG_AI_EMBEDDING_API_KEY=`$env:ZAI_API_KEY",
    "`$env:RAG_AI_CHAT_API_KEY=`$env:ZAI_API_KEY",
    "`$env:LOCAL_KNOWLEDGE_IMPORT_ENABLED='true'",
    "`$env:LOCAL_KNOWLEDGE_DATA_DIR='../request/data'",
    "`$env:VITE_API_BASE_URL='http://127.0.0.1:8080'",
    "`$env:VITE_ADMIN_API_TOKEN=`$env:ADMIN_API_TOKEN"
)
foreach ($line in $requiredEnvironmentLines) {
    if ($environmentTemplate.IndexOf($line, [StringComparison]::Ordinal) -lt 0) {
        throw "Environment template is missing required line: $line"
    }
}

$common = Read-ProjectFile 'scripts/local-stack-common.ps1'
Assert-Contains $common 'function\s+Assert-UnderLocalRoot' `
    'The common script must define Assert-UnderLocalRoot.'
Assert-Contains $common '\[IO\.Path\]::GetFullPath\(\$script:LocalRoot\)' `
    'Local containment must compare canonical absolute paths.'
Assert-Contains $common '\[StringComparison\]::OrdinalIgnoreCase' `
    'Local containment and identity checks must be case-insensitive.'
Assert-Contains $common 'function\s+Wait-TcpPort' `
    'The common script must provide bounded TCP readiness.'
Assert-Contains $common '\.AddSeconds\(\$TimeoutSeconds\)' `
    'Readiness waits must use a caller-supplied deadline.'
Assert-Contains $common 'WindowStyle Hidden' `
    'Tracked processes must start hidden.'
Assert-Contains $common 'function\s+Normalize-ProcessPathEnvironment' `
    'Tracked process startup must normalize duplicate Path/PATH keys.'
Assert-Contains $common 'Invoke-LocalStackStart[\s\S]*Normalize-ProcessPathEnvironment' `
    'Local stack startup must normalize the inherited path before components start.'
foreach ($field in @('Pid', 'ExecutablePath', 'CommandLine', 'ProjectRoot', 'StartedAtUtc')) {
    Assert-Contains $common $field "PID metadata must include $field."
}
Assert-Contains $common 'currentExecutable' `
    'Shutdown verification must inspect the current executable.'
Assert-Contains $common 'currentCommandLine' `
    'Shutdown verification must inspect the current command line.'
Assert-Contains $common 'record\.ProjectRoot' `
    'Shutdown verification must compare the recorded project root.'
Assert-Contains $common 'record\.StartedAtUtc' `
    'Shutdown verification must compare process start time to prevent PID reuse.'
Assert-Contains $common 'Refusing to stop' `
    'Shutdown must refuse identity mismatches.'
Assert-Contains $common 'Process\s*=\s*\$process' `
    'Verified process identity must retain the validated process handle.'
Assert-Contains $common '\$processHandle\s*=\s*\$process\.SafeHandle' `
    'Verified process identity must eagerly acquire the native process handle.'
Assert-Contains $common 'ProcessHandle\s*=\s*\$processHandle' `
    'Verified process identity must retain the acquired native process handle.'
Assert-Contains $common 'function\s+Stop-ValidatedProcessIdentity' `
    'Shutdown must stop through a retained validated process handle.'
Assert-Contains $common '(?s)function\s+Stop-VerifiedProcess.+Stop-ValidatedProcessIdentity' `
    'Tracked shutdown must use the validated process identity handle.'
Assert-Contains $common '(?s)function\s+Start-TrackedProcess.+\.SafeHandle.+Write-PidRecord' `
    'Tracked startup must acquire a native handle before PID recording.'
Assert-Contains $common '(?s)function\s+Start-TrackedProcess.+Stop-ValidatedProcessIdentity' `
    'Tracked startup failure cleanup must stop through its retained identity.'
$startTrackedDefinition = [regex]::Match(
    $common,
    '(?s)function\s+Start-TrackedProcess.+?(?=\r?\nfunction\s+Normalize-ProcessPathEnvironment)')
if (-not $startTrackedDefinition.Success) {
    throw 'Cannot isolate Start-TrackedProcess for cleanup safety checks.'
}
if ($startTrackedDefinition.Value -match '\bStop-Process\b') {
    throw 'Tracked startup failure cleanup must not re-resolve a numeric PID.'
}
Assert-Contains $common 'function\s+Invoke-WithScopedApplicationEnvironment' `
    'Common helpers must provide an exact managed-environment scope.'
Assert-Contains $common 'function\s+Invoke-WithMySqlServerEnvironment' `
    'MySQL server launch must have a component-specific environment scope.'
Assert-Contains $common 'function\s+Invoke-WithMySqlClientEnvironment' `
    'MySQL client launch must have a component-specific environment scope.'
Assert-Contains $common '(?s)Invoke-WithElasticsearchEnvironment.+Invoke-WithScopedApplicationEnvironment' `
    'Elasticsearch launch must scrub unrelated application secrets.'
Assert-Contains $common 'function\s+Invoke-WithBackendEnvironment' `
    'Backend launch must have an exact environment allowlist wrapper.'
Assert-Contains $common 'SPRING_\|SERVER_\|JAVA_TOOL_OPTIONS' `
    'Backend environment scoping must scrub Spring and JVM override channels.'

if ($common -match '(?i)\[int\]\$Pid\b') {
    throw 'PowerShell helpers must not shadow the read-only automatic $PID variable.'
}
Assert-Contains $common 'function\s+Assert-LocalDatabaseTarget' `
    'Common helpers must guard the exact local database target.'
Assert-Contains $common 'function\s+Assert-LocalElasticsearchTarget' `
    'Common helpers must guard the exact local Elasticsearch target and index.'
Assert-Contains $common 'function\s+Assert-LocalMutationTargets' `
    'Common helpers must compose all local mutation target guards.'


Assert-Contains $common 'function\s+Write-Utf8NoBomFile' `
    'The common script must provide a BOM-free UTF-8 writer.'

. (Join-Path $projectRoot 'scripts/local-stack-common.ps1')

$script:validatedHandleKilled = $false
$script:validatedIdentityDisposeCount = 0
$fakeValidatedProcess = [pscustomobject]@{ HasExited = $false }
$fakeValidatedProcess | Add-Member -MemberType ScriptMethod `
    -Name Refresh -Value { }
$fakeValidatedProcess | Add-Member -MemberType ScriptMethod `
    -Name Kill -Value {
        $script:validatedHandleKilled = $true
        $this.HasExited = $true
    }
$fakeValidatedProcess | Add-Member -MemberType ScriptMethod `
    -Name WaitForExit -Value { param([int]$TimeoutMilliseconds); return $true }
$fakeValidatedProcess | Add-Member -MemberType ScriptMethod `
    -Name Dispose -Value { $script:validatedIdentityDisposeCount++ }
$validatedHandleIdentity = [pscustomobject]@{
    Pid = 4242
    Process = $fakeValidatedProcess
    ProcessHandle = [pscustomobject]@{
        IsInvalid = $false
        IsClosed = $false
    }
}
$validatedHandleIdentity.ProcessHandle | Add-Member -MemberType ScriptMethod `
    -Name Dispose -Value {
        $script:validatedIdentityDisposeCount++
        $this.IsClosed = $true
    }
Stop-ValidatedProcessIdentity -Identity $validatedHandleIdentity `
    -Component 'contract fake process'
if (-not $script:validatedHandleKilled) {
    throw 'Validated process stop did not use the retained process handle.'
}
if (-not $fakeValidatedProcess.HasExited) {
    throw 'Validated process stop did not wait for the retained process handle.'
}
if ($script:validatedIdentityDisposeCount -ne 2) {
    throw 'Validated process stop did not dispose its retained process identity.'
}
& {
    $testRoot = Ensure-LocalDirectory((Join-Path $script:LocalRoot (
        "tests/start-tracked-$([Guid]::NewGuid().ToString('N'))")))
    try {
        $script:originalStartupProcessKilled = $false
        $script:reusedPidProcessKilled = $false
        $fakeHandle = [pscustomobject]@{
            IsInvalid = $false
            IsClosed = $false
        }
        $fakeHandle | Add-Member -MemberType ScriptMethod -Name Dispose -Value {
            $this.IsClosed = $true
        }
        $fakeStartupProcess = [pscustomobject]@{
            Id = 4242
            HasExited = $false
            SafeHandle = $fakeHandle
        }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Refresh -Value { }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Kill -Value {
            $script:originalStartupProcessKilled = $true
            $this.HasExited = $true
        }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod `
            -Name WaitForExit -Value { param([int]$TimeoutMilliseconds); return $true }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }

        function Start-Process { return $fakeStartupProcess }
        function Write-PidRecord { throw 'synthetic PID recording failure' }
        function Stop-Process {
            param([int]$Id, [object]$ErrorAction)
            $script:reusedPidProcessKilled = $true
        }

        Assert-ThrowsLike -Action {
            Start-TrackedProcess -Name 'synthetic' -FilePath 'synthetic.exe' `
                -ArgumentList @() -WorkingDirectory $testRoot `
                -StandardOutputPath (Join-Path $testRoot 'out.log') `
                -StandardErrorPath (Join-Path $testRoot 'err.log') | Out-Null
        } -ExpectedMessage 'synthetic PID recording failure' `
            -FailureMessage 'Tracked startup swallowed the PID recording failure.'
        if (-not $script:originalStartupProcessKilled) {
            throw 'Tracked startup did not kill the retained original process.'
        }
        if ($script:reusedPidProcessKilled) {
            throw 'Tracked startup cleanup targeted a reused numeric PID.'
        }
    } finally {
        $resolvedTestRoot = Assert-UnderLocalRoot $testRoot
        if ([IO.Directory]::Exists($resolvedTestRoot)) {
            [IO.Directory]::Delete($resolvedTestRoot, $true)
        }
    }
}

& {
    $testRoot = Ensure-LocalDirectory((Join-Path $script:LocalRoot (
        "tests/start-cleanup-error-$([Guid]::NewGuid().ToString('N'))")))
    try {
        $fakeHandle = [pscustomobject]@{
            IsInvalid = $false
            IsClosed = $false
        }
        $fakeHandle | Add-Member -MemberType ScriptMethod -Name Dispose -Value {
            $this.IsClosed = $true
        }
        $fakeStartupProcess = [pscustomobject]@{
            Id = 4343
            HasExited = $false
            SafeHandle = $fakeHandle
        }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Refresh -Value { }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Kill -Value {
            throw 'synthetic retained cleanup failure'
        }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod `
            -Name WaitForExit -Value { param([int]$TimeoutMilliseconds); return $true }
        $fakeStartupProcess | Add-Member -MemberType ScriptMethod -Name Dispose -Value { }

        function Start-Process { return $fakeStartupProcess }
        function Write-PidRecord { throw 'synthetic PID recording failure' }

        Assert-ThrowsLike -Action {
            Start-TrackedProcess -Name 'synthetic' -FilePath 'synthetic.exe' `
                -ArgumentList @() -WorkingDirectory $testRoot `
                -StandardOutputPath (Join-Path $testRoot 'out.log') `
                -StandardErrorPath (Join-Path $testRoot 'err.log') | Out-Null
        } -ExpectedMessage (
            '*synthetic PID recording failure*Cleanup failure(s):*' +
            'synthetic retained cleanup failure*') `
            -FailureMessage 'Tracked startup did not surface both recording and cleanup errors.'
    } finally {
        $resolvedTestRoot = Assert-UnderLocalRoot $testRoot
        if ([IO.Directory]::Exists($resolvedTestRoot)) {
            [IO.Directory]::Delete($resolvedTestRoot, $true)
        }
    }
}


Normalize-ProcessPathEnvironment
$normalizedPathKeys = @(
    [Environment]::GetEnvironmentVariables('Process').Keys |
        Where-Object { [string]$_ -ieq 'path' }
)
if ($normalizedPathKeys.Count -ne 1) {
    throw 'Path/PATH normalization did not produce exactly one process key.'
}
$nonAsciiDirectory = Ensure-LocalDirectory(
    (Join-Path $script:LocalRoot 'tests/非ASCII路径'))
$nonAsciiOptionPath = Join-Path $nonAsciiDirectory 'my.ini'
try {
    Write-Utf8NoBomFile -Path $nonAsciiOptionPath `
        -Content "[mysqld]`ndatadir=C:/测试数据"
    $writtenBytes = [IO.File]::ReadAllBytes($nonAsciiOptionPath)
    if ($writtenBytes.Length -ge 3 -and
        $writtenBytes[0] -eq 0xEF -and $writtenBytes[1] -eq 0xBB -and
        $writtenBytes[2] -eq 0xBF) {
        throw 'BOM-free UTF-8 writer emitted a BOM.'
    }
    if ([IO.File]::ReadAllText($nonAsciiOptionPath) -notmatch '测试数据') {
        throw 'BOM-free UTF-8 writer corrupted non-ASCII content.'
    }
} finally {
    if (Test-Path -LiteralPath $nonAsciiOptionPath) {
        Remove-Item -LiteralPath $nonAsciiOptionPath -Force
    }
    if (Test-Path -LiteralPath $nonAsciiDirectory) {
        Remove-Item -LiteralPath $nonAsciiDirectory -Force
    }
}

$zhipuEnvironmentNames = @(
    'ZAI_API_KEY',
    'RAG_AI_EMBEDDING_BASE_URL',
    'RAG_AI_EMBEDDING_API_KEY',
    'RAG_AI_EMBEDDING_MODEL',
    'RAG_AI_EMBEDDING_DIMENSION',
    'RAG_AI_CHAT_BASE_URL',
    'RAG_AI_CHAT_API_KEY',
    'RAG_AI_CHAT_MODEL',
    'RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE'
)
$originalZhipuEnvironment = @{}
foreach ($name in $zhipuEnvironmentNames) {
    $originalZhipuEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
    [Environment]::SetEnvironmentVariable(
        'ZAI_API_KEY', 'configured-zhipu-key', 'Process')
    foreach ($name in @(
        'RAG_AI_EMBEDDING_BASE_URL',
        'RAG_AI_CHAT_BASE_URL'
    )) {
        [Environment]::SetEnvironmentVariable(
            $name, 'https://open.bigmodel.cn/api/paas/v4', 'Process')
    }
    foreach ($name in @(
        'RAG_AI_EMBEDDING_API_KEY',
        'RAG_AI_CHAT_API_KEY'
    )) {
        [Environment]::SetEnvironmentVariable(
            $name, 'configured-zhipu-key', 'Process')
    }
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_EMBEDDING_MODEL', 'embedding-3', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_EMBEDDING_DIMENSION', '2048', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_CHAT_MODEL', 'glm-4.7', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE', 'JSON_OBJECT', 'Process')

    Assert-ZhipuLocalContract
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_CHAT_MODEL', 'unexpected-model', 'Process')
    Assert-ThrowsLike -Action {
        Assert-ZhipuLocalContract
    } -ExpectedMessage 'Local Zhipu contract mismatch: RAG_AI_CHAT_MODEL' `
        -FailureMessage 'Local stack accepted the wrong Zhipu chat model.'
} finally {
    foreach ($name in $zhipuEnvironmentNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalZhipuEnvironment[$name], 'Process')
    }
}

if (-not (Test-HttpStatusAccepted -ActualStatusCode 200 -ExpectedStatusCode 200)) {
    throw 'HTTP 200 was rejected by exact frontend readiness policy.'
}

$localTargetEnvironmentNames = @(
    'DB_URL',
    'RAG_AI_ELASTICSEARCH_URL',
    'RAG_AI_KNOWLEDGE_INDEX'
)
$originalLocalTargetEnvironment = @{}
foreach ($name in $localTargetEnvironmentNames) {
    $originalLocalTargetEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
    [Environment]::SetEnvironmentVariable(
        'DB_URL',
        'jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useSSL=false',
        'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_ELASTICSEARCH_URL', 'http://127.0.0.1:9200', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_KNOWLEDGE_INDEX', 'legal_knowledge_index_v1', 'Process')
    Assert-LocalMutationTargets

    foreach ($unsafeDatabaseUrl in @(
        'jdbc:mysql://localhost:3306/legal_contract_assistant',
        'jdbc:mysql://127.0.0.1:3307/legal_contract_assistant',
        'jdbc:mysql://127.0.0.1:3306/other_database'
    )) {
        [Environment]::SetEnvironmentVariable(
            'DB_URL', $unsafeDatabaseUrl, 'Process')
        Assert-ThrowsLike -Action {
            Assert-LocalDatabaseTarget
        } -ExpectedMessage 'DB_URL must target 127.0.0.1:3306/legal_contract_assistant.' `
            -FailureMessage "Accepted unsafe local DB_URL: $unsafeDatabaseUrl"
    }
    [Environment]::SetEnvironmentVariable(
        'DB_URL',
        'jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useSSL=false',
        'Process')

    foreach ($unsafeElasticsearchUrl in @(
        'http://localhost:9200',
        'http://127.0.0.1:9201',
        'http://127.0.0.1:9200/proxy'
    )) {
        [Environment]::SetEnvironmentVariable(
            'RAG_AI_ELASTICSEARCH_URL', $unsafeElasticsearchUrl, 'Process')
        Assert-ThrowsLike -Action {
            Assert-LocalElasticsearchTarget
        } -ExpectedMessage 'RAG_AI_ELASTICSEARCH_URL must be http://127.0.0.1:9200.' `
            -FailureMessage "Accepted unsafe local Elasticsearch URL: $unsafeElasticsearchUrl"
    }
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_ELASTICSEARCH_URL', 'http://127.0.0.1:9200', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_KNOWLEDGE_INDEX', 'legal_knowledge_index_v2', 'Process')
    Assert-LocalElasticsearchTarget
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_KNOWLEDGE_INDEX', 'other_index', 'Process')
    Assert-ThrowsLike -Action {
        Assert-LocalElasticsearchTarget
    } -ExpectedMessage 'RAG_AI_KNOWLEDGE_INDEX must be legal_knowledge_index_v1 or legal_knowledge_index_v2.' `
        -FailureMessage 'Accepted an unsafe local knowledge index.'
} finally {
    foreach ($name in $localTargetEnvironmentNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalLocalTargetEnvironment[$name], 'Process')
    }
}

if (Test-HttpStatusAccepted -ActualStatusCode 204 -ExpectedStatusCode 200) {
    throw 'HTTP 204 was accepted by exact frontend readiness policy.'
}
$backendEnvironmentNames = @(
    'DB_URL',
    'DB_USERNAME',
    'RAG_AI_ELASTICSEARCH_URL',
    'RAG_AI_CHAT_MODEL',
    'SPRING_DATASOURCE_URL',
    'SPRING_FLYWAY_URL',
    'SPRING_APPLICATION_JSON',
    'SERVER_ADDRESS',
    'JAVA_TOOL_OPTIONS',
    '_JAVA_OPTIONS',
    'JDK_JAVA_OPTIONS',
    'SPRING_CREATED_DURING_TEST',
    'LOCAL_STACK_CONTRACT_UNRELATED'
)
$originalBackendEnvironment = @{}
foreach ($name in $backendEnvironmentNames) {
    $originalBackendEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
    [Environment]::SetEnvironmentVariable(
        'DB_URL',
        'jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useSSL=false',
        'Process')
    [Environment]::SetEnvironmentVariable(
        'DB_USERNAME', 'laborlaw_app', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_ELASTICSEARCH_URL', 'http://127.0.0.1:9200', 'Process')
    [Environment]::SetEnvironmentVariable(
        'RAG_AI_CHAT_MODEL', 'glm-4.7', 'Process')
    foreach ($name in @(
        'SPRING_DATASOURCE_URL',
        'SPRING_FLYWAY_URL',
        'SPRING_APPLICATION_JSON',
        'SERVER_ADDRESS',
        'JAVA_TOOL_OPTIONS',
        '_JAVA_OPTIONS',
        'JDK_JAVA_OPTIONS'
    )) {
        [Environment]::SetEnvironmentVariable(
            $name, 'unsafe-inherited-override', 'Process')
    }
    [Environment]::SetEnvironmentVariable(
        'SPRING_CREATED_DURING_TEST', $null, 'Process')
    [Environment]::SetEnvironmentVariable(
        'LOCAL_STACK_CONTRACT_UNRELATED', 'unrelated-value', 'Process')

    $script:backendObservedEnvironment = @{}
    Invoke-WithBackendEnvironment -Action {
        foreach ($name in $backendEnvironmentNames) {
            $script:backendObservedEnvironment[$name] =
                [Environment]::GetEnvironmentVariable($name, 'Process')
        }
        [Environment]::SetEnvironmentVariable(
            'SPRING_CREATED_DURING_TEST', 'created-during-action', 'Process')
    }

    foreach ($name in @(
        'SPRING_DATASOURCE_URL',
        'SPRING_FLYWAY_URL',
        'SPRING_APPLICATION_JSON',
        'SERVER_ADDRESS',
        'JAVA_TOOL_OPTIONS',
        '_JAVA_OPTIONS',
        'JDK_JAVA_OPTIONS'
    )) {
        if ($null -ne $script:backendObservedEnvironment[$name]) {
            throw "Backend inherited a high-precedence override channel: $name"
        }
        if ([Environment]::GetEnvironmentVariable($name, 'Process') -ne
            'unsafe-inherited-override') {
            throw "Backend environment was not restored exactly: $name"
        }
    }
    foreach ($expected in @{
        DB_URL = 'jdbc:mysql://127.0.0.1:3306/legal_contract_assistant?useSSL=false'
        DB_USERNAME = 'laborlaw_app'
        RAG_AI_ELASTICSEARCH_URL = 'http://127.0.0.1:9200'
        RAG_AI_CHAT_MODEL = 'glm-4.7'
    }.GetEnumerator()) {
        if ($script:backendObservedEnvironment[$expected.Key] -cne
            $expected.Value) {
            throw "Backend lost allowlisted environment value: $($expected.Key)"
        }
    }
    if ($script:backendObservedEnvironment.LOCAL_STACK_CONTRACT_UNRELATED -ne
        'unrelated-value') {
        throw 'Backend scrubbed an unrelated environment value.'
    }
    if ($null -ne [Environment]::GetEnvironmentVariable(
            'SPRING_CREATED_DURING_TEST', 'Process')) {
        throw 'Backend environment did not remove a newly created Spring override.'
    }
} finally {
    foreach ($name in $backendEnvironmentNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalBackendEnvironment[$name], 'Process')
    }
}
if (-not (Test-HttpStatusAccepted -ActualStatusCode 204)) {
    throw 'Default dependency readiness stopped accepting successful 2xx responses.'
}
$expectedEsHome = Join-Path $projectRoot '.local/elasticsearch/elasticsearch-8.19.0'
$expectedEsJava = Join-Path $expectedEsHome 'jdk/bin/java.exe'
$expectedEsConfig = Join-Path $projectRoot '.local/elasticsearch-config'
$expectedEsTokens = @(
    "-Des.path.home=$expectedEsHome",
    "-Des.path.conf=$expectedEsConfig",
    'org.elasticsearch.launcher.CliToolLauncher'
)
$validEsIdentity = [pscustomobject]@{
    ExecutablePath = $expectedEsJava
    CommandLine = ('"{0}" "{1}" "{2}" "{3}"' -f
        $expectedEsJava, $expectedEsTokens[0],
        $expectedEsTokens[1], $expectedEsTokens[2])
}
Assert-ComponentProcessIdentity -Identity $validEsIdentity `
    -ExpectedExecutable $expectedEsJava `
    -RequiredCommandLineTokens $expectedEsTokens `
    -Component 'Elasticsearch' | Out-Null

$genericEsPoison = [pscustomobject]@{
    ExecutablePath = 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe'
    CommandLine = $validEsIdentity.CommandLine
}
Assert-ThrowsLike -Action {
    Assert-ComponentProcessIdentity -Identity $genericEsPoison `
        -ExpectedExecutable $expectedEsJava `
        -RequiredCommandLineTokens $expectedEsTokens -Component 'Elasticsearch'
} -ExpectedMessage 'Elasticsearch process executable mismatch:*' `
    -FailureMessage 'A generic poisoned Elasticsearch PID was accepted.'

$staleEsIdentity = [pscustomobject]@{
    ExecutablePath = Join-Path $projectRoot `
        '.local/elasticsearch/elasticsearch-8.18.0/jdk/bin/java.exe'
    CommandLine = $validEsIdentity.CommandLine
}
Assert-ThrowsLike -Action {
    Assert-ComponentProcessIdentity -Identity $staleEsIdentity `
        -ExpectedExecutable $expectedEsJava `
        -RequiredCommandLineTokens $expectedEsTokens -Component 'Elasticsearch'
} -ExpectedMessage 'Elasticsearch process executable mismatch:*' `
    -FailureMessage 'A stale Elasticsearch installation PID was accepted.'

$tokenPoisonIdentity = [pscustomobject]@{
    ExecutablePath = $expectedEsJava
    CommandLine = ('"{0}" "{1}-poison" "{2}" "{3}"' -f
        $expectedEsJava, $expectedEsTokens[0],
        $expectedEsTokens[1], $expectedEsTokens[2])
}
Assert-ThrowsLike -Action {
    Assert-ComponentProcessIdentity -Identity $tokenPoisonIdentity `
        -ExpectedExecutable $expectedEsJava `
        -RequiredCommandLineTokens $expectedEsTokens -Component 'Elasticsearch'
} -ExpectedMessage 'Elasticsearch process command line mismatch:*' `
    -FailureMessage 'A prefix-poisoned Elasticsearch path token was accepted.'

$missingSignatureIdentity = [pscustomobject]@{
    ExecutablePath = $expectedEsJava
    CommandLine = ('"{0}" "{1}" "{2}"' -f
        $expectedEsJava, $expectedEsTokens[0], $expectedEsTokens[1])
}
Assert-ThrowsLike -Action {
    Assert-ComponentProcessIdentity -Identity $missingSignatureIdentity `
        -ExpectedExecutable $expectedEsJava `
        -RequiredCommandLineTokens $expectedEsTokens -Component 'Elasticsearch'
} -ExpectedMessage 'Elasticsearch process command line mismatch:*' `
    -FailureMessage 'Elasticsearch identity without its bootstrap signature was accepted.'

$esEnvironmentNames = @(
    'ES_JAVA_HOME', 'ES_PATH_CONF', 'ES_JAVA_OPTS',
    'DB_PASSWORD', 'ADMIN_API_TOKEN', 'ZAI_API_KEY',
    'RAG_AI_CHAT_API_KEY'
)
$originalEsEnvironment = @{}
foreach ($name in $esEnvironmentNames) {
    $originalEsEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
$managedEsJavaHome = Join-Path $expectedEsHome 'jdk'
$childPowerShell = Join-Path $env:SystemRoot `
    'System32/WindowsPowerShell/v1.0/powershell.exe'
$childEnvironmentCommand = '[Console]::Write(("{0}|{1}|{2}|{3}|{4}|{5}|{6}" -f $env:ES_JAVA_HOME, $env:ES_PATH_CONF, [Environment]::GetEnvironmentVariable("ES_JAVA_OPTS", "Process"), [string]::IsNullOrEmpty($env:DB_PASSWORD), [string]::IsNullOrEmpty($env:ADMIN_API_TOKEN), [string]::IsNullOrEmpty($env:ZAI_API_KEY), [string]::IsNullOrEmpty($env:RAG_AI_CHAT_API_KEY)))'
$childEnvironmentEncoded = [Convert]::ToBase64String(
    [Text.Encoding]::Unicode.GetBytes($childEnvironmentCommand))
try {
    [Environment]::SetEnvironmentVariable(
        'ES_JAVA_HOME', 'prior-java-home', 'Process')
    [Environment]::SetEnvironmentVariable(
        'ES_PATH_CONF', 'prior-config-path', 'Process')
    [Environment]::SetEnvironmentVariable(
        'ES_JAVA_OPTS', '-Xms9g -Xmx9g', 'Process')
    foreach ($name in @('DB_PASSWORD', 'ADMIN_API_TOKEN', 'ZAI_API_KEY',
            'RAG_AI_CHAT_API_KEY')) {
        [Environment]::SetEnvironmentVariable($name, 'prior-sensitive', 'Process')
    }

    $childEnvironment = Invoke-WithElasticsearchEnvironment `
        -JavaHome $managedEsJavaHome `
        -ConfigPath $expectedEsConfig `
        -Action {
            $result = & $childPowerShell -NoProfile -EncodedCommand $childEnvironmentEncoded
            if ($LASTEXITCODE -ne 0) {
                throw 'Child PowerShell failed to inspect Elasticsearch environment.'
            }
            [Environment]::SetEnvironmentVariable(
                'ES_JAVA_HOME', 'mutated-java-home', 'Process')
            [Environment]::SetEnvironmentVariable(
                'ES_PATH_CONF', 'mutated-config-path', 'Process')
            [Environment]::SetEnvironmentVariable(
                'ES_JAVA_OPTS', '-Xms7g', 'Process')
            foreach ($name in @('DB_PASSWORD', 'ADMIN_API_TOKEN', 'ZAI_API_KEY',
                    'RAG_AI_CHAT_API_KEY')) {
                [Environment]::SetEnvironmentVariable($name, 'mutated-sensitive', 'Process')
            }
            return $result
        }
    $expectedChildEnvironment = "$managedEsJavaHome|$expectedEsConfig||True|True|True|True"
    if (($childEnvironment -join '') -ne $expectedChildEnvironment) {
        throw "Managed Elasticsearch child environment mismatch: $childEnvironment"
    }
    $expectedPriorEsEnvironment = @{
        ES_JAVA_HOME = 'prior-java-home'
        ES_PATH_CONF = 'prior-config-path'
        ES_JAVA_OPTS = '-Xms9g -Xmx9g'
        DB_PASSWORD = 'prior-sensitive'
        ADMIN_API_TOKEN = 'prior-sensitive'
        ZAI_API_KEY = 'prior-sensitive'
        RAG_AI_CHAT_API_KEY = 'prior-sensitive'
    }
    foreach ($expected in $expectedPriorEsEnvironment.GetEnumerator()) {
        $actual = [Environment]::GetEnvironmentVariable(
            $expected.Key, 'Process')
        if ($actual -cne $expected.Value) {
            throw "Elasticsearch environment was not restored: $($expected.Key)"
        }
    }

    foreach ($name in $esEnvironmentNames) {
        [Environment]::SetEnvironmentVariable($name, $null, 'Process')
    }
    Assert-ThrowsLike -Action {
        Invoke-WithElasticsearchEnvironment `
            -JavaHome $managedEsJavaHome `
            -ConfigPath $expectedEsConfig `
            -Action {
                [Environment]::SetEnvironmentVariable(
                    'ES_JAVA_HOME', 'throwing-java-home', 'Process')
                [Environment]::SetEnvironmentVariable(
                    'ES_PATH_CONF', 'throwing-config-path', 'Process')
                [Environment]::SetEnvironmentVariable(
                    'ES_JAVA_OPTS', '-Xms5g', 'Process')
                throw 'managed Elasticsearch launch failed'
            }
    } -ExpectedMessage 'managed Elasticsearch launch failed' `
        -FailureMessage 'Elasticsearch environment wrapper swallowed launch failure.'
    foreach ($name in $esEnvironmentNames) {
        if ($null -ne [Environment]::GetEnvironmentVariable($name, 'Process')) {
            throw "Originally absent Elasticsearch environment leaked: $name"
        }
    }
} finally {
    foreach ($name in $esEnvironmentNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalEsEnvironment[$name], 'Process')
    }
}


$mysqlScopedNames = @(
    'MYSQL_PWD', 'DB_PASSWORD', 'ADMIN_API_TOKEN',
    'ZAI_API_KEY', 'RAG_AI_CHAT_API_KEY'
)
$originalMySqlScopedEnvironment = @{}
foreach ($name in $mysqlScopedNames) {
    $originalMySqlScopedEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
$mysqlChildCommand = '[Console]::Write(("{0}|{1}|{2}|{3}|{4}" -f [string]::IsNullOrEmpty($env:MYSQL_PWD), [string]::IsNullOrEmpty($env:DB_PASSWORD), [string]::IsNullOrEmpty($env:ADMIN_API_TOKEN), [string]::IsNullOrEmpty($env:ZAI_API_KEY), [string]::IsNullOrEmpty($env:RAG_AI_CHAT_API_KEY)))'
$mysqlChildEncoded = [Convert]::ToBase64String(
    [Text.Encoding]::Unicode.GetBytes($mysqlChildCommand))
try {
    foreach ($name in $mysqlScopedNames) {
        [Environment]::SetEnvironmentVariable($name, 'mysql-prior', 'Process')
    }
    $mysqlServerChild = Invoke-WithMySqlServerEnvironment -Action {
        $result = & $childPowerShell -NoProfile -EncodedCommand $mysqlChildEncoded
        if ($LASTEXITCODE -ne 0) {
            throw 'Child PowerShell failed to inspect MySQL server environment.'
        }
        foreach ($name in $mysqlScopedNames) {
            [Environment]::SetEnvironmentVariable($name, 'mutated', 'Process')
        }
        return $result
    }
    if (($mysqlServerChild -join '') -ne 'True|True|True|True|True') {
        throw 'MySQL server child inherited an application secret.'
    }
    $mysqlClientChild = Invoke-WithMySqlClientEnvironment `
        -Password 'contract-password' `
        -Action {
            $result = & $childPowerShell -NoProfile -EncodedCommand $mysqlChildEncoded
            if ($LASTEXITCODE -ne 0) {
                throw 'Child PowerShell failed to inspect MySQL client environment.'
            }
            return $result
        }
    if (($mysqlClientChild -join '') -ne 'False|True|True|True|True') {
        throw 'MySQL client child environment exceeded its exact allowlist.'
    }
    foreach ($name in $mysqlScopedNames) {
        $actual = [Environment]::GetEnvironmentVariable($name, 'Process')
        if ($actual -cne 'mysql-prior') {
            throw "MySQL scoped environment was not restored: $name"
        }
    }
} finally {
    foreach ($name in $mysqlScopedNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalMySqlScopedEnvironment[$name], 'Process')
    }
}
$esEnvironmentParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-elasticsearch.ps1' `
    -CommandName 'Invoke-WithElasticsearchEnvironment'
foreach ($parameter in @('JavaHome', 'ConfigPath', 'Action')) {
    if ($esEnvironmentParameters -notcontains $parameter) {
        throw "Elasticsearch environment wrapper call is missing -$parameter."
    }
}
$esConfigTestRoot = Join-Path ([IO.Path]::GetTempPath()) (
    'laborlaw-es-config-contract-' + [Guid]::NewGuid().ToString('N'))
$esDistributionConfig = Join-Path $esConfigTestRoot 'distribution'
$esRuntimeConfig = Join-Path $esConfigTestRoot 'runtime'
$esFreshRuntimeConfig = Join-Path $esConfigTestRoot 'fresh-runtime'
[IO.Directory]::CreateDirectory($esDistributionConfig) | Out-Null
[IO.Directory]::CreateDirectory($esRuntimeConfig) | Out-Null
[IO.Directory]::CreateDirectory($esFreshRuntimeConfig) | Out-Null
$distributionJvmOptions = Join-Path $esDistributionConfig 'jvm.options'
$distributionLogConfig = Join-Path $esDistributionConfig 'log4j2.properties'
$runtimeJvmOptions = Join-Path $esRuntimeConfig 'jvm.options'
$runtimeLogConfig = Join-Path $esRuntimeConfig 'log4j2.properties'
try {
    [IO.File]::WriteAllText($distributionJvmOptions, 'distribution-jvm-options')
    [IO.File]::WriteAllText($distributionLogConfig, 'distribution-log-config')
    [IO.File]::WriteAllText($runtimeJvmOptions, 'custom-runtime-jvm-options')

    Ensure-ElasticsearchConfigFiles `
        -DistributionConfigDirectory $esDistributionConfig `
        -RuntimeConfigDirectory $esRuntimeConfig

    if ([IO.File]::ReadAllText($runtimeJvmOptions) -ne 'custom-runtime-jvm-options') {
        throw 'Elasticsearch config completion overwrote a user-local jvm.options.'
    }
    if ([IO.File]::ReadAllText($runtimeLogConfig) -ne 'distribution-log-config') {
        throw 'Elasticsearch config completion did not copy missing log4j2.properties.'
    }
    Ensure-ElasticsearchConfigFiles `
        -DistributionConfigDirectory $esDistributionConfig `
        -RuntimeConfigDirectory $esFreshRuntimeConfig
    foreach ($expectedConfigFile in @{
        'jvm.options' = 'distribution-jvm-options'
        'log4j2.properties' = 'distribution-log-config'
    }.GetEnumerator()) {
        $freshConfigPath = Join-Path $esFreshRuntimeConfig $expectedConfigFile.Key
        if ([IO.File]::ReadAllText($freshConfigPath) -ne $expectedConfigFile.Value) {
            throw "Elasticsearch config completion did not copy $($expectedConfigFile.Key)."
        }
    }

    [IO.File]::Delete($distributionLogConfig)
    [IO.File]::Delete($runtimeLogConfig)
    Assert-ThrowsLike -Action {
        Ensure-ElasticsearchConfigFiles `
            -DistributionConfigDirectory $esDistributionConfig `
            -RuntimeConfigDirectory $esRuntimeConfig
    } -ExpectedMessage 'Required Elasticsearch distribution config file not found:*' `
        -FailureMessage 'Elasticsearch launch accepted an incomplete distribution config.'

    [IO.File]::WriteAllText($distributionLogConfig, 'distribution-log-config')
    [IO.Directory]::CreateDirectory($runtimeLogConfig) | Out-Null
    Assert-ThrowsLike -Action {
        Ensure-ElasticsearchConfigFiles `
            -DistributionConfigDirectory $esDistributionConfig `
            -RuntimeConfigDirectory $esRuntimeConfig
    } -ExpectedMessage 'Elasticsearch runtime config path is not a file:*' `
        -FailureMessage 'Elasticsearch launch accepted a non-file config collision.'
} finally {
    $resolvedEsConfigTestRoot = [IO.Path]::GetFullPath($esConfigTestRoot)
    $resolvedTempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
    if ($resolvedEsConfigTestRoot.StartsWith(
        $resolvedTempRoot, [StringComparison]::OrdinalIgnoreCase) -and
        [IO.Directory]::Exists($resolvedEsConfigTestRoot)) {
        [IO.Directory]::Delete($resolvedEsConfigTestRoot, $true)
    }
}

$esConfigCompletionOffsets = Get-CommandStartOffsets `
    -RelativePath 'scripts/start-local-elasticsearch.ps1' `
    -CommandName 'Ensure-ElasticsearchConfigFiles'
$esLaunchOffsets = Get-CommandStartOffsets `
    -RelativePath 'scripts/start-local-elasticsearch.ps1' `
    -CommandName 'Start-Process'
if ($esConfigCompletionOffsets.Count -ne 1 -or
    $esLaunchOffsets.Count -ne 1 -or
    $esConfigCompletionOffsets[0] -ge $esLaunchOffsets[0]) {
    throw 'Elasticsearch config completeness is not enforced before launch.'
}
$esPidParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-elasticsearch.ps1' `
    -CommandName 'Write-PidRecord'
foreach ($parameter in @('ExpectedExecutable', 'RequiredCommandLineTokens')) {
    if ($esPidParameters -notcontains $parameter) {
        throw "Elasticsearch PID recording is missing -$parameter."
    }
}
Assert-AsciiMySqlPassword -Password 'Local-pass_123!' | Out-Null
Assert-ThrowsLike -Action {
    Assert-AsciiMySqlPassword -Password '本地-password'
} -ExpectedMessage 'DB_PASSWORD must contain ASCII characters only*' `
    -FailureMessage 'A non-ASCII MySQL password was accepted.'

if ((Get-MySqlStartupMode -Tracked $true -Provisioned $true) -ne 'VerifyReady') {
    throw 'Tracked provisioned MySQL did not choose readiness verification.'
}
if ((Get-MySqlStartupMode -Tracked $true -Provisioned $false) -ne 'ResumeProvisioning') {
    throw 'Tracked unprovisioned MySQL did not choose resumable provisioning.'
}
if ((Get-MySqlStartupMode -Tracked $false -Provisioned $false) -ne 'StartAndProvision') {
    throw 'Stopped unprovisioned MySQL did not choose start and provisioning.'
}
if ((Get-MySqlStartupMode -Tracked $false -Provisioned $true) -ne 'StartAndVerify') {
    throw 'Stopped provisioned MySQL did not preserve readiness-only startup.'
}
if ((Get-MySqlStartupMode -Tracked $false -Provisioned $true `
    -NewDataDirectory $true) -ne 'StartAndProvision') {
    throw 'A stale marker made newly initialized stopped MySQL skip provisioning.'
}
if ((Get-MySqlStartupMode -Tracked $true -Provisioned $true `
    -NewDataDirectory $true) -ne 'ResumeProvisioning') {
    throw 'A stale marker made newly initialized tracked MySQL skip provisioning.'
}

$provisionEvents = New-Object Collections.Generic.List[string]
Complete-MySqlProvisioning `
    -Provision { $provisionEvents.Add('provision') | Out-Null } `
    -WaitUntilReady { $provisionEvents.Add('ready') | Out-Null } `
    -WriteMarker { $provisionEvents.Add('marker') | Out-Null }
if (($provisionEvents -join ',') -ne 'provision,ready,marker') {
    throw 'MySQL provisioning did not order provision, readiness, then marker.'
}

$failedProvisionEvents = New-Object Collections.Generic.List[string]
Assert-ThrowsLike -Action {
    Complete-MySqlProvisioning `
        -Provision { $failedProvisionEvents.Add('provision') | Out-Null } `
        -WaitUntilReady {
            $failedProvisionEvents.Add('ready') | Out-Null
            throw 'readiness failed'
        } `
        -WriteMarker { $failedProvisionEvents.Add('marker') | Out-Null }
} -ExpectedMessage 'readiness failed' `
    -FailureMessage 'MySQL readiness failure was swallowed.'
if (($failedProvisionEvents -join ',') -ne 'provision,ready') {
    throw 'MySQL provision marker was written before successful readiness.'
}

$mysqlProvisionParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-mysql.ps1' `
    -CommandName 'Complete-MySqlProvisioning'
foreach ($parameter in @('Provision', 'WaitUntilReady', 'WriteMarker')) {
    if ($mysqlProvisionParameters -notcontains $parameter) {
        throw "MySQL provisioning call is missing -$parameter."
    }
}
$mysqlStartupModeParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-mysql.ps1' `
    -CommandName 'Get-MySqlStartupMode'
foreach ($parameter in @('Tracked', 'Provisioned', 'NewDataDirectory')) {
    if ($mysqlStartupModeParameters -notcontains $parameter) {
        throw "MySQL startup mode call is missing -$parameter."
    }
}
$asciiPasswordOffsets = Get-CommandStartOffsets `
    -RelativePath 'scripts/start-local-mysql.ps1' `
    -CommandName 'Assert-AsciiMySqlPassword'
$mysqlLaunchOffsets = @(
    Get-CommandStartOffsets -RelativePath 'scripts/start-local-mysql.ps1' `
        -CommandName 'Start-Process'
    Get-CommandStartOffsets -RelativePath 'scripts/start-local-mysql.ps1' `
        -CommandName 'Start-TrackedProcess'
    Get-CommandStartOffsets -RelativePath 'scripts/start-local-mysql.ps1' `
        -CommandName 'Complete-MySqlProvisioning'
) | Sort-Object
if ($asciiPasswordOffsets.Count -ne 1 -or
    $mysqlLaunchOffsets.Count -lt 1 -or
    $asciiPasswordOffsets[0] -ge $mysqlLaunchOffsets[0]) {
    throw 'MySQL ASCII password contract is not enforced before launch/provisioning.'
}
$setup = Read-ProjectFile 'scripts/setup-local-deps.ps1'
foreach ($literal in @(
    "`$mysqlVersion = '8.4.10'",
    'https://cdn.mysql.com/Downloads/MySQL-8.4/',
    "`$esVersion = '8.19.0'",
    'https://artifacts.elastic.co/downloads/elasticsearch/',
    '$esChecksumUrl = "$esUrl.sha512"',
    'SHA256',
    'SHA512',
    '[IO.Compression.ZipFile]::OpenRead',
    '[IO.Compression.ZipFile]::ExtractToDirectory',
    'mysqld.exe',
    'elasticsearch.bat',
    'Assert-UnderLocalRoot'
)) {
    if ($setup.IndexOf($literal, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Dependency setup is missing safety contract: $literal"
    }
}
Assert-Contains $setup 'if\s*\(-not\s*\(Test-Path[^\r\n]+dev\.env\.ps1' `
    'Setup must never overwrite an existing .local/dev.env.ps1.'
Assert-Contains $setup 'upstream checksum is not published' `
    'MySQL checksum output must not claim vendor verification.'
Assert-Contains $setup '3b950db31c33fb59252568c012bd9ee5fac50811e778ca7c8f1a0dc91686cd6f' `
    'Dependency setup must pin the reviewed MySQL 8.4.10 archive digest.'
Assert-Contains $setup '\$mysqlSha256\s+-ne\s+\$expectedMysqlSha256' `
    'Dependency setup must reject a MySQL archive digest mismatch.'
Assert-Ordered $setup @(
    '$mysqlSha256 =',
    '$mysqlSha256 -ne $expectedMysqlSha256',
    'Install-VerifiedArchive -ArchivePath $mysqlDownload'
) 'MySQL digest verification must complete before archive installation.'
Assert-Contains $setup "Get-Command\s+'curl\.exe'" `
    'Dependency setup must require the resumable system curl downloader.'
foreach ($downloadFlag in @(
    '--continue-at',
    '--retry',
    '--retry-all-errors',
    '--output'
)) {
    Assert-Contains $setup ([regex]::Escape("'$downloadFlag'")) `
        "Dependency setup resumable download is missing $downloadFlag."
}
Assert-Contains $setup '\$safeDestination\.partial' `
    'Dependency setup must reuse one deterministic partial archive.'
Assert-Contains $setup '\$LASTEXITCODE\s+-ne\s+0' `
    'Dependency setup must reject an unsuccessful curl transfer.'
Assert-Ordered $setup @(
    '--continue-at',
    'Move-Item -LiteralPath $partial -Destination $safeDestination'
) 'Dependency setup must finish a resumable transfer before finalizing it.'
if ($setup -match 'Invoke-WebRequest') {
    throw 'Dependency setup must not use the non-resumable Invoke-WebRequest path.'
}
if ($setup -match '\.partial-\$\(\[Guid\]') {
    throw 'Dependency setup must not abandon interrupted downloads under random names.'
}

Assert-Contains $setup 'function\s+Remove-InvalidDownload' `
    'Dependency setup must remove invalid cached and partial downloads safely.'
Assert-Contains $setup 'function\s+Receive-VerifiedDownload' `
    'Dependency setup must validate cached downloads before reuse.'
Assert-Contains $setup '\[int\]\$MaxAttempts\s*=\s*2' `
    'Dependency setup must bound fresh verification attempts.'
Assert-Contains $setup '(?s)function\s+Receive-VerifiedDownload.+Test-Path.+&\s*\$Validate.+catch.+Remove-InvalidDownload.+for\s*\(.+\$MaxAttempts' `
    'Dependency setup must discard an invalid cache before bounded redownloads.'
if ($setup.IndexOf(
        'Receive-VerifiedDownload -Uri $mysqlUrl',
        [StringComparison]::Ordinal) -lt 0) {
    throw 'MySQL setup must use verification-aware recovery.'
}
Assert-Contains $setup 'function\s+Get-ElasticsearchChecksum' `
    'Elasticsearch checksum parsing must be centralized and filename-aware.'
Assert-Contains $setup 'function\s+Receive-VerifiedElasticsearchArchive' `
    'Elasticsearch archive and checksum recovery must be coordinated.'
Assert-Contains $setup '(?s)function\s+Receive-VerifiedElasticsearchArchive.+Remove-InvalidDownload\s+-Destination\s+\$ChecksumDestination.+Remove-InvalidDownload\s+-Destination\s+\$Destination' `
    'An Elasticsearch digest mismatch must invalidate both cached files.'
Assert-Contains $setup 'Receive-VerifiedElasticsearchArchive\s+-Uri\s+\$esUrl' `
    'Dependency setup must use coordinated Elasticsearch recovery.'
Assert-Contains $setup '(?s)function\s+Install-VerifiedArchive.+try\s*\{.+\}\s*finally\s*\{.+\[IO\.Directory\]::Delete\(\$safeStagingDirectory,\s*\$true\)' `
    'Archive staging cleanup must be recursive and guaranteed by finally.'
if ($setup -match '(?m)Remove-Item[^\r\n]*\$stagingDirectory') {
    throw 'Archive staging cleanup must use the contained .NET directory API.'
}
Assert-Ordered $setup @(
    'Receive-VerifiedDownload -Uri $mysqlUrl',
    'Install-VerifiedArchive -ArchivePath $mysqlDownload'
) 'The MySQL archive must be recovered and verified before installation.'

$mysql = Read-ProjectFile 'scripts/start-local-mysql.ps1'
Assert-Ordered $mysql @(
    'Import-LocalEnvironment',
    'Assert-LocalDatabaseTarget',
    'Start-Process'
) 'MySQL start must guard the exact database target before mutation.'
foreach ($literal in @(
    'bind-address=127.0.0.1',
    'port=3306',
    'character-set-server=utf8mb4',
    'collation-server=utf8mb4_unicode_ci',
    'CREATE DATABASE IF NOT EXISTS',
    "'laborlaw_app'@'localhost'",
    'legal_contract_assistant`.*',
    'Wait-MySqlReady',
    'WindowStyle Hidden'
)) {
    if ($mysql.IndexOf($literal, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "MySQL startup is missing required contract: $literal"
    }
}
Assert-Contains $mysql 'Assert-RequiredEnvironment[^\r\n]+DB_PASSWORD' `
    'MySQL startup must reject an empty project password.'
Assert-Contains $mysql 'Test-Path[^\r\n]+mysql["'']?\)' `
    'MySQL initialization must be gated by the system-table directory.'
Assert-Contains $mysql '(?s)configuredMarker\s*=\s*Assert-UnderLocalRoot\(\s*\(Join-Path\s+\$dataDirectory\s+[''"]\.project-account-configured[''"]\)\)' `
    'MySQL provisioning marker must live inside the MySQL data lifecycle.'

Assert-Contains $mysql 'Write-Utf8NoBomFile[^\r\n]+\$mysqlIni' `
    'MySQL my.ini must use the shared BOM-free UTF-8 writer.'

Assert-Contains $mysql 'function\s+Wait-MySqlServerPid' `
    'MySQL startup must wait for the server PID file.'
Assert-Contains $mysql '(?s)Write-PidRecord\s+-Name\s+[''"" ]*mysql[''"" ]*\s+-ProcessId\s+\$serverPid.+-ExpectedExecutable\s+\$mysqld.+-RequiredCommandLineTokens' `
    'MySQL tracking must record the verified server PID, executable, and command line.'
if ($mysql -match '(?s)Start-TrackedProcess\s+-Name\s+[''"" ]*mysql[''"" ]*') {
    throw 'MySQL startup must not record the transient launcher PID.'
}
Assert-Contains $mysql '(?s)Invoke-WithMySqlServerEnvironment.+Start-Process\s+-FilePath\s+\$mysqld' `
    'Every mysqld launch must use the server-specific scrubbed environment.'
Assert-Contains $mysql '(?s)Invoke-WithMySqlClientEnvironment.+&\s+\$ClientPath' `
    'Every mysql client launch must use its password-only environment.'
Assert-Contains $mysql 'cleanupErrors' `
    'MySQL failed-start cleanup must surface cleanup failures.'
Assert-Contains $mysql '(?s)MySQL startup cleanup.+Stop-ValidatedProcessIdentity' `
    'MySQL cleanup must stop through the retained validated process handle.'




$elasticsearch = Read-ProjectFile 'scripts/start-local-elasticsearch.ps1'
Assert-Ordered $elasticsearch @(
    'Import-LocalEnvironment',
    'Assert-LocalElasticsearchTarget',
    'Set-Content -LiteralPath $configurationPath'
) 'Elasticsearch start must guard its exact target before mutation.'
Assert-Contains $elasticsearch '\$elasticsearchJdk\s*=\s*Join-Path\s+\$elasticsearchHome\s+[''"]jdk[''"]' `
    'Elasticsearch bundled JDK path is not derived from the pinned install.'
Assert-Contains $elasticsearch '\$elasticsearchJava\s*=\s*Join-Path\s+\$elasticsearchJdk\s+[''"]bin/java\.exe[''"]' `
    'Elasticsearch PID executable is not derived from the bundled JDK.'
Assert-Contains $elasticsearch '(?s)Invoke-WithElasticsearchEnvironment.+-JavaHome\s+\$elasticsearchJdk' `
    'Elasticsearch launch does not pin ES_JAVA_HOME to the bundled JDK.'
Assert-Contains $elasticsearch '(?s)Write-PidRecord.+-ExpectedExecutable\s+\$elasticsearchJava' `
    'Elasticsearch PID identity is not aligned with the bundled JDK launch.'
Assert-Contains $elasticsearch '\$elasticsearchLib\s*=\s*Join-Path\s+\$elasticsearchHome\s+[''"" ]*lib' `
    'Elasticsearch server identity must derive its lib token from the pinned install.'
Assert-Contains $elasticsearch 'org\.elasticsearch\.server/org\.elasticsearch\.bootstrap\.Elasticsearch' `
    'Elasticsearch PID identity must target the server module rather than the launcher.'
if ($elasticsearch -match 'org\.elasticsearch\.launcher\.CliToolLauncher') {
    throw 'Elasticsearch PID identity must not require launcher-only tokens.'
}
Assert-Contains $elasticsearch '(?s)catch\s*\{.+\$serverPid.+Assert-ComponentProcessIdentity.+Stop-ValidatedProcessIdentity' `
    'Elasticsearch cleanup must stop through the retained validated server handle.'
Assert-Contains $elasticsearch '\$launcher\.Kill\(\)' `
    'Elasticsearch failed-start cleanup must use the captured launcher handle.'
Assert-Contains $elasticsearch 'cleanupErrors' `
    'Elasticsearch failed-start cleanup must surface cleanup failures.'
if ($elasticsearch -match 'Stop-Process\s+-Id\s+\$launcher\.Id') {
    throw 'Elasticsearch cleanup must not stop an unverified launcher PID.'
}

foreach ($line in @(
    'cluster.name: laborlaw-local',
    'node.name: laborlaw-local-1',
    'network.host: 127.0.0.1',
    'http.port: 9200',
    'discovery.type: single-node',
    'xpack.security.enabled: false',
    'cluster.routing.allocation.disk.watermark.low: 2gb',
    'cluster.routing.allocation.disk.watermark.high: 1gb',
    'cluster.routing.allocation.disk.watermark.flood_stage: 512mb',
    'path.data:',
    'path.logs:',
    '/_cluster/health?wait_for_status=yellow',
    'WindowStyle Hidden'
)) {
    if ($elasticsearch.IndexOf($line, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Elasticsearch startup is missing required contract: $line"
    }
}


$script:rollbackState = @{
    mysql = $true
    elasticsearch = $false
    backend = $false
    frontend = $false
}
$script:rollbackEvents = New-Object Collections.Generic.List[string]
$rollbackComponents = @(
    [pscustomobject]@{
        Name = 'mysql'
        IsRunning = { [bool]$script:rollbackState.mysql }
        Start = { $script:rollbackEvents.Add('start:mysql') | Out-Null }
        Stop = {
            $script:rollbackEvents.Add('stop:mysql') | Out-Null
            $script:rollbackState.mysql = $false
        }
    },
    [pscustomobject]@{
        Name = 'elasticsearch'
        IsRunning = { [bool]$script:rollbackState.elasticsearch }
        Start = {
            $script:rollbackEvents.Add('start:elasticsearch') | Out-Null
            $script:rollbackState.elasticsearch = $true
        }
        Stop = {
            $script:rollbackEvents.Add('stop:elasticsearch') | Out-Null
            $script:rollbackState.elasticsearch = $false
        }
    },
    [pscustomobject]@{
        Name = 'backend'
        IsRunning = { [bool]$script:rollbackState.backend }
        Start = {
            $script:rollbackEvents.Add('start:backend') | Out-Null
            $script:rollbackState.backend = $true
            throw 'backend readiness failed'
        }
        Stop = {
            $script:rollbackEvents.Add('stop:backend') | Out-Null
            $script:rollbackState.backend = $false
        }
    },
    [pscustomobject]@{
        Name = 'frontend'
        IsRunning = { [bool]$script:rollbackState.frontend }
        Start = {
            $script:rollbackEvents.Add('start:frontend') | Out-Null
            $script:rollbackState.frontend = $true
        }
        Stop = {
            $script:rollbackEvents.Add('stop:frontend') | Out-Null
            $script:rollbackState.frontend = $false
        }
    }
)
Assert-ThrowsLike -Action {
    Invoke-LocalStackStart -Components $rollbackComponents
} -ExpectedMessage 'backend readiness failed' `
    -FailureMessage 'Full-stack orchestration swallowed a startup failure.'
$expectedRollbackEvents = @(
    'start:mysql', 'start:elasticsearch', 'start:backend',
    'stop:backend', 'stop:elasticsearch'
) -join ','
if (($script:rollbackEvents -join ',') -ne $expectedRollbackEvents) {
    throw ("Rollback order/scope mismatch: " + ($script:rollbackEvents -join ','))
}
if (-not $script:rollbackState.mysql -or
    $script:rollbackState.elasticsearch -or
    $script:rollbackState.backend -or
    $script:rollbackState.frontend) {
    throw 'Rollback did not preserve only the pre-existing component.'
}

$orchestratorParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-stack.ps1' `
    -CommandName 'Invoke-LocalStackStart'
if ($orchestratorParameters -notcontains 'Components') {
    throw 'Full-stack startup does not invoke the rollback orchestrator.'
}
$verifiedStopOffsets = Get-CommandStartOffsets `
    -RelativePath 'scripts/start-local-stack.ps1' `
    -CommandName 'Stop-VerifiedProcess'
if ($verifiedStopOffsets.Count -ne 4) {
    throw 'Every runtime rollback callback must use Stop-VerifiedProcess.'
}
$startStack = Read-ProjectFile 'scripts/start-local-stack.ps1'
Assert-Ordered $startStack @(
    'Import-LocalEnvironment -RejectPlaceholders',
    'Assert-LocalMutationTargets',
    '$components = @('
) 'Full-stack start must guard all local mutation targets before launch.'
Assert-Contains $startStack 'Import-LocalEnvironment\s+-RejectPlaceholders' `
    'Full-stack start must reject placeholder environment values before launch.'
Assert-Contains $startStack 'Assert-ZhipuLocalContract' `
    'Full-stack start must enforce the exact local Zhipu contract before launch.'
Assert-Ordered $startStack @(
    'start-local-mysql.ps1',
    'start-local-elasticsearch.ps1',
    'Start-LocalBackend',
    'Start-LocalFrontend'
) 'Full-stack startup order is unsafe.'
foreach ($literal in @(
    'spring.flyway.enabled=true',
    '--server.address=127.0.0.1',
    '--server.port=8080',
    '--spring.datasource.url=$env:DB_URL',
    '--spring.flyway.url=$env:DB_URL',
    '--rag.ai.elasticsearch.url=$env:RAG_AI_ELASTICSEARCH_URL',
    '--rag.ai.elasticsearch.knowledge-index=$env:RAG_AI_KNOWLEDGE_INDEX',
    '--rag.ai.chat.model=glm-4.7',
    '--rag.ai.embedding.model=embedding-3',
    '--rag.ai.embedding.dimension=2048',
    'http://127.0.0.1:8080/api/health',
    'http://127.0.0.1:5173/'

)) {
    if ($startStack.IndexOf($literal, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Full-stack start is missing required contract: $literal"
    }
}
Assert-Contains $startStack '(?s)Invoke-WithBackendEnvironment\s+-Action\s*\{.+Start-TrackedProcess' `
    'Backend process launch must run inside its exact environment scope.'
if ($startStack -match '--spring\.(?:datasource|flyway)\.password') {
    throw 'Backend launch must not expose database passwords on the command line.'
}

$frontendEnvironmentNames = @(
    'DB_LOCAL_STACK_CONTRACT',
    'ZAI_LOCAL_STACK_CONTRACT',
    'OPENAI_API_KEY',
    'RAG_AI_ELASTICSEARCH_PASSWORD',
    'ADMIN_ACCOUNTS',
    'MYSQL_PWD',
    'VITE_LOCAL_STACK_SECRET',
    'VITE_API_BASE_URL',
    'VITE_ADMIN_API_TOKEN',
    'VITE_CONTRACT_REVIEW_ENABLED',
    'LOCAL_STACK_CONTRACT_UNRELATED',
    'DB_CREATED_DURING_TEST',
    'VITE_CREATED_DURING_TEST'
)
$originalFrontendEnvironment = @{}
foreach ($name in $frontendEnvironmentNames) {
    $originalFrontendEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
    foreach ($name in @(
        'DB_LOCAL_STACK_CONTRACT',
        'ZAI_LOCAL_STACK_CONTRACT',
        'OPENAI_API_KEY',
        'RAG_AI_ELASTICSEARCH_PASSWORD',
        'ADMIN_ACCOUNTS',
        'MYSQL_PWD',
        'VITE_LOCAL_STACK_SECRET'
    )) {
        [Environment]::SetEnvironmentVariable($name, 'before-value', 'Process')
    }
    [Environment]::SetEnvironmentVariable(
        'VITE_API_BASE_URL', 'http://allowed-api', 'Process')
    [Environment]::SetEnvironmentVariable(
        'VITE_ADMIN_API_TOKEN', 'allowed-vite-token', 'Process')
    [Environment]::SetEnvironmentVariable(
        'VITE_CONTRACT_REVIEW_ENABLED', 'true', 'Process')
    [Environment]::SetEnvironmentVariable(
        'LOCAL_STACK_CONTRACT_UNRELATED', 'unrelated-value', 'Process')
    [Environment]::SetEnvironmentVariable(
        'DB_CREATED_DURING_TEST', $null, 'Process')
    [Environment]::SetEnvironmentVariable(
        'VITE_CREATED_DURING_TEST', $null, 'Process')

    $script:frontendObservedEnvironment = @{}
    Invoke-WithFrontendEnvironment -Action {
        foreach ($name in $frontendEnvironmentNames) {
            $script:frontendObservedEnvironment[$name] =
                [Environment]::GetEnvironmentVariable($name, 'Process')
        }
        [Environment]::SetEnvironmentVariable(
            'DB_LOCAL_STACK_CONTRACT', 'mutated-during-action', 'Process')
        [Environment]::SetEnvironmentVariable(
            'DB_CREATED_DURING_TEST', 'created-during-action', 'Process')
        [Environment]::SetEnvironmentVariable(
            'VITE_CREATED_DURING_TEST', 'created-during-action', 'Process')
        [Environment]::SetEnvironmentVariable(
            'VITE_API_BASE_URL', 'mutated-allowed-value', 'Process')
        [Environment]::SetEnvironmentVariable(
            'VITE_ADMIN_API_TOKEN', 'mutated-allowed-token', 'Process')
        [Environment]::SetEnvironmentVariable(
            'VITE_CONTRACT_REVIEW_ENABLED', 'false', 'Process')
    }

    foreach ($name in @(
        'DB_LOCAL_STACK_CONTRACT',
        'ZAI_LOCAL_STACK_CONTRACT',
        'OPENAI_API_KEY',
        'RAG_AI_ELASTICSEARCH_PASSWORD',
        'ADMIN_ACCOUNTS',
        'MYSQL_PWD',
        'VITE_LOCAL_STACK_SECRET'
    )) {
        if ($null -ne $script:frontendObservedEnvironment[$name]) {
            throw "Frontend inherited scrubbed environment value: $name"
        }
        if ([Environment]::GetEnvironmentVariable($name, 'Process') -ne
            'before-value') {
            throw "Frontend environment was not restored exactly: $name"
        }
    }
    if ($script:frontendObservedEnvironment.VITE_API_BASE_URL -ne
        'http://allowed-api' -or
        $script:frontendObservedEnvironment.VITE_ADMIN_API_TOKEN -ne
        'allowed-vite-token' -or
        $script:frontendObservedEnvironment.VITE_CONTRACT_REVIEW_ENABLED -ne
        'true') {
        throw 'Frontend lost an explicitly allowlisted VITE value.'
    }
    if ($script:frontendObservedEnvironment.LOCAL_STACK_CONTRACT_UNRELATED -ne
        'unrelated-value') {
        throw 'Frontend scrubbed an unrelated environment value.'
    }
    if ([Environment]::GetEnvironmentVariable(
        'VITE_API_BASE_URL', 'Process') -ne 'http://allowed-api' -or
        [Environment]::GetEnvironmentVariable(
        'VITE_ADMIN_API_TOKEN', 'Process') -ne 'allowed-vite-token' -or
        [Environment]::GetEnvironmentVariable(
        'VITE_CONTRACT_REVIEW_ENABLED', 'Process') -ne 'true') {
        throw 'Frontend allowlisted environment values were not restored exactly.'
    }
    foreach ($name in @('DB_CREATED_DURING_TEST', 'VITE_CREATED_DURING_TEST')) {
        if ($null -ne [Environment]::GetEnvironmentVariable($name, 'Process')) {
            throw "Frontend environment did not remove newly created value: $name"
        }
    }
} finally {
    foreach ($name in $frontendEnvironmentNames) {
        [Environment]::SetEnvironmentVariable(
            $name, $originalFrontendEnvironment[$name], 'Process')
    }
}

$frontendWrapperParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-stack.ps1' `
    -CommandName 'Invoke-WithFrontendEnvironment'
if ($frontendWrapperParameters -notcontains 'Action') {
    throw 'Frontend launch does not use the environment allowlist wrapper.'
}
if ($startStack -match 'FLYWAY_ENABLED') {
    throw 'Backend start leaks redundant FLYWAY_ENABLED into the caller environment.'
}
$waitHttpParameters = Get-CommandParameterNames `
    -RelativePath 'scripts/start-local-stack.ps1' `
    -CommandName 'Wait-HttpEndpoint'
if ($waitHttpParameters -notcontains 'ExpectedStatusCode') {
    throw 'Frontend readiness does not require an explicit HTTP status.'
}
$import = Read-ProjectFile 'scripts/import-local-knowledge.ps1'
Assert-Ordered $import @(
    'Import-LocalEnvironment -RejectPlaceholders',
    'Assert-LocalMutationTargets',
    'Invoke-RestMethod'
) 'Local import must guard all mutable targets before its POST.'
Assert-Contains $import "Invoke-RestMethod\s+``?\s*\r?\n\s*-Method Post" `
    'Knowledge import must POST through Invoke-RestMethod.'
Assert-Contains $import 'http://127\.0\.0\.1:8080/api/admin/local/knowledge/import' `
    'Knowledge import must target the fixed local endpoint.'
Assert-Contains $import "'X-Admin-Token'\s*=\s*\`$env:ADMIN_API_TOKEN" `
    'Knowledge import must use the configured admin token header.'

$verify = Read-ProjectFile 'scripts/verify-local-stack.ps1'
Assert-Ordered $verify @(
    'Import-LocalEnvironment -RejectPlaceholders',
    'Assert-LocalMutationTargets',
    '$health ='
) 'Real verification must guard all mutable targets before checks or writes.'
Assert-Contains $verify 'Import-LocalEnvironment\s+-RejectPlaceholders' `
    'Real verification must reject placeholder environment values.'
Assert-Contains $verify 'Assert-ZhipuLocalContract' `
    'Real verification must enforce the exact local Zhipu contract.'
Assert-Contains $verify 'http://127\.0\.0\.1:8080/api/health' `
    'Real verification must check backend health.'
Assert-Contains $verify '(?s)function\s+Invoke-MySqlQuery.+Invoke-WithMySqlClientEnvironment' `
    'Real verification MySQL queries must scrub unrelated application secrets.'
Assert-Contains $verify 'http://127\.0\.0\.1:8080/api/ai/ping' `
    'Real verification must check the AI dependencies.'
foreach ($dependency in @('elasticsearch', 'embedding', 'chat')) {
    Assert-Contains $verify ([regex]::Escape("'$dependency'")) `
        "Real verification must check the $dependency dependency."
}
foreach ($version in 1..8) {
    Assert-Contains $verify ([regex]::Escape("'$version'")) `
        "Real verification must require successful Flyway V$version."
}
Assert-Contains $verify 'flyway_schema_history' `
    'Real verification must query Flyway history.'
Assert-Contains $verify 'content_vector' `
    'Real verification must inspect the formal vector mapping.'
Assert-Contains $verify '\.dims' `
    'Real verification must inspect the content_vector dimension.'
Assert-Contains $verify '\b2048\b' `
    'Real verification must enforce the 2048-dimension invariant.'
Assert-Contains $verify 'http://127\.0\.0\.1:8080/api/admin/local/knowledge/import' `
    'Real verification must rerun the local knowledge import.'
foreach ($marker in @(
    'function Get-LocalImportState',
    '$localImportStateBefore',
    '$firstReimport',
    '$localImportStateAfterFirst',
    '$secondReimport',
    '$localImportStateAfterSecond',
    '$firstImportSignature',
    '$secondImportSignature',
    'current_version_id',
    'chunks_indexed',
    "'ACTIVE'"
)) {
    if ($verify.IndexOf($marker, [StringComparison]::Ordinal) -lt 0) {
        throw "Real verification is missing idempotency evidence: $marker"
    }
}
Assert-Contains $verify 'local-json:' `
    'Real verification must query stable local-json source identities.'
foreach ($sqlAlias in @('job_version.id', 'chunk_version.id')) {
    if ($verify.IndexOf($sqlAlias, [StringComparison]::Ordinal) -lt 0) {
        throw "Real verification import-state SQL is missing alias: $sqlAlias"
    }
}
if ($verify -match '\b(?:job_v|chunk_v)\.') {
    throw 'Real verification import-state SQL contains an undefined alias.'
}
foreach ($sourceKey in @(
    'labor-contract-law',
    'labor-law',
    'labor-dispute-arbitration',
    'labor-contract-regulation',
    'work-injury-insurance',
    'social-insurance-law',
    'labor-dispute-interpretation-1',
    'labor-dispute-interpretation-2'
)) {
    Assert-Contains $verify ([regex]::Escape("'$sourceKey'")) `
        "Real verification must require local source: $sourceKey."
}
Assert-Contains $verify 'http://127\.0\.0\.1:8080/api/knowledge/documents' `
    'Real verification must require non-empty public knowledge.'
Assert-Contains $verify '\$question\s*=' `
    'Real verification must define the agreed real labor-law question.'
Assert-Contains $verify 'clientRequestId' `
    'Real verification must preserve one idempotency key.'
Assert-Contains $verify 'function\s+ConvertTo-Utf8JsonBody' `
    'Real verification must define an explicit UTF-8 JSON encoder.'
Assert-Contains $verify '\[Text\.Encoding\]::UTF8\.GetBytes' `
    'Real verification must send non-ASCII QA text as UTF-8 bytes.'
Assert-Contains $verify 'Body\s*=\s*ConvertTo-Utf8JsonBody\s+-Value\s+\$askPayload' `
    'QA ask and polling must use the explicit UTF-8 request body.'
$diagnose = Read-ProjectFile 'scripts/diagnose-local-retrieval.ps1'
Assert-Contains $diagnose 'function\s+ConvertTo-Utf8JsonBody' `
    'Retrieval diagnostics must define an explicit UTF-8 JSON encoder.'
Assert-Contains $diagnose '\[Text\.Encoding\]::UTF8\.GetBytes' `
    'Retrieval diagnostics must encode non-ASCII JSON as UTF-8 bytes.'
foreach ($payloadName in @('embeddingPayload', 'searchPayload')) {
    Assert-Contains $diagnose (
        'Body\s*=\s*ConvertTo-Utf8JsonBody\s+-Value\s+\$' + $payloadName) `
        "Retrieval diagnostics must send $payloadName as explicit UTF-8 bytes."
}
if ($diagnose -match 'Body\s*=\s*\$(?:embeddingPayload|searchPayload)\b') {
    throw 'Retrieval diagnostics still send a JSON string body.'
}
$diagnoseTokens = $null
$diagnoseErrors = $null
$diagnoseAst = [Management.Automation.Language.Parser]::ParseFile(
    (Join-Path $projectRoot 'scripts/diagnose-local-retrieval.ps1'),
    [ref]$diagnoseTokens,
    [ref]$diagnoseErrors)
if ($diagnoseErrors.Count -gt 0) {
    throw 'Cannot inspect invalid retrieval diagnostics PowerShell.'
}
$utf8Definitions = @($diagnoseAst.FindAll({
    param($node)
    $node -is [Management.Automation.Language.FunctionDefinitionAst] -and
        $node.Name -eq 'ConvertTo-Utf8JsonBody'
}, $true))
if ($utf8Definitions.Count -ne 1) {
    throw 'Retrieval diagnostics UTF-8 helper is not uniquely defined.'
}
Invoke-Expression $utf8Definitions[0].Extent.Text
$utf8Probe = ConvertTo-Utf8JsonBody -Value @{
    input = '中文劳动合同'
}
if ($utf8Probe -isnot [byte[]]) {
    throw 'Retrieval diagnostics UTF-8 helper did not return one byte array.'
}
$utf8ProbeJson = [Text.Encoding]::UTF8.GetString($utf8Probe) | ConvertFrom-Json
if ($utf8ProbeJson.input -cne '中文劳动合同') {
    throw 'Retrieval diagnostics UTF-8 helper corrupted non-ASCII JSON.'
}
Assert-Contains $verify '\.AddMinutes\(' `
    'QA polling must have a bounded deadline.'
Assert-Contains $verify "'GENERATING'" `
    'Real verification must poll a generating answer.'
foreach ($terminalStatus in @('COMPLETED', 'INSUFFICIENT')) {
    Assert-Contains $verify ([regex]::Escape("'$terminalStatus'")) `
        "Real verification must accept terminal status $terminalStatus."
}
Assert-Contains $verify '\.citations' `
    'A completed answer must be checked for citations.'
Assert-Contains $verify '/api/qa/sessions/' `
    'Real verification must query current-session history.'
Assert-Contains $verify "'X-QA-Session-Token'" `
    'Real verification must send the in-memory session token in a header.'
Assert-Contains $verify '\b403\b' `
    'Real verification must require 403 for a different session token.'
if ($verify -match '(?i)(Set-Content|Add-Content|Out-File|Export-Clixml)') {
    throw 'Real verification must not persist the issued QA session token.'
}
if ($verify -match '(?i)Write-(?:Output|Host)[^\r\n]*(?:sessionToken|session-token)') {
    throw 'Real verification must not output the issued QA session token.'
}
Assert-Contains $verify 'ai_generation_run' `
    'Real verification must inspect the persisted generation run.'
Assert-Contains $verify 'model_name' `
    'Real verification must read the actual persisted chat model.'
Assert-Contains $verify "-cne\s+'glm-4\.7'" `
    'Real verification must require the exact glm-4.7 chat model.'
Assert-Contains $verify 'QA chat model: glm-4\.7' `
    'Real verification must report the non-secret model evidence.'

$stop = Read-ProjectFile 'scripts/stop-local-stack.ps1'
Assert-Ordered $stop @(
    "'frontend'",
    "'backend'",
    "'elasticsearch'",
    "'mysql'"
) 'Full-stack shutdown order is unsafe.'
Assert-Contains $stop 'Stop-VerifiedProcess' `
    'Shutdown must route every component through PID identity verification.'

$scriptContents = foreach ($path in $required) {
    if ($path -like 'scripts/*') {
        Read-ProjectFile $path
    }
}
$allScripts = $scriptContents -join [Environment]::NewLine
if ($allScripts -match '(?i)Remove-Item[^\r\n]*(?:-Recurse|-r\b)') {
    throw 'Recursive Remove-Item is forbidden without a separately audited .local containment guard.'
}
if ($allScripts -match '(?i)[A-Z]:[\\/]+AI_project[\\/]') {
    throw 'Committed runtime scripts must derive checkout paths at runtime.'
}

$zaiAssignments = [regex]::Matches(
    ($environmentTemplate + [Environment]::NewLine + $allScripts),
    '(?im)^\s*\$env:ZAI_API_KEY\s*=\s*''([^'']*)'''
)
foreach ($assignment in $zaiAssignments) {
    if ($assignment.Groups[1].Value -ne $zaiPlaceholder) {
        throw 'A literal ZAI_API_KEY value was committed.'
    }
}
if ($allScripts -match '(?i)(gho_[A-Za-z0-9]+|sk-[A-Za-z0-9]{8,})') {
    throw 'A credential-like token was committed in a local-stack script.'
}

$readme = Read-ProjectFile 'README.md'
if ($readme -match '(?i)\b[A-Z]:\\LaborLawAI\b') {
    throw 'README commands must be repository-relative, not tied to one drive.'
}
Assert-Contains $readme 'mvn\s+-f\s+\.\\backend\\pom\.xml' `
    'README must anchor repository-relative commands at the clone root.'
Assert-Contains $readme 'Only the two exact origins above are accepted\.' `
    'README must describe the exact loopback-only CORS allowlist.'
Assert-Contains $readme 'Access-Control-Allow-Methods:\s*GET,POST,PUT,DELETE,PATCH,OPTIONS,HEAD' `
    'README CORS example must list the backend PATCH and HEAD methods.'

foreach ($command in @(
    'notepad .local/dev.env.ps1',
    '.\scripts\setup-local-deps.ps1',
    '.\scripts\start-local-stack.ps1',
    '.\scripts\import-local-knowledge.ps1',
    '.\scripts\verify-local-stack.ps1',
    '.\scripts\stop-local-stack.ps1'
)) {
    if ($readme.IndexOf($command, [StringComparison]::Ordinal) -lt 0) {
        throw "README is missing the local workflow command: $command"
    }
}
Assert-Ordered $readme @(
    '.\scripts\setup-local-deps.ps1',
    'notepad .local/dev.env.ps1',
    '.\scripts\start-local-stack.ps1',
    '.\scripts\import-local-knowledge.ps1',
    '.\scripts\verify-local-stack.ps1',
    '.\scripts\stop-local-stack.ps1'
) 'README local workflow commands must be executable in clean-clone order.'
foreach ($term in @(
    'glm-4.7',
    'embedding-3',
    'JSON_OBJECT',
    '2048',
    'local-only',
    'not production validation'
)) {
    if ($readme.IndexOf($term, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "README is missing required local-E2E documentation: $term"
    }
}
if ($readme -match 'V1.(?:V)?(?:3|6|7)') {
    throw 'README contains a stale Flyway V1-V3, V1-V6, or V1-V7 range.'
}
Assert-Contains $readme 'V1.(?:V)?8' `
    'README must describe the current V1-V8 migration range.'

Assert-Contains $readme '2gb.+1gb.+512mb' `
    'README must document the local Elasticsearch absolute disk watermarks.'

$mysqlSetup = Read-ProjectFile 'docs/mysql-setup.md'
Assert-Contains $mysqlSetup 'V1.(?:V)?8' `
    'MySQL setup must describe the current V1-V8 migration range.'
if ($mysqlSetup -match 'V1.(?:V)?(?:3|6|7)') {
    throw 'MySQL setup contains a stale Flyway V1-V3, V1-V6, or V1-V7 range.'
}
Assert-Contains $mysqlSetup 'MYSQL_PWD' `
    'MySQL verification docs must avoid placing the password on the command line.'

Assert-Contains $mysqlSetup 'mysql-server\.pid' `
    'MySQL setup must document actual server-PID tracking.'
if ($mysqlSetup -match 'jdbc:mysql://localhost') {
    throw 'MySQL setup must use the exact 127.0.0.1 loopback database target.'
}
$localApplicationExample =
    Read-ProjectFile 'backend/src/main/resources/application-local.example.yml'
Assert-Contains $localApplicationExample 'jdbc:mysql://127\.0\.0\.1:3306/legal_contract_assistant' `
    'Local backend example must use the exact loopback database target.'
if ($localApplicationExample -match 'jdbc:mysql://localhost') {
    throw 'Local backend example retains the ambiguous localhost database target.'
}

$qaApi = Read-ProjectFile 'docs/qa-ask-api.md'
foreach ($term in @(
    'glm-4.7',
    'embedding-3',
    'JSON_OBJECT',
    '2048',
    'current session',
    'X-QA-Session-Token',
    'not production validation'
)) {
    if ($qaApi.IndexOf($term, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "QA API docs are missing required operational detail: $term"
    }
}

$frontendEnvironment = Read-ProjectFile 'frontend/.env.example'
Assert-Contains $frontendEnvironment '(?m)^VITE_API_BASE_URL=http://127\.0\.0\.1:8080$' `
    'Frontend environment example must target the fixed loopback backend.'
Assert-Contains $frontendEnvironment '(?m)^VITE_ADMIN_API_TOKEN=replace-with-local-admin-token$' `
    'Frontend environment example must retain a non-secret admin-token placeholder.'
Assert-Contains $qaApi 'QA ask request timeout:\s*240 seconds' `
    'QA API docs must disclose the long-running ask timeout.'
Assert-Contains $qaApi 'Default API request timeout remains 8 seconds' `
    'QA API docs must distinguish the unchanged global request timeout.'


$setupTokens = $null
$setupErrors = $null
$setupAst = [Management.Automation.Language.Parser]::ParseFile(
    (Join-Path $projectRoot 'scripts/setup-local-deps.ps1'),
    [ref]$setupTokens,
    [ref]$setupErrors)
if ($setupErrors.Count -gt 0) {
    throw 'Cannot run dependency recovery semantics against invalid PowerShell.'
}
foreach ($functionName in @(
    'Remove-InvalidDownload',
    'Receive-VerifiedDownload',
    'Get-ElasticsearchChecksum',
    'Receive-VerifiedElasticsearchArchive'
)) {
    $definition = @($setupAst.FindAll({
        param($node)
        $node -is [Management.Automation.Language.FunctionDefinitionAst] -and
            $node.Name -eq $functionName
    }, $true))
    if ($definition.Count -ne 1) {
        throw "Dependency recovery helper is not uniquely defined: $functionName"
    }
    Invoke-Expression $definition[0].Extent.Text
}

$script:downloadContractRoot = [IO.Path]::GetFullPath((Join-Path `
    $projectRoot ".local/contract-download-$([Guid]::NewGuid().ToString('N'))"))
$localContractRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot '.local'))
if (-not $script:downloadContractRoot.StartsWith(
    ($localContractRoot.TrimEnd([IO.Path]::DirectorySeparatorChar) +
        [IO.Path]::DirectorySeparatorChar),
    [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Dependency recovery test root escaped .local.'
}
[IO.Directory]::CreateDirectory($script:downloadContractRoot) | Out-Null
function Assert-UnderLocalRoot([string]$Path) {
    $fullPath = [IO.Path]::GetFullPath($Path)
    $rootPrefix = $script:downloadContractRoot.TrimEnd(
        [IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
    if (-not $fullPath.Equals($script:downloadContractRoot,
            [StringComparison]::OrdinalIgnoreCase) -and
        -not $fullPath.StartsWith($rootPrefix,
            [StringComparison]::OrdinalIgnoreCase)) {
        throw "Dependency recovery test path escaped its root: $fullPath"
    }
    return $fullPath
}
$priorWarningPreference = $WarningPreference
try {
    $WarningPreference = 'SilentlyContinue'
    $destination = Join-Path $script:downloadContractRoot 'archive.zip'
    [IO.File]::WriteAllText($destination, 'cached-corrupt')
    [IO.File]::WriteAllText("$destination.partial", 'stale-partial')
    $script:downloadAttempts = 0
    $script:stalePartialWasRemoved = $false
    function Receive-Archive([string]$Uri, [string]$Destination) {
        $script:downloadAttempts++
        if ($script:downloadAttempts -eq 1) {
            $script:stalePartialWasRemoved = -not [IO.File]::Exists(
                "$Destination.partial")
            [IO.File]::WriteAllText($Destination, 'fresh-corrupt')
        } else {
            [IO.File]::WriteAllText($Destination, 'verified')
        }
    }
    $validator = {
        param($candidate)
        if ([IO.File]::ReadAllText($candidate) -ne 'verified') {
            throw 'synthetic verification failure'
        }
    }
    Receive-VerifiedDownload -Uri 'https://invalid.example/archive.zip' `
        -Destination $destination -Validate $validator | Out-Null
    if ($script:downloadAttempts -ne 2 -or
        -not $script:stalePartialWasRemoved -or
        [IO.File]::ReadAllText($destination) -ne 'verified') {
        throw 'Invalid cache recovery did not perform one clean bounded retry.'
    }

    $alwaysBad = Join-Path $script:downloadContractRoot 'always-bad.zip'
    $script:downloadAttempts = 0
    function Receive-Archive([string]$Uri, [string]$Destination) {
        $script:downloadAttempts++
        [IO.File]::WriteAllText($Destination, 'corrupt')
        [IO.File]::WriteAllText("$Destination.partial", 'partial')
    }
    Assert-ThrowsLike {
        Receive-VerifiedDownload -Uri 'https://invalid.example/always-bad.zip' `
            -Destination $alwaysBad -Validate $validator | Out-Null
    } '*Download verification failed after 2 fresh attempt(s)*' `
        'Dependency verification retries must be bounded.'
    if ($script:downloadAttempts -ne 2 -or
        [IO.File]::Exists($alwaysBad) -or
        [IO.File]::Exists("$alwaysBad.partial")) {
        throw 'Failed verified downloads must leave no corrupt complete/partial file.'
    }
    $esArchiveName = 'synthetic-elasticsearch.zip'
    $esArchiveUri = 'https://invalid.example/synthetic-elasticsearch.zip'
    $esChecksumUri = "$esArchiveUri.sha512"
    $esArchiveDestination = Join-Path $script:downloadContractRoot $esArchiveName
    $esChecksumDestination = "$esArchiveDestination.sha512"
    [IO.File]::WriteAllText($esArchiveDestination, 'official-archive-bytes')
    $actualSyntheticSha512 = (Get-FileHash -LiteralPath $esArchiveDestination `
        -Algorithm SHA512).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText(
        $esChecksumDestination,
        (('0' * 128) + "  $esArchiveName"))
    $script:esArchiveDownloads = 0
    $script:esChecksumDownloads = 0
    function Assert-ZipIntegrity([string]$ArchivePath) { }
    function Receive-Archive([string]$Uri, [string]$Destination) {
        if ($Uri -eq $esChecksumUri) {
            $script:esChecksumDownloads++
            [IO.File]::WriteAllText(
                $Destination,
                ($actualSyntheticSha512 + "  $esArchiveName"))
            return
        }
        if ($Uri -eq $esArchiveUri) {
            $script:esArchiveDownloads++
            [IO.File]::WriteAllText($Destination, 'official-archive-bytes')
            return
        }
        throw "Unexpected synthetic Elasticsearch URI: $Uri"
    }
    Receive-VerifiedElasticsearchArchive `
        -Uri $esArchiveUri `
        -Destination $esArchiveDestination `
        -ChecksumUri $esChecksumUri `
        -ChecksumDestination $esChecksumDestination `
        -ArchiveName $esArchiveName | Out-Null
    $recoveredChecksum = Get-ElasticsearchChecksum `
        -ChecksumPath $esChecksumDestination `
        -ArchiveName $esArchiveName
    if ($script:esChecksumDownloads -ne 1 -or
        $script:esArchiveDownloads -ne 2 -or
        $recoveredChecksum -cne $actualSyntheticSha512) {
        throw ('A valid-looking wrong Elasticsearch checksum was not refreshed ' +
            'together with its archive.')
    }
} finally {
    $WarningPreference = $priorWarningPreference
    if ([IO.Directory]::Exists($script:downloadContractRoot)) {
        [IO.Directory]::Delete($script:downloadContractRoot, $true)
    }
}

Write-Output 'Local stack contract checks passed.'
