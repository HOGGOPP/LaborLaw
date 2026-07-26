$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

Initialize-LocalRoot
$stopOrder = @(
    'frontend',
    'backend',
    'elasticsearch',
    'mysql'
)
foreach ($component in $stopOrder) {
    Stop-VerifiedProcess -Name $component
}
Write-Output 'Portable local stack stop sequence completed.'
