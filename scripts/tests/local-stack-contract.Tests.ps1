$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

function Read-ProjectFile([string]$RelativePath) {
    return Get-Content -Raw -LiteralPath (Join-Path $projectRoot $RelativePath)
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
if ($common -match '(?i)\[int\]\$Pid\b') {
    throw 'PowerShell helpers must not shadow the read-only automatic $PID variable.'
}

. (Join-Path $projectRoot 'scripts/local-stack-common.ps1')

if (-not (Test-HttpStatusAccepted -ActualStatusCode 200 -ExpectedStatusCode 200)) {
    throw 'HTTP 200 was rejected by exact frontend readiness policy.'
}
if (Test-HttpStatusAccepted -ActualStatusCode 204 -ExpectedStatusCode 200) {
    throw 'HTTP 204 was accepted by exact frontend readiness policy.'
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

$esEnvironmentNames = @('ES_JAVA_HOME', 'ES_PATH_CONF', 'ES_JAVA_OPTS')
$originalEsEnvironment = @{}
foreach ($name in $esEnvironmentNames) {
    $originalEsEnvironment[$name] =
        [Environment]::GetEnvironmentVariable($name, 'Process')
}
$managedEsJavaHome = Join-Path $expectedEsHome 'jdk'
$childPowerShell = Join-Path $env:SystemRoot `
    'System32/WindowsPowerShell/v1.0/powershell.exe'
$childEnvironmentCommand = '[Console]::Write(("{0}|{1}|{2}" -f $env:ES_JAVA_HOME, $env:ES_PATH_CONF, [Environment]::GetEnvironmentVariable("ES_JAVA_OPTS", "Process")))'
$childEnvironmentEncoded = [Convert]::ToBase64String(
    [Text.Encoding]::Unicode.GetBytes($childEnvironmentCommand))
try {
    [Environment]::SetEnvironmentVariable(
        'ES_JAVA_HOME', 'prior-java-home', 'Process')
    [Environment]::SetEnvironmentVariable(
        'ES_PATH_CONF', 'prior-config-path', 'Process')
    [Environment]::SetEnvironmentVariable(
        'ES_JAVA_OPTS', '-Xms9g -Xmx9g', 'Process')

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
            return $result
        }
    $expectedChildEnvironment = "$managedEsJavaHome|$expectedEsConfig|"
    if (($childEnvironment -join '') -ne $expectedChildEnvironment) {
        throw "Managed Elasticsearch child environment mismatch: $childEnvironment"
    }
    $expectedPriorEsEnvironment = @{
        ES_JAVA_HOME = 'prior-java-home'
        ES_PATH_CONF = 'prior-config-path'
        ES_JAVA_OPTS = '-Xms9g -Xmx9g'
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

$mysql = Read-ProjectFile 'scripts/start-local-mysql.ps1'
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

$elasticsearch = Read-ProjectFile 'scripts/start-local-elasticsearch.ps1'
Assert-Contains $elasticsearch '\$elasticsearchJdk\s*=\s*Join-Path\s+\$elasticsearchHome\s+[''"]jdk[''"]' `
    'Elasticsearch bundled JDK path is not derived from the pinned install.'
Assert-Contains $elasticsearch '\$elasticsearchJava\s*=\s*Join-Path\s+\$elasticsearchJdk\s+[''"]bin/java\.exe[''"]' `
    'Elasticsearch PID executable is not derived from the bundled JDK.'
Assert-Contains $elasticsearch '(?s)Invoke-WithElasticsearchEnvironment.+-JavaHome\s+\$elasticsearchJdk' `
    'Elasticsearch launch does not pin ES_JAVA_HOME to the bundled JDK.'
Assert-Contains $elasticsearch '(?s)Write-PidRecord.+-ExpectedExecutable\s+\$elasticsearchJava' `
    'Elasticsearch PID identity is not aligned with the bundled JDK launch.'
foreach ($line in @(
    'cluster.name: laborlaw-local',
    'node.name: laborlaw-local-1',
    'network.host: 127.0.0.1',
    'http.port: 9200',
    'discovery.type: single-node',
    'xpack.security.enabled: false',
    'path.data:',
    'path.logs:',
    '/_cluster/health?wait_for_status=yellow',
    'WindowStyle Hidden'
)) {
    if ($elasticsearch.IndexOf($line, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Elasticsearch startup is missing required contract: $line"
    }
}

if ($elasticsearch -match '(?i)Stop-Process[^\r\n]+\$serverPid') {
    throw 'Elasticsearch startup must not stop an unverified PID-file process.'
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
Assert-Contains $startStack 'Import-LocalEnvironment\s+-RejectPlaceholders' `
    'Full-stack start must reject placeholder environment values before launch.'
Assert-Ordered $startStack @(
    'start-local-mysql.ps1',
    'start-local-elasticsearch.ps1',
    'Start-LocalBackend',
    'Start-LocalFrontend'
) 'Full-stack startup order is unsafe.'
foreach ($literal in @(
    'spring.flyway.enabled=true',
    'http://127.0.0.1:8080/api/health',
    'http://127.0.0.1:5173/'

)) {
    if ($startStack.IndexOf($literal, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Full-stack start is missing required contract: $literal"
    }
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
        'allowed-vite-token') {
        throw 'Frontend lost an explicitly allowlisted VITE value.'
    }
    if ($script:frontendObservedEnvironment.LOCAL_STACK_CONTRACT_UNRELATED -ne
        'unrelated-value') {
        throw 'Frontend scrubbed an unrelated environment value.'
    }
    if ([Environment]::GetEnvironmentVariable(
        'VITE_API_BASE_URL', 'Process') -ne 'http://allowed-api' -or
        [Environment]::GetEnvironmentVariable(
        'VITE_ADMIN_API_TOKEN', 'Process') -ne 'allowed-vite-token') {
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
Assert-Contains $import "Invoke-RestMethod\s+``?\s*\r?\n\s*-Method Post" `
    'Knowledge import must POST through Invoke-RestMethod.'
Assert-Contains $import 'http://127\.0\.0\.1:8080/api/admin/local/knowledge/import' `
    'Knowledge import must target the fixed local endpoint.'
Assert-Contains $import "'X-Admin-Token'\s*=\s*\`$env:ADMIN_API_TOKEN" `
    'Knowledge import must use the configured admin token header.'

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

Write-Output 'Local stack contract checks passed.'
