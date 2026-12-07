#!/usr/bin/env bash
# jce python_api — Installer für Dritte (Linux/macOS/Git Bash).
#
#   ./install.sh              # venv + pip install -e .[dev] + Maven-Build von jc und jce
#   ./install.sh --no-maven   # ohne Java-Build (target/classes und ~/.m2 müssen existieren)
#   ./install.sh --no-dev     # nur Runtime-Paket (ohne pytest/pydantic/jpype1)
#
# Voraussetzungen: python3 (>=3.10), java (>=21), maven — außer bei --no-maven.
# Umgebungsvariablen: JC_ROOT (jsonCasted-Repo, Default: Geschwister-Verzeichnis von jce).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JCE_ROOT="$(cd "$HERE/../../../../../../../" && pwd)"   # .../src/de/jare/jsoncasted/python_api/resources/python -> jce root
JC_ROOT="${JC_ROOT:-$(cd "$JCE_ROOT/.." && pwd)/git_jsonCasted}"

SKIP_MAVEN=0
DEV=1
for a in "$@"; do
  case "$a" in
    --no-maven) SKIP_MAVEN=1 ;;
    --no-dev)   DEV=0 ;;
    *) echo "unbekannte Option: $a" >&2; exit 2 ;;
  esac
done

echo "== jce python_api install =="
echo "jce root: $JCE_ROOT"
echo "jc  root: $JC_ROOT"

PYTHON="${PYTHON:-python3}"
command -v "$PYTHON" >/dev/null || { echo "python3 nicht gefunden" >&2; exit 1; }

if [ "$SKIP_MAVEN" -eq 0 ]; then
  command -v java >/dev/null || { echo "java nicht gefunden (JDK >= 21 nötig)" >&2; exit 1; }
  command -v mvn  >/dev/null || { echo "mvn nicht gefunden" >&2; exit 1; }
  echo "-- baue jsonCasted (jc): mvn install -DskipTests"
  (cd "$JC_ROOT" && mvn -q install -DskipTests)
  echo "-- baue jsonCasted_edit (jce): mvn package -DskipTests"
  (cd "$JCE_ROOT" && mvn -q package -DskipTests)
else
  [ -d "$JCE_ROOT/target/classes" ] || { echo "jce target/classes fehlt — ohne --no-maven installieren" >&2; exit 1; }
fi

VENV="$HERE/.venv"
if [ ! -d "$VENV" ]; then
  echo "-- erzeuge venv: $VENV"
  "$PYTHON" -m venv "$VENV"
fi
if [ -x "$VENV/Scripts/python.exe" ]; then PIP_PY="$VENV/Scripts/python.exe"; else PIP_PY="$VENV/bin/python"; fi

if [ "$DEV" -eq 1 ]; then
  echo "-- pip install -e .[dev]"
  (cd "$HERE" && "$PIP_PY" -m pip install -q -e ".[dev]")
else
  echo "-- pip install -e ."
  (cd "$HERE" && "$PIP_PY" -m pip install -q -e ".")
fi

echo
echo "OK. Nächste Schritte:"
echo "  cd $HERE"
echo "  ./run_rest_server.sh <erlaubtes-verzeichnis>     # startet jce REST-Server (Port+Token auf stdout)"
echo "  $PIP_PY -m pytest                                # 37 Tests (nur mit [dev])"
echo "  python-Beispiel siehe README.md (Modus A JPype / Modus B REST)"
