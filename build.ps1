$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem (Join-Path $root '.tools') -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($jdk) { $env:JAVA_HOME = $jdk.FullName; $env:PATH = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:PATH }
$maven = Get-ChildItem (Join-Path $root '.tools') -Directory -Filter 'apache-maven-*' -ErrorAction SilentlyContinue | Select-Object -First 1
$mvn = if ($maven) { Join-Path $maven.FullName 'bin\mvn.cmd' } else { 'mvn' }
Push-Location $root
try { & $mvn "-Dmaven.repo.local=$root\.m2" -B verify; if ($LASTEXITCODE -ne 0) { throw 'Build/tests failed. Review the Maven output.' } } finally { Pop-Location }
