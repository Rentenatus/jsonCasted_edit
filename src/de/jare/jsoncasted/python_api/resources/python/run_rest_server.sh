#!/usr/bin/env bash
# Startet den jce REST-Server (de.jare.jsoncasted.server.rest.RestServer).
#
#   ./run_rest_server.sh <erlaubtes-root-verzeichnis> [weitere roots...]
#
# Port + Token erscheinen auf stdout. Token vorgeben: JSONCASTED_REST_TOKEN=... ./run_rest_server.sh ...
# Classpath: jce jar (target/*.jar) oder target/classes + jc jar aus ~/.m2.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JCE_ROOT="$(cd "$HERE/../../../../../../../" && pwd)"

if ls "$JCE_ROOT"/target/jsoncasted-edit-*.jar >/dev/null 2>&1; then
  JCE_CP="$(ls "$JCE_ROOT"/target/jsoncasted-edit-*.jar | head -1)"
else
  JCE_CP="$JCE_ROOT/target/classes"
fi

JC_JAR="${JC_JAR:-$(ls "$HOME"/.m2/repository/de/jare/jsoncasted/jsoncasted/*/jsoncasted-*.jar 2>/dev/null | grep -v sources | head -1)}"
[ -n "$JC_JAR" ] || { echo "jc jar nicht in ~/.m2 gefunden — JC_JAR setzen oder install.sh laufen lassen" >&2; exit 1; }

exec java ${JSONCASTED_REST_TOKEN:+-Djsoncasted.rest.token="$JSONCASTED_REST_TOKEN"} \
  -cp "$JCE_CP:$JC_JAR" de.jare.jsoncasted.server.rest.RestServer "$@"
