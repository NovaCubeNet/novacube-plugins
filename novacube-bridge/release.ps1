# NovaCube-Bridge Release-Helfer
#
# Der produktive Release läuft über GitHub Actions:
#   .github/workflows/release.yml
#
# Der Workflow baut die Bridge mit JDK 21/Maven, legt bridge.jar, eine
# versionierte JAR-Kopie, version.txt (Build-Version, POM-Version, SHA-256,
# Dateigröße) und icon.svg im Dashboard-Repo unter
#   public/downloads/plugins/novacube-bridge/
# ab und merged den Release-PR automatisch. Vercel veröffentlicht die
# Artefakte anschließend unter:
#   https://www.novacube.net/downloads/plugins/novacube-bridge/
#
# Die API liest version.txt und registriert die Store-Version automatisch —
# ein manueller Upload über /api/uploads ist nicht mehr nötig.
#
# Aufruf:
#   powershell -File release.ps1                 # neuesten main-Stand releasen
#   powershell -File release.ps1 -LocalBuild     # zusätzlich lokal bauen
#   powershell -File release.ps1 -SkipPush       # nur lokalen Build prüfen
param(
    [switch]$LocalBuild,
    [switch]$SkipPush
)

$ErrorActionPreference = 'Stop'

if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot' }
$Maven = 'C:\Users\TimTi\tools\apache-maven-3.9.9\bin\mvn.cmd'
$ProjectDir = $PSScriptRoot
$RepoDir = Split-Path -Parent $ProjectDir
$JarPath = Join-Path $ProjectDir 'target\novacube-bridge-1.0.0.jar'

if ($LocalBuild -or $SkipPush) {
    Write-Host '[1/3] Lokaler Build (mvn package)…' -ForegroundColor Cyan
    & $Maven -f (Join-Path $ProjectDir 'pom.xml') -q package
    if ($LASTEXITCODE -ne 0) { Write-Host 'ABBRUCH: Build fehlgeschlagen.' -ForegroundColor Red; exit 1 }
    $sha256 = (Get-FileHash $JarPath -Algorithm SHA256).Hash.ToLower()
    $fileSize = (Get-Item $JarPath).Length
    Write-Host "    JAR: $fileSize Bytes, SHA-256 $sha256" -ForegroundColor DarkGray
}

if ($SkipPush) {
    Write-Host 'Lokaler Build OK. Push übersprungen (-SkipPush).' -ForegroundColor Green
    exit 0
}

Write-Host '[2/3] Änderungen nach origin/main pushen…' -ForegroundColor Cyan
git -C $RepoDir add -A
if ($LASTEXITCODE -ne 0) { exit 1 }
git -C $RepoDir diff --cached --quiet
if ($LASTEXITCODE -eq 0) {
    Write-Host '    Keine neuen Änderungen — der letzte Push-Workflow bleibt maßgeblich.' -ForegroundColor DarkGray
} else {
    git -C $RepoDir commit -m 'release: NovaCube Bridge'
    if ($LASTEXITCODE -ne 0) { exit 1 }
}
git -C $RepoDir push origin main
if ($LASTEXITCODE -ne 0) { Write-Host 'ABBRUCH: Push fehlgeschlagen.' -ForegroundColor Red; exit 1 }

Write-Host '[3/3] Release-Workflow wird durch den Push ausgelöst.' -ForegroundColor Cyan
Write-Host 'Status: https://github.com/NovaCubeNet/novacube-plugins/actions' -ForegroundColor DarkGray
Write-Host 'Artefakte: https://www.novacube.net/downloads/plugins/novacube-bridge/' -ForegroundColor Green
