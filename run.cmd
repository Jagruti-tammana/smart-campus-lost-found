@echo off
setlocal
set "ROOT=%~dp0"
for /d %%D in ("%ROOT%.tools\jdk-*") do set "JAVA_HOME=%%~fD"
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"
if not exist "%ROOT%target\campus-lost-found.jar" call "%ROOT%build.cmd"
if not exist "%ROOT%target\campus-lost-found.jar" exit /b 1
pushd "%ROOT%"
if /I "%~1"=="demo" (
 java --add-modules jdk.httpserver -cp "%ROOT%target\campus-lost-found.jar" campus.LocalDemo %2
) else (
 java --add-modules jdk.httpserver -jar "%ROOT%target\campus-lost-found.jar"
)
popd
