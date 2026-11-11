@echo off
setlocal
set "ROOT=%~dp0"
for /d %%D in ("%ROOT%.tools\jdk-*") do set "JAVA_HOME=%%~fD"
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
if not exist "%ROOT%target\campus-lost-found.jar" call "%ROOT%build.cmd"
if not exist "%ROOT%target\campus-lost-found.jar" exit /b 1
set "SERVER=%~1"
if not defined SERVER set "SERVER=http://localhost:8080"
java -cp "%ROOT%target\campus-lost-found.jar" campus.DesktopApp "%SERVER%"
