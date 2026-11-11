param([switch]$Demo, [switch]$BootstrapAdmin)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem (Join-Path $root '.tools') -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
$java = if ($jdk) { Join-Path $jdk.FullName 'bin\java.exe' } else { 'java' }
if (!(Test-Path (Join-Path $root 'target\campus-lost-found.jar'))) { & (Join-Path $root 'build.ps1') }
if ($Demo) { $env:APP_MODE = 'demo'; $env:APP_URL = 'http://localhost:8080' }
if ($BootstrapAdmin) {
  $env:ADMIN_EMAIL = Read-Host 'Administrator email'
  $secret = Read-Host 'New administrator password (10-128 characters)' -AsSecureString
  $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
  try { $env:ADMIN_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}
Push-Location $root
try { & $java --add-modules jdk.httpserver -jar (Join-Path $root 'target\campus-lost-found.jar') } finally { Pop-Location; if ($BootstrapAdmin) { Remove-Item Env:ADMIN_PASSWORD -ErrorAction SilentlyContinue } }
