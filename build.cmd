@echo off
setlocal
set "ROOT=%~dp0"
for /d %%D in ("%ROOT%.tools\jdk-*") do set "JAVA_HOME=%%~fD"
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
set "MAVEN=mvn.cmd"
for /d %%D in ("%ROOT%.tools\apache-maven-*") do set "MAVEN=%%~fD\bin\mvn.cmd"
pushd "%ROOT%"
call "%MAVEN%" -B -ntp "-Dmaven.repo.local=%ROOT%.m2" verify
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
