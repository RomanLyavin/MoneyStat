#requires -Version 5.1
<#
.SYNOPSIS
  Prepares the MoneyStat bug-report worker without printing any secret.
  Uses a JWT signed by the GitHub App private key to read the App ID / Client ID /
  Installation ID from GitHub, converts the key to PKCS#8, writes gitignored
  secret files, optionally sets Cloudflare secrets + deploys, and injects the
  worker endpoint into the Android and Web clients.
.NOTES
  One-time manual steps:
    1. Create the GitHub App (Issues RW, Contents RW, webhook off) at
       https://github.com/settings/apps - only its numeric App ID is copied.
    2. Install the App on the repository.
    3. Generate a private key (.pem downloads).
    4. npx wrangler login
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\worker\bug-report\setup-bug-report.ps1 `
    -AppId 123456 -SetCloudflareSecrets -InjectIntoClients
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\worker\bug-report\setup-bug-report.ps1 -SelfTest
#>
[CmdletBinding()]
param(
    [string]$AppId,
    [string]$KeyPath,
    [switch]$SetCloudflareSecrets,
    [switch]$InjectIntoClients,
    [switch]$SelfTest,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$root = Split-Path -Parent (Split-Path -Parent $here)
$utf8 = New-Object System.Text.UTF8Encoding($false)

# --- openssl ---
$openssl = 'C:\Program Files\Git\usr\bin\openssl.exe'
if (-not (Test-Path $openssl)) {
    $cmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($cmd) { $openssl = $cmd.Source } else { throw 'openssl not found (install Git for Windows).' }
}

function ConvertTo-Base64Url([byte[]]$bytes) {
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

# openssl writes progress to stderr; PS 5.1 + ErrorActionPreference=Stop would throw on it.
function Invoke-OpenSsl([string[]]$Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { return (& $openssl @Arguments 2>&1) } finally { $ErrorActionPreference = $previous }
}

function New-GitHubAppJwt([string]$id, [string]$keyFile) {
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $header = '{"alg":"RS256","typ":"JWT"}'
    $payload = "{`"iat`":$($now-60),`"exp`":$($now+540),`"iss`":`"$id`"}"
    $head = ConvertTo-Base64Url ([Text.Encoding]::UTF8.GetBytes($header))
    $body = ConvertTo-Base64Url ([Text.Encoding]::UTF8.GetBytes($payload))
    $unsigned = "$head.$body"
    $tmpIn = [IO.Path]::GetTempFileName()
    $tmpSig = [IO.Path]::GetTempFileName()
    try {
        [IO.File]::WriteAllText($tmpIn, $unsigned, [Text.Encoding]::ASCII)
        Invoke-OpenSsl @('dgst', '-sha256', '-sign', $keyFile, '-out', $tmpSig, $tmpIn) | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'openssl JWT signing failed' }
        return "$unsigned." + (ConvertTo-Base64Url ([IO.File]::ReadAllBytes($tmpSig)))
    } finally {
        Remove-Item $tmpIn, $tmpSig -Force -ErrorAction SilentlyContinue
    }
}

