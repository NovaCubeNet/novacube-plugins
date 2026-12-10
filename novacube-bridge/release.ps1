# NovaCube-Bridge Release-Pipeline
#
# Baut das Plugin, erkennt Änderungen gegen den Plugin-Store, lädt die JAR
# über die NovaCube-API hoch und legt automatisch eine neue Store-Version an:
#
#   1. mvn package (JAVA_HOME + Maven-Pfad siehe unten)
#   2. SHA-256 der JAR gegen die neueste Store-Version vergleichen —
#      identisch = Abbruch ("keine Änderungen"), sonst weiter
#   3. Patch-Version hochzählen (1.0.x → 1.0.x+1, lokal in .last-version
#      gemerkt; mit -Version überschreibbar)
#   4. JAR via POST /api/uploads hochladen (öffentliche Download-URL)
#   5. Neue Store-Version via POST /api/plugins/:slug/versions registrieren
#      → der Store zeigt sie automatisch als neueste Version, alle Server
#      können sie sofort installieren
#
# Credentials: Environment-Variablen NOVACUBE_ADMIN_EMAIL / NOVACUBE_ADMIN_PASSWORD
# oder interaktive Eingabe. Der Account muss Admin-Rolle haben.
#
# Aufruf:  powershell -File release.ps1 [-Changelog "Text"] [-Version 1.0.5]
param(
    [string]$Version = '',
    [string]$Changelog = 'Bugfixes und Verbesserungen',
    [string]$ApiBase = 'https://api.novacube.net',
    [string]$Email = $env:NOVACUBE_ADMIN_EMAIL,
    [string]$Password = $env:NOVACUBE_ADMIN_PASSWORD,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'

# ── Pfade (diese Maschine) ─────────────────────────────────────────
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot' }
$Maven = 'C:\Users\TimTi\tools\apache-maven-3.9.9\bin\mvn.cmd'
$ProjectDir = $PSScriptRoot
$Slug = 'novacube-bridge'

$JarPath = Join-Path $ProjectDir 'target\novacube-bridge-1.0.0.jar'
$VersionFile = Join-Path $ProjectDir '.last-version'
$CookieJar = Join-Path $env:TEMP 'novacube-release-cookies.txt'

if (-not (Test-Path $JarPath) -and -not $SkipBuild) {
    Write-Host 'ABBRUCH: JAR nicht gefunden — Build zuerst ausführen.' -ForegroundColor Red
    exit 1
}

# ── Credentials ────────────────────────────────────────────────────
if (-not $Email) { $Email = Read-Host 'Admin-E-Mail' }
if (-not $Password) { $Password = Read-Host 'Admin-Passwort' }

# Hilfsfunktion: JSON ohne BOM schreiben — curl würde das BOM sonst als
# Teil des Bodies mitschicken und der Server würde das JSON ablehnen.
function Write-JsonFile([string]$Path, [object]$Object) {
    [System.IO.File]::WriteAllText($Path, ($Object | ConvertTo-Json))
}

# ── Build ──────────────────────────────────────────────────────────
if (-not $SkipBuild) {
    Write-Host '[1/5] Build (mvn package)…' -ForegroundColor Cyan
    & $Maven -f (Join-Path $ProjectDir 'pom.xml') -q package
    if ($LASTEXITCODE -ne 0) { Write-Host 'ABBRUCH: Build fehlgeschlagen.' -ForegroundColor Red; exit 1 }
} else {
    Write-Host '[1/5] Build übersprungen (-SkipBuild)' -ForegroundColor DarkGray
}

$sha256 = (Get-FileHash $JarPath -Algorithm SHA256).Hash.ToLower()
$fileSize = (Get-Item $JarPath).Length

# ── Login ──────────────────────────────────────────────────────────
Write-Host '[2/5] Login…' -ForegroundColor Cyan
Remove-Item $CookieJar -ErrorAction SilentlyContinue
$loginBody = Join-Path $env:TEMP 'novacube-release-login.json'
Write-JsonFile $loginBody @{ email = $Email; password = $Password }
curl.exe -s -c $CookieJar -H 'Content-Type: application/json' --data "@$loginBody" "$ApiBase/api/auth/login" | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Host 'ABBRUCH: Login-Request fehlgeschlagen.' -ForegroundColor Red; exit 1 }
if (-not (Test-Path $CookieJar)) { Write-Host 'ABBRUCH: Keine Session-Cookies erhalten (Credentials prüfen).' -ForegroundColor Red; exit 1 }
# CSRF: Die API verifiziert den Origin-Header statt eines Tokens — curl
# schickt gar keinen Origin und ist damit automatisch CSRF-frei (OWASP
# "Verifying Origin Standard Header", siehe utils/auth-cookie.ts).

