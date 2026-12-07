@echo off
rem jce python_api — Installer für Dritte (Windows cmd).
rem   install.bat              venv + pip install -e .[dev] + Maven-Build von jc und jce
rem   install.bat --no-maven   ohne Java-Build (target\classes und ~/.m2 müssen existieren)
rem   install.bat --no-dev     nur Runtime-Paket
rem Umgebungsvariablen: JC_ROOT (jsonCasted-Repo), PYTHON (python.exe)
setlocal
set "HERE=%~dp0"
set "HERE=%HERE:~0,-1%"
for /f "delims=" %%i in ('powershell -NoProfile -Command "(Resolve-Path '%HERE%\..\..\..\..\..\..\..').Path"') do set "JCE_ROOT=%%i"
if "%JC_ROOT%"=="" set "JC_ROOT=%JCE_ROOT%"
if "%JC_ROOT%"=="" set "JC_ROOT=%HERE%\..\..\..\..\..\..\.."
set "JC_ROOT=%JC_ROOT%\..\git_jsonCasted"
if not "%JC_ROOT_OVERRIDE%"=="" set "JC_ROOT=%JC_ROOT_OVERRIDE%"

set "SKIP_MAVEN=0"
set "DEV=1"
:parse
if "%~1"=="" goto done
if "%~1"=="--no-maven" set "SKIP_MAVEN=1"
if "%~1"=="--no-dev" set "DEV=0"
shift
goto parse
:done

if "%PYTHON%"=="" set "PYTHON=python"
echo == jce python_api install ==
echo jce root: %JCE_ROOT%
echo jc  root: %JC_ROOT%

if "%SKIP_MAVEN%"=="0" (
  echo -- baue jsonCasted (jc): mvn install -DskipTests
  pushd "%JC_ROOT%" && mvn -q install -DskipTests && popd || exit /b 1
  echo -- baue jsonCasted_edit (jce): mvn package -DskipTests
  pushd "%JCE_ROOT%" && mvn -q package -DskipTests && popd || exit /b 1
) else (
  if not exist "%JCE_ROOT%\target\classes" ( echo jce target\classes fehlt — ohne --no-maven installieren & exit /b 1 )
)

set "VENV=%HERE%\.venv"
if not exist "%VENV%" (
  echo -- erzeuge venv: %VENV%
  "%PYTHON%" -m venv "%VENV%" || exit /b 1
)
set "PIP_PY=%VENV%\Scripts\python.exe"

if "%DEV%"=="1" (
  echo -- pip install -e .[dev]
  pushd "%HERE%" && "%PIP_PY%" -m pip install -q -e ".[dev]" && popd || exit /b 1
) else (
  echo -- pip install -e .
  pushd "%HERE%" && "%PIP_PY%" -m pip install -q -e "." && popd || exit /b 1
)

echo.
echo OK. Naechste Schritte:
echo   cd %HERE%
echo   run_rest_server.bat ^<erlaubtes-verzeichnis^>     ^(startet jce REST-Server^)
echo   %PIP_PY% -m pytest                                ^(37 Tests, nur mit [dev]^)
echo   python-Beispiel siehe README.md
endlocal
