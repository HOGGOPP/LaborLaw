$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

function Escape-MySqlLiteral([string]$Value) {
    return $Value.Replace('\', '\\').Replace("'", "''")
}
function Invoke-MySqlStatement(
    [string]$ClientPath, [string]$UserName, [string]$Password,
    [string]$Sql, [string]$Database = '') {
    $arguments = @('--protocol=TCP', '--host=127.0.0.1', '--port=3306',
        "--user=$UserName", '--batch', '--skip-column-names', '--silent')
    if (-not [string]::IsNullOrWhiteSpace($Database)) {
        $arguments += "--database=$Database"
    }
    Invoke-WithMySqlClientEnvironment -Password $Password -Action {
        $Sql | & $ClientPath $arguments 2>$null | Out-Null
        if ($LASTEXITCODE -ne 0) {
            throw "MySQL statement failed for local account $UserName."
        }
    }
}
function Wait-MySqlReady(
    [string]$ClientPath, [string]$UserName, [string]$Password,
    [int]$TimeoutSeconds, [string]$Database = '') {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        try {
            Invoke-MySqlStatement -ClientPath $ClientPath -UserName $UserName `
                -Password $Password -Sql 'SELECT 1;' -Database $Database
            return
        } catch { Start-Sleep -Milliseconds 500 }
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for MySQL SQL readiness as $UserName."
}

function Wait-MySqlServerPid([string]$Path, [int]$TimeoutSeconds) {
    $safePath = Assert-UnderLocalRoot $Path
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        if (Test-Path -LiteralPath $safePath -PathType Leaf) {
            $value = (Get-Content -Raw -LiteralPath $safePath).Trim()
            $serverPid = 0
            if ([int]::TryParse($value, [ref]$serverPid) -and
                $serverPid -gt 0) {
                return $serverPid
            }
        }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for MySQL server PID file: $safePath"
}

function Wait-MySqlAdministrativeReady(
    [string]$ClientPath,
    [string]$ConfiguredPassword,
    [int]$TimeoutSeconds
) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        try {
            Invoke-MySqlStatement -ClientPath $ClientPath -UserName 'root' `
                -Password $ConfiguredPassword -Sql 'SELECT 1;'
            return $true
        } catch {
        }
        try {
            Invoke-MySqlStatement -ClientPath $ClientPath -UserName 'root' `
                -Password '' -Sql 'SELECT 1;'
            return $false
        } catch {
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw 'Timed out waiting for project-local MySQL administrative readiness.'
}
Import-LocalEnvironment
Assert-LocalDatabaseTarget
Initialize-LocalRoot
Normalize-ProcessPathEnvironment
Assert-RequiredEnvironment -RejectPlaceholders -Names @('DB_USERNAME', 'DB_PASSWORD')
Assert-AsciiMySqlPassword -Password $env:DB_PASSWORD | Out-Null
if ($env:DB_USERNAME -ne 'laborlaw_app') {
    throw 'DB_USERNAME must be laborlaw_app for the portable local database.'
}
$mysqlHome = Assert-UnderLocalRoot((Join-Path $script:LocalRoot 'mysql/mysql-8.4.10-winx64'))
$mysqld = Join-Path $mysqlHome 'bin/mysqld.exe'
$mysqlClient = Join-Path $mysqlHome 'bin/mysql.exe'
foreach ($executable in @($mysqld, $mysqlClient)) {
    if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) {
        throw "MySQL executable not found: $executable"
    }
}
$mysqlDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'mysql'))
$dataDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'mysql-data'))
$logDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'logs/mysql'))
$runDirectory = Ensure-LocalDirectory((Join-Path $script:LocalRoot 'run'))
$mysqlIni = Assert-UnderLocalRoot((Join-Path $mysqlDirectory 'my.ini'))
$serverPidPath = Assert-UnderLocalRoot((Join-Path $runDirectory 'mysql-server.pid'))
$configuredMarker = Assert-UnderLocalRoot(
    (Join-Path $dataDirectory '.project-account-configured'))
$errorLog = Assert-UnderLocalRoot((Join-Path $logDirectory 'mysqld.log'))
$basedirValue = ConvertTo-PortablePath $mysqlHome
$datadirValue = ConvertTo-PortablePath $dataDirectory
$errorLogValue = ConvertTo-PortablePath $errorLog
$serverPidValue = ConvertTo-PortablePath $serverPidPath
$mysqlConfiguration = @"
[mysqld]
basedir=$basedirValue
datadir=$datadirValue
log-error=$errorLogValue
pid-file=$serverPidValue
bind-address=127.0.0.1
port=3306
character-set-server=utf8mb4
collation-server=utf8mb4_unicode_ci
"@
Write-Utf8NoBomFile -Path $mysqlIni -Content $mysqlConfiguration

$hasSystemTables = Test-Path -LiteralPath (Join-Path $dataDirectory 'mysql')
$newDataDirectory = -not $hasSystemTables
if ($newDataDirectory) {
    $unexpectedFiles = @(Get-ChildItem -LiteralPath $dataDirectory -Force -ErrorAction Stop)
    if ($unexpectedFiles.Count -gt 0) {
        throw ('MySQL data directory has files but no system tables; refusing ' +
            "to initialize over it: $dataDirectory")
    }
    $initializeOut = Assert-UnderLocalRoot((Join-Path $logDirectory 'initialize.out.log'))
    $initializeError = Assert-UnderLocalRoot((Join-Path $logDirectory 'initialize.err.log'))
    $initializeProcess = Invoke-WithMySqlServerEnvironment -Action {
        Start-Process -FilePath $mysqld -ArgumentList @(
        "--defaults-file=$(Quote-CommandArgument $mysqlIni)", '--initialize-insecure') `
        -WorkingDirectory $mysqlDirectory -RedirectStandardOutput $initializeOut `
        -RedirectStandardError $initializeError -WindowStyle Hidden -Wait -PassThru
    }
    if ($initializeProcess.ExitCode -ne 0) {
        throw ('MySQL initialization failed. Inspect the project-local logs ' + "under $logDirectory.")
    }
}
$mysqlTracked = Test-TrackedProcess -Name 'mysql'
$mysqlProvisioned = Test-Path -LiteralPath $configuredMarker -PathType Leaf
$startupMode = Get-MySqlStartupMode `
    -Tracked $mysqlTracked `
    -Provisioned $mysqlProvisioned `
    -NewDataDirectory $newDataDirectory
if ($startupMode -eq 'VerifyReady') {
    Wait-MySqlReady -ClientPath $mysqlClient -UserName $env:DB_USERNAME `
        -Password $env:DB_PASSWORD -Database 'legal_contract_assistant' `
        -TimeoutSeconds 30
    Write-Output 'Project-local MySQL is already running and provisioned.'
    return
}

if ($startupMode -like 'Start*') {
    Assert-PortAvailable -HostName '127.0.0.1' -Port 3306 -Component 'MySQL'
    if (Test-Path -LiteralPath $serverPidPath) {
        Remove-Item -LiteralPath $serverPidPath -Force
    }
    $standardOutput = Assert-UnderLocalRoot(
        (Join-Path $logDirectory 'mysqld.out.log'))
    $standardError = Assert-UnderLocalRoot(
        (Join-Path $logDirectory 'mysqld.err.log'))
    $launcher = Invoke-WithMySqlServerEnvironment -Action {
        Start-Process -FilePath $mysqld -ArgumentList @(
        "--defaults-file=$(Quote-CommandArgument $mysqlIni)") `
        -WorkingDirectory $mysqlDirectory -RedirectStandardOutput $standardOutput `
        -RedirectStandardError $standardError -WindowStyle Hidden -PassThru
    }
    $serverPid = 0
    try {
        $serverPid = Wait-MySqlServerPid -Path $serverPidPath -TimeoutSeconds 30
        Write-PidRecord -Name 'mysql' -ProcessId $serverPid `
            -ExpectedExecutable $mysqld `
            -RequiredCommandLineTokens @("--defaults-file=$mysqlIni") | Out-Null
    } catch {
        $startupError = $_
        $cleanupErrors = [Collections.Generic.List[string]]::new()
        foreach ($candidate in @($serverPid, $launcher.Id) |
                Where-Object { $_ -gt 0 } | Select-Object -Unique) {
            try {
                $identity = Get-ProcessIdentity -ProcessId $candidate
                if ($identity) {
                    $validatedIdentity = Assert-ComponentProcessIdentity `
                        -Identity $identity `
                        -ExpectedExecutable $mysqld `
                        -RequiredCommandLineTokens @("--defaults-file=$mysqlIni") `
                        -Component 'MySQL startup cleanup'
                    Stop-ValidatedProcessIdentity `
                        -Identity $validatedIdentity `
                        -Component 'MySQL startup cleanup'
                }
            } catch {
                $cleanupErrors.Add("PID ${candidate}: " + $_.Exception.Message)
            }
        }
        if ($cleanupErrors.Count -gt 0) {
            throw ($startupError.Exception.Message + ' Cleanup failure(s): ' +
                ($cleanupErrors -join '; '))
        }
        throw $startupError
    }
}
Wait-TcpPort -HostName '127.0.0.1' -Port 3306 -TimeoutSeconds 60
if ($startupMode -eq 'StartAndVerify') {
    Wait-MySqlReady -ClientPath $mysqlClient -UserName $env:DB_USERNAME `
        -Password $env:DB_PASSWORD -Database 'legal_contract_assistant' `
        -TimeoutSeconds 30
    Write-Output 'Started project-local MySQL with existing provisioning.'
    return
}

$usesConfiguredRootPassword = Wait-MySqlAdministrativeReady `
    -ClientPath $mysqlClient `
    -ConfiguredPassword $env:DB_PASSWORD `
    -TimeoutSeconds 60
$rootPassword = ''
if ($usesConfiguredRootPassword) { $rootPassword = $env:DB_PASSWORD }
$escapedPassword = Escape-MySqlLiteral $env:DB_PASSWORD
$accountSql = @(
    'CREATE DATABASE IF NOT EXISTS `legal_contract_assistant` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;',
    "CREATE USER IF NOT EXISTS 'laborlaw_app'@'localhost' IDENTIFIED BY '__LOCAL_PASSWORD__';",
    "ALTER USER 'laborlaw_app'@'localhost' IDENTIFIED BY '__LOCAL_PASSWORD__';",
    "REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'laborlaw_app'@'localhost';",
    'GRANT ALL PRIVILEGES ON `legal_contract_assistant`.* TO ''laborlaw_app''@''localhost'';',
    "ALTER USER 'root'@'localhost' IDENTIFIED BY '__LOCAL_PASSWORD__';"
) -join [Environment]::NewLine
$accountSql = $accountSql.Replace('__LOCAL_PASSWORD__', $escapedPassword)
Complete-MySqlProvisioning `
    -Provision {
        Invoke-MySqlStatement -ClientPath $mysqlClient -UserName 'root' `
            -Password $rootPassword -Sql $accountSql
    } `
    -WaitUntilReady {
        Wait-MySqlReady -ClientPath $mysqlClient -UserName $env:DB_USERNAME `
            -Password $env:DB_PASSWORD -Database 'legal_contract_assistant' `
            -TimeoutSeconds 30
    } `
    -WriteMarker {
        'configured' | Set-Content `
            -LiteralPath $configuredMarker -Encoding ASCII
    }
Write-Output 'Started and provisioned project-local MySQL on 127.0.0.1:3306.'
