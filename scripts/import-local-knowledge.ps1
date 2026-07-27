$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'local-stack-common.ps1')

Import-LocalEnvironment -RejectPlaceholders
Assert-RequiredEnvironment -RejectPlaceholders -Names @('ADMIN_API_TOKEN')
Assert-LocalMutationTargets
$result = Invoke-RestMethod `
    -Method Post `
    -Uri 'http://127.0.0.1:8080/api/admin/local/knowledge/import' `
    -Headers @{ 'X-Admin-Token' = $env:ADMIN_API_TOKEN }
$result
