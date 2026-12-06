#requires -Version 5.1
<#
.SYNOPSIS
  Prepares the MoneyStat bug-report worker: reads the GitHub App IDs with gh,
  converts the private key to PKCS#8, writes gitignored secret files, optionally
  pushes Cloudflare secrets + deploys, and injects the worker endpoint into the clients.
  Secrets are NEVER printed.
.NOTES
  One-time manual steps (browser):
    1. https://github.com/settings/apps/new  -> Issues RW, Contents RW, webhook off
    2. Install App on the repository, generate a private key (.pem downloads)
    3. npx wrangler login  (Cloudflare account)
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\worker\bug-report\setup-bug-report.ps1 `
    -AppSlug 'moneystat-bug-reports' -SetCloudflareSecrets -InjectIntoClients
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$AppSlug,
    [string]$Repo = 'RomanLyavin/MoneyStat',
    [string]$KeyPath,
    [switch]$SetCloudflareSecrets,
    [switch]$InjectIntoClients,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$root = Split-Path -Parent (Split-Path -Parent $here)
$utf8 = New-Object System.Text.UTF8Encoding($false)

if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw 'gh CLI not found in PATH.' }

# 1. GitHub App (read-only)
$appJson = gh api "apps/$AppSlug" 2>$null
if ($LASTEXITCODE -ne 0 -or -not $appJson) {
    throw "GitHub App '$AppSlug' not found. Create it: https://github.com/settings/apps/new"
}
$app = $appJson | ConvertFrom-Json
$appId = [string]$app.id
$clientId = [string]$app.client_id
Write-Host "GitHub App: $AppSlug (App ID $appId)"

# 2. Installation (read-only)
$instJson = gh api user/installations 2>$null
if ($LASTEXITCODE -ne 0 -or -not $instJson) { throw 'Cannot read installations. Install the App: https://github.com/settings/installations' }
$inst = ($instJson | ConvertFrom-Json).installations | Where-Object { $_.app_slug -eq $AppSlug } | Select-Object -First 1
if (-not $inst) { throw "App '$AppSlug' is not installed. Install it: https://github.com/settings/installations" }
$installationId = [string]$inst.id
Write-Host "Installation ID: $installationId"

# 3. Private key -> PKCS#8
if (-not $KeyPath) {
    $downloads = Join-Path $env:USERPROFILE 'Downloads'
    $candidate = Get-ChildItem $downloads -Filter '*.pem' -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $candidate) { throw "No .pem key found in $downloads. Generate one on the GitHub App page." }
    $KeyPath = $candidate.FullName
}
if (-not (Test-Path $KeyPath)) { throw "Key not found: $KeyPath" }

$openssl = 'C:\Program Files\Git\usr\bin\openssl.exe'
if (-not (Test-Path $openssl)) {
    $cmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($cmd) { $openssl = $cmd.Source } else { throw 'openssl not found (install Git for Windows).' }
}
$pkcs8 = Join-Path $here 'key.pkcs8.pem'
if (-not $DryRun) {
    & $openssl pkcs8 -topk8 -nocrypt -in $KeyPath -out $pkcs8
    if ($LASTEXITCODE -ne 0) { throw 'openssl pkcs8 conversion failed.' }
}
$keySource = if (Test-Path $pkcs8) { $pkcs8 } else { $KeyPath }
$keyOneLine = ([IO.File]::ReadAllText($keySource)) -replace "`r`n", "`n"
$keyOneLine = $keyOneLine.Trim()
$keyEscaped = $keyOneLine.Replace("`n", '\n')

# 4. Local secret files (gitignored, not printed)
$devVars = @(
    "GITHUB_APP_ID=$appId",
    "GITHUB_CLIENT_ID=$clientId",
    "GITHUB_INSTALLATION_ID=$installationId",
    "GITHUB_PRIVATE_KEY=`"$keyEscaped`""
) -join "`n"
$secretsEnv = @(
    "GITHUB_APP_ID=$appId",
    "GITHUB_CLIENT_ID=$clientId",
    "GITHUB_INSTALLATION_ID=$installationId",
    "GITHUB_PRIVATE_KEY_FILE=$pkcs8"
) -join "`n"

if ($DryRun) {
    Write-Host "[dry-run] would write .dev.vars, .bug-report-secrets.env and $pkcs8"
} else {
    [IO.File]::WriteAllText((Join-Path $here '.dev.vars'), $devVars, $utf8)
    [IO.File]::WriteAllText((Join-Path $here '.bug-report-secrets.env'), $secretsEnv, $utf8)
    Write-Host "Wrote: $here\.dev.vars (secrets, not printed)"
    Write-Host "Wrote: $here\.bug-report-secrets.env (secrets, not printed)"
    Write-Host "Wrote: $pkcs8"
}

# 5. Cloudflare secrets + deploy
$endpoint = ''
if ($SetCloudflareSecrets) {
    if ($DryRun) {
        Write-Host '[dry-run] would set Cloudflare secrets and run: npx wrangler deploy'
    } else {
        Push-Location $here
        try {
            $pairs = @{
                GITHUB_APP_ID          = $appId
                GITHUB_CLIENT_ID       = $clientId
                GITHUB_INSTALLATION_ID = $installationId
                GITHUB_PRIVATE_KEY     = $keyOneLine
            }
            foreach ($name in @('GITHUB_APP_ID', 'GITHUB_CLIENT_ID', 'GITHUB_INSTALLATION_ID', 'GITHUB_PRIVATE_KEY')) {
                $pairs[$name] | cmd /c "npx wrangler secret put $name"
                if ($LASTEXITCODE -ne 0) { throw "wrangler secret put $name failed. Run: npx wrangler login" }
                Write-Host "Cloudflare secret set: $name"
            }
            $deployOutput = (cmd /c "npx wrangler deploy" 2>&1 | Out-String)
            if ($LASTEXITCODE -ne 0) { throw "wrangler deploy failed: $($deployOutput.Trim())" }
            $ansi = [char]27
            $plain = $deployOutput -replace "$ansi\[[0-9;]*m", ''
            $match = [regex]::Match($plain, 'https://[A-Za-z0-9.-]+\.workers\.dev')
            if (-not $match.Success) { throw 'Could not find the workers.dev URL in the deploy output.' }
            $endpoint = $match.Value
            [IO.File]::WriteAllText((Join-Path $here '.bug-report-endpoint.txt'), $endpoint, $utf8)
            Write-Host "Worker endpoint: $endpoint"
        } finally { Pop-Location }
    }
}

# 6. Inject endpoint into Android + Web
if ($InjectIntoClients) {
    if (-not $endpoint) {
        Write-Host 'Endpoint unknown (deploy was not run); nothing injected.'
    } else {
        $strings = Join-Path $root 'androidApp\src\main\res\values\strings.xml'
        $mainKt = Join-Path $root 'webApp\src\commonMain\kotlin\moneystat\web\Main.kt'
        $s = [IO.File]::ReadAllText($strings)
        $s = [regex]::Replace($s, '<string name="bug_report_endpoint">[^<]*</string>', "<string name=`"bug_report_endpoint`">$endpoint</string>")
        [IO.File]::WriteAllText($strings, $s, $utf8)
        $w = [IO.File]::ReadAllText($mainKt)
        $w = [regex]::Replace($w, 'const val BUG_REPORT_ENDPOINT = "[^"]*"', "const val BUG_REPORT_ENDPOINT = `"$endpoint`"")
        [IO.File]::WriteAllText($mainKt, $w, $utf8)
        Write-Host 'Injected endpoint into Android strings.xml and Web Main.kt. Rebuild and release.'
    }
}
Write-Host 'Done.'
