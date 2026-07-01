# sync-platform Windows installer build script
# Run in PowerShell: .\build-win.ps1
# Prerequisites: Node.js, Java 17 (Corretto), Maven

$ErrorActionPreference = "Stop"
$ROOT = Split-Path -Parent $PSScriptRoot

Write-Host "=== 1. Build frontend ===" -ForegroundColor Cyan
Push-Location "$ROOT\sync-frontend"
npm run build
if ($LASTEXITCODE -ne 0) { throw "Frontend build failed" }
Pop-Location

Write-Host "=== 2. Build backend (Maven) ===" -ForegroundColor Cyan
Push-Location "$ROOT"
mvn clean package -pl sync-api -am -DskipTests
if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }
Pop-Location

Write-Host "=== 3. Extract backend for deployment ===" -ForegroundColor Cyan
$JAR = "$ROOT\sync-api\target\sync-api-1.0.0-SNAPSHOT.jar"
$EXTRACT = "$PSScriptRoot\build-resources\backend"
Remove-Item -Recurse -Force $EXTRACT -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$EXTRACT\BOOT-INF" | Out-Null
Push-Location $EXTRACT
jar xf $JAR BOOT-INF/classes BOOT-INF/lib
Pop-Location

Write-Host "=== 4. Generate Windows JRE (jlink) ===" -ForegroundColor Cyan
$JAVA_HOME = $env:JAVA_HOME
if (-not $JAVA_HOME) { $JAVA_HOME = "C:\Program Files\Amazon Corretto\jdk17" }
$JRE_OUT = "$ROOT\jre-minimal"
Remove-Item -Recurse -Force $JRE_OUT -ErrorAction SilentlyContinue
& "$JAVA_HOME\bin\jlink" `
  --add-modules java.base,java.compiler,java.desktop,java.instrument,java.management,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql.rowset,jdk.jfr,jdk.net,jdk.unsupported `
  --strip-debug --no-man-pages --no-header-files --compress=2 `
  --output $JRE_OUT
if ($LASTEXITCODE -ne 0) { throw "jlink failed" }

Write-Host "=== 5. Copy frontend dist ===" -ForegroundColor Cyan
$FRONTEND_OUT = "$PSScriptRoot\build-resources\frontend"
Remove-Item -Recurse -Force $FRONTEND_OUT -ErrorAction SilentlyContinue
Copy-Item -Recurse "$ROOT\sync-frontend\dist" $FRONTEND_OUT

Write-Host "=== 6. Build Windows installer ===" -ForegroundColor Cyan
Push-Location $PSScriptRoot
npm run build:win
Pop-Location

Write-Host "=== Done! Check sync-desktop\release\ ===" -ForegroundColor Green
