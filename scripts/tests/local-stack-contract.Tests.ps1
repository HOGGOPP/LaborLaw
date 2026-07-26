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

$elasticsearch = Read-ProjectFile 'scripts/start-local-elasticsearch.ps1'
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
    'http://127.0.0.1:5173/',
    "'ZAI_API_KEY'",
    '[Environment]::SetEnvironmentVariable($name, $null, ''Process'')'
)) {
    if ($startStack.IndexOf($literal, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw "Full-stack start is missing required contract: $literal"
    }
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
