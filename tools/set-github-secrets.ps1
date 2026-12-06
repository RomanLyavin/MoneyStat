#requires -Version 5.1
<#
.SYNOPSIS
  Sets the GitHub Actions signing secrets from the local keystore.properties.
  Values are piped to `gh secret set` and are NEVER printed.
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\tools\set-github-secrets.ps1 -DryRun
  powershell -ExecutionPolicy Bypass -File .\tools\set-github-secrets.ps1
#>
[CmdletBinding()]
param(
    [string]$Repo = 'RomanLyavin/MoneyStat',
    [string]$KeystoreProperties,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $KeystoreProperties) { $KeystoreProperties = Join-Path $root 'keystore.properties' }

if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw 'gh CLI not found in PATH.' }
if (-not (Test-Path $KeystoreProperties)) { throw "Not found: $KeystoreProperties" }

$props = @{}
foreach ($line in [IO.File]::ReadAllLines($KeystoreProperties)) {
    $line = $line.TrimStart([char]0xFEFF)
    if ($line -match '^\s*#' -or $line -notmatch '=') { continue }
    $parts = $line -split '=', 2
    $props[$parts[0].Trim()] = $parts[1].Trim()
}
foreach ($k in @('storeFile', 'storePassword', 'keyAlias', 'keyPassword')) {
    if (-not $props.ContainsKey($k) -or [string]::IsNullOrWhiteSpace($props[$k])) {
        throw "Missing '$k' in $KeystoreProperties"
    }
}

$keystore = $props['storeFile']
if (-not [IO.Path]::IsPathRooted($keystore)) { $keystore = Join-Path $root $keystore }
if (-not (Test-Path $keystore)) { throw "Keystore file not found: $keystore" }

$values = [ordered]@{
    KEYSTORE_BASE64   = [Convert]::ToBase64String([IO.File]::ReadAllBytes($keystore))
    KEYSTORE_PASSWORD = $props['storePassword']
    KEY_ALIAS         = $props['keyAlias']
    KEY_PASSWORD      = $props['keyPassword']
}

Write-Host "Repo: $Repo"
Write-Host "Keystore: $keystore"
foreach ($name in $values.Keys) {
    if ($DryRun) { Write-Host "[dry-run] would set $name"; continue }
    $values[$name] | gh secret set $name --repo $Repo
    if ($LASTEXITCODE -ne 0) { throw "gh secret set $name failed" }
    Write-Host "set $name"
}
Write-Host 'Done.'
