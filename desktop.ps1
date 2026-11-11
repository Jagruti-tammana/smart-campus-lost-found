param([string]$ServerUrl = 'http://localhost:8080')
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem (Join-Path $root '.tools') -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
$java = if ($jdk) { Join-Path $jdk.FullName 'bin\java.exe' } else { 'java' }
if (!(Test-Path (Join-Path $root 'target\campus-lost-found.jar'))) { & (Join-Path $root 'build.ps1') }
& $java -cp (Join-Path $root 'target\campus-lost-found.jar') campus.DesktopApp $ServerUrl
