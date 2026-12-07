@echo off
rem Startet den jce REST-Server (de.jare.jsoncasted.server.rest.RestServer).
rem   run_rest_server.bat <erlaubtes-root-verzeichnis> [weitere roots...]
rem Token vorgeben: set JSONCASTED_REST_TOKEN=... før dem Start.
setlocal
set "HERE=%~dp0"
set "HERE=%HERE:~0,-1%"
for /f "delims=" %%i in ('powershell -NoProfile -Command "(Resolve-Path '%HERE%\..\..\..\..\..\..\..').Path"') do set "JCE_ROOT=%%i"
if "%JCE_ROOT%"=="" set "JCE_ROOT=%HERE%\..\..\..\..\..\..\.."

set "JCE_CP=%JCE_ROOT%\target\classes"
for %%j in ("%JCE_ROOT%\target\jsoncasted-edit-*.jar") do set "JCE_CP=%%j"

set "JC_JAR=%JC_JAR%"
if "%JC_JAR%"=="" (
  for /f "delims=" %%j in ('dir /b "%USERPROFILE%\.m2\repository\de\jare\jsoncasted\jsoncasted\*\jsoncasted-*.jar" 2^>nul ^| findstr /V sources') do set "JC_JAR=%%j"
)
if "%JC_JAR%"=="" ( echo jc jar nicht in %%USERPROFILE%%\.m2 gefunden — JC_JAR setzen oder install.bat laufen lassen & exit /b 1 )

set "TOKEN_ARG="
if not "%JSONCASTED_REST_TOKEN%"=="" set "TOKEN_ARG=-Djsoncasted.rest.token=%JSONCASTED_REST_TOKEN%"

java %TOKEN_ARG% -cp "%JCE_CP%;%JC_JAR%" de.jare.jsoncasted.server.rest.RestServer %*
endlocal