# --- self-test: JWT signature must verify with the matching public key ---
if ($SelfTest) {
    $tmp = Join-Path $env:TEMP ("moneystat-jwt-" + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $tmp | Out-Null
    try {
        Invoke-OpenSsl @('genrsa', '-out', "$tmp\k.pem", '2048') | Out-Null
        Invoke-OpenSsl @('rsa', '-in', "$tmp\k.pem", '-pubout', '-out', "$tmp\pub.pem") | Out-Null
        $jwt = New-GitHubAppJwt '12345' "$tmp\k.pem"
        $parts = $jwt.Split('.')
        $sig = $parts[2].Replace('-', '+').Replace('_', '/')
        switch ($sig.Length % 4) { 2 { $sig += '==' } 3 { $sig += '=' } }
        [IO.File]::WriteAllBytes("$tmp\sig.bin", [Convert]::FromBase64String($sig))
        [IO.File]::WriteAllText("$tmp\input.txt", "$($parts[0]).$($parts[1])", [Text.Encoding]::ASCII)
        $verify = Invoke-OpenSsl @('dgst', '-sha256', '-verify', "$tmp\pub.pem", '-signature', "$tmp\sig.bin", "$tmp\input.txt")
        if ($LASTEXITCODE -ne 0) { throw 'JWT signature verification failed' }
        Write-Host ($verify -join ' ')
        Write-Host 'JWT self-test: OK'
    } finally {
        Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
    return
}

# --- App ID (the only manual number) ---
if (-not $AppId) {
    $AppId = (Read-Host 'GitHub App ID (App settings page, field "App ID")').Trim()
}
if ($AppId -notmatch '^\d+$') { throw "App ID must be numeric, got '$AppId'." }

# --- private key ---
function Get-DownloadsFolder {
    # реальная папка загрузок может быть не %USERPROFILE%\Downloads
    $reg = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders' -ErrorAction SilentlyContinue
    $dl = $reg.'{374DE290-123F-4565-9164-39C4925E467B}'
    if ($dl) {
        $dl = [Environment]::ExpandEnvironmentVariables($dl)
        if (Test-Path $dl) { return $dl }
    }
    $fallback = Join-Path $env:USERPROFILE 'Downloads'
    if (Test-Path $fallback) { return $fallback }
    return $null
}

if (-not $KeyPath) {
    $downloads = Get-DownloadsFolder
    if (-not $downloads) { throw 'Downloads folder not found; pass -KeyPath explicitly.' }
    $candidate = Get-ChildItem $downloads -Filter '*.pem' -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $candidate) { throw "No .pem key found in $downloads. Generate one on the GitHub App page." }
    $KeyPath = $candidate.FullName
    Write-Host "Using key: $KeyPath"
}
if (-not (Test-Path $KeyPath)) { throw "Key not found: $KeyPath" }

# --- JWT + GitHub App metadata (no secret is printed) ---
$jwt = New-GitHubAppJwt $AppId $KeyPath
$headers = @{
    Authorization = "Bearer $jwt"
    Accept        = 'application/vnd.github+json'
    'User-Agent'  = 'MoneyStat-Setup'
}
try {
    $app = Invoke-RestMethod -Uri 'https://api.github.com/app' -Headers $headers -Method Get
} catch {
    throw "GitHub rejected the App ID/private key: $($_.Exception.Message)"
}
$clientId = [string]$app.client_id
Write-Host "GitHub App: $($app.slug) (App ID $AppId)"

try {
    $installations = @(Invoke-RestMethod -Uri 'https://api.github.com/app/installations' -Headers $headers -Method Get)
} catch {
    throw "Cannot read installations: $($_.Exception.Message)"
}
$inst = $installations | Where-Object { [string]$_.app_id -eq $AppId } | Select-Object -First 1
if (-not $inst) { throw "App '$($app.slug)' is not installed. Install it: https://github.com/settings/installations" }
$installationId = [string]$inst.id
Write-Host "Installation ID: $installationId"

# --- PKCS#8 conversion ---
$pkcs8 = Join-Path $here 'key.pkcs8.pem'
if (-not $DryRun) {
    Invoke-OpenSsl @('pkcs8', '-topk8', '-nocrypt', '-in', $KeyPath, '-out', $pkcs8) | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'openssl pkcs8 conversion failed.' }
}
$keySource = if (Test-Path $pkcs8) { $pkcs8 } else { $KeyPath }
$keyOneLine = ([IO.File]::ReadAllText($keySource)) -replace "`r`n", "`n"
$keyOneLine = $keyOneLine.Trim()
$keyEscaped = $keyOneLine.Replace("`n", '\n')

# --- local secret files (gitignored, not printed) ---
$devVars = @(
    "GITHUB_APP_ID=$AppId",
    "GITHUB_CLIENT_ID=$clientId",
    "GITHUB_INSTALLATION_ID=$installationId",
    "GITHUB_PRIVATE_KEY=`"$keyEscaped`""
) -join "`n"
$secretsEnv = @(
    "GITHUB_APP_ID=$AppId",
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

# --- Cloudflare secrets + deploy ---
$endpoint = ''
if ($SetCloudflareSecrets) {
    if ($DryRun) {
        Write-Host '[dry-run] would set Cloudflare secrets and run: npx wrangler deploy'
    } else {
        Push-Location $here
        try {
            $pairs = @{
                GITHUB_APP_ID          = $AppId
                GITHUB_CLIENT_ID       = $clientId
                GITHUB_INSTALLATION_ID = $installationId
                GITHUB_PRIVATE_KEY     = $keyOneLine
            }
            foreach ($name in @('GITHUB_APP_ID', 'GITHUB_CLIENT_ID', 'GITHUB_INSTALLATION_ID', 'GITHUB_PRIVATE_KEY')) {
                $previous = $ErrorActionPreference
                $ErrorActionPreference = 'Continue'   # wrangler warnings on stderr are not fatal
                try { $pairs[$name] | cmd /c "npx wrangler secret put $name" } finally { $ErrorActionPreference = $previous }
                if ($LASTEXITCODE -ne 0) { throw "wrangler secret put $name failed. Run: npx wrangler login" }
                Write-Host "Cloudflare secret set: $name"
            }
            $previous = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'       # wrangler writes WARNING lines to stderr
            try { $deployOutput = (cmd /c "npx wrangler deploy" 2>&1 | Out-String) } finally { $ErrorActionPreference = $previous }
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

# --- inject endpoint into Android + Web ---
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