# ── Änderungs-Check: Hash gegen den Store ──────────────────────────
Write-Host '[3/5] Vergleiche mit neuester Store-Version…' -ForegroundColor Cyan
$detailJson = (curl.exe -s -b $CookieJar "$ApiBase/api/plugins/$Slug") | Out-String
$detail = $detailJson | ConvertFrom-Json
$latestVersion = $detail.package.versions | Select-Object -First 1
if ($latestVersion -and $latestVersion.sha256 -and $latestVersion.sha256.ToLower() -eq $sha256) {
    Write-Host "ABBRUCH: Die gebaute JAR ist byte-identisch mit Store-Version $($latestVersion.version) — keine Änderungen, kein Release nötig." -ForegroundColor Yellow
    exit 0
}

# ── Version bestimmen ──────────────────────────────────────────────
if (-not $Version) {
    $last = if (Test-Path $VersionFile) { (Get-Content $VersionFile -Raw).Trim() } else { '' }
    if (-not $last -and $latestVersion) { $last = $latestVersion.version }
    if (-not $last) { $last = '1.0.0' }
    $parts = $last.Split('.')
    $parts[-1] = [string]([int]$parts[-1] + 1)
    $Version = $parts -join '.'
}
Write-Host "    Neue Version: $Version (JAR: $fileSize Bytes, SHA-256 $sha256)" -ForegroundColor DarkGray

# ── Upload ─────────────────────────────────────────────────────────
Write-Host '[4/5] JAR hochladen…' -ForegroundColor Cyan
$uploadJson = (curl.exe -s -b $CookieJar -F "file=@$JarPath" "$ApiBase/api/uploads") | Out-String
$upload = $uploadJson | ConvertFrom-Json
if (-not $upload -or -not $upload.url) {
    Write-Host "ABBRUCH: Upload fehlgeschlagen: $uploadJson" -ForegroundColor Red
    exit 1
}
$jarUrl = "$ApiBase$($upload.url)"
Write-Host "    $jarUrl" -ForegroundColor DarkGray

# ── Store-Version anlegen ──────────────────────────────────────────
Write-Host '[5/5] Store-Version registrieren…' -ForegroundColor Cyan
$versionBody = Join-Path $env:TEMP 'novacube-release-version.json'
Write-JsonFile $versionBody @{
    version   = $Version
    changelog = $Changelog
    jarUrl    = $jarUrl
    fileSize  = $fileSize
    sha256    = $sha256
}
$versionJson = (curl.exe -s -b $CookieJar -X POST -H 'Content-Type: application/json' --data "@$versionBody" "$ApiBase/api/plugins/$Slug/versions") | Out-String
$versionResult = $versionJson | ConvertFrom-Json
if (-not $versionResult -or -not $versionResult.version) {
    Write-Host "ABBRUCH: Version konnte nicht registriert werden: $versionJson" -ForegroundColor Red
    exit 1
}

Set-Content -Path $VersionFile -Value $Version -Encoding utf8
Remove-Item $CookieJar, $loginBody, $versionBody -ErrorAction SilentlyContinue

Write-Host ''
Write-Host "OK — Store-Version $Version ist live ($jarUrl)." -ForegroundColor Green
Write-Host 'Im Dashboard: Server → Plugins → Installieren (oder reinstallieren), danach MC-Server neu starten.'
