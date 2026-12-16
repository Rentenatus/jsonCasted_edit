# jce python_api — Python-Anbindung an jsonCasted_edit (jce)

Basis: [CONCEPT_REST_Python_API.md](../../../../../../docs/concepts/CONCEPT_REST_Python_API.md) (jce develop).
Java-Seite: `de.jare.jsoncasted.server.rest` (REST, Phase 1) und `de.jare.jsoncasted.python_api` (Script-Hook, Phase 2).

## Installation für Dritte

Voraussetzungen: **Python ≥ 3.10**, **JDK ≥ 21**, **Maven** (nur für den Java-Build).
Das jc-Repo (`git_jsonCasted`) liegt als Geschwister-Verzeichnis neben dem jce-Repo
(override: `JC_ROOT=...`).

```bash
cd src/de/jare/jsoncasted/python_api/resources/python
./install.sh                 # Linux/macOS/Git Bash: venv + pip install -e .[dev] + mvn-Build jc & jce
install.bat                  # Windows cmd: dasselbe
./install.sh --no-maven      # ohne Java-Build (target/classes + ~/.m2 jar müssen existieren)
./install.sh --no-dev        # nur Runtime (ohne pytest/pydantic/jpype1)
```

Danach:

```bash
./run_rest_server.sh <erlaubtes-verzeichnis>   # startet den jce REST-Server, Port+Token auf stdout
.venv/bin/python -m pytest                     # 37 Tests (nur mit [dev] installiert)
```

Windows: `run_rest_server.bat <verzeichnis>` (Token via `set JSONCASTED_REST_TOKEN=...`).
Das Paket installiert sich als `jce-api` (py-modules `jce_api`, `jce_model_export`,
`jce_model_import`, `woodscript_example`); Extras: `pip install -e ".[jpype]"` (Modus A), `.[model]` (pydantic-Export/Import), `.[dev]` (Tests).


## Dateien

| Datei | Zweck |
|---|---|
| `jce_api.py` | Client-Modul: Modus A `JceApi` (JPype, Python hostet die JVM — analog `pip install bpy`) und Modus B `RestClient` (HTTP gegen `server/rest`, stdlib-only via urllib) |
| `jce_model_export.py` | pydantic → Description-JSON-Exporter (Konzept §12, Python-Whitelist-Build/NEMF-Prototyp) |
| `jce_model_import.py` | Description-JSON + Payload → echte pydantic-Objekte (Konzept §14: Java deserialisiert/validiert, Python baut) |
| `woodscript_example.py` | Beispiel-`_woodScript` für den JSON-Lines-Hook (Konzept §5.3) |

## Modus A — JPype in-process (trusted Tools, CLI/DataSci)

```python
import jce_api
jce = jce_api.JceApi.connect(classpath=["jsoncasted-edit.jar", "jsoncasted.jar"],
                             allowed_roots=["D:/data"])
s = jce.load("D:/data/config.json")
print(jce.tree(s))
node = jce.find_by_name(s, "name")
jce.set_value(s, node["id"], "beta")
jce.save(s)
```

Versionsbindung wie bei `bpy`: JPype-Wheel ↔ Python-Version, jce-Jar ↔ dieses Modul —
alles in einem Lock-File pinning. Keine Sandbox-Isolation (JPype), daher nur trusted.

## Modus B — REST (externe/CI-Clients, Standard)

jce starten: `java -cp "jce.jar;jc.jar" de.jare.jsoncasted.server.rest.RestServer D:/data`
(Port + Token werden einmalig auf stdout gedruckt; Token auch über
`JSONCASTED_REST_TOKEN` oder `-Djsoncasted.rest.token=...` setzbar).

```python
import jce_api
rest = jce_api.RestClient(port=8791, token="<token>")
s = rest.load("D:/data/config.json")
print(rest.tree(s))
node = rest.find_by_name(s, "name")
rest.edit(s, node["id"], "beta")
rest.save(s)
```

Equivalent mit curl:

```bash
curl -X POST localhost:8791/sessions -H "Authorization: Bearer $TOKEN" -d '{"path": "D:/data/config.json"}'
curl localhost:8791/sessions -H "Authorization: Bearer $TOKEN"
curl -X POST localhost:8791/sessions/s1/edit -H "Authorization: Bearer $TOKEN" -d '{"nodeId": 42, "value": "beta"}'
```

Sicherheit (Konzept §3.3): Bindung nur 127.0.0.1, Bearer-Token auch lokal,
Host-Header-Allowlist gegen DNS-Rebinding, `allowedRoots`-Containment serverseitig.
Remote-Zugriff nur über ssh-Tunnel.

## `_woodScript`-Hook (Konzept §5)

In der JSON-Datei:

```json
"_woodScript": { "scripts": [ { "file": "hooks/woodscript_example.py", "on": ["edit"], "debounceMs": 300, "timeoutMs": 5000 } ] }
```

- Läuft debounced (trailing, pro Datei, max-wait 2 s) nach committeten Commands — nie auf dem EDT.
- Protokoll: eine JSON-Zeile je Request auf stdin, eine Antwort-Zeile auf stdout
  (`{"id":…,"edits":[{"nodeId":…,"value":…}],"log":…}`); siehe `woodscript_example.py`.
- Skript-Edits landen als eine Undo-Transaktion (CompositeEditCommand, origin SCRIPT);
  Guards: Reentrancy-Flag + Depth-Limit 3 — kein Endlos-Loop.
- Prozessgrenze = Isolation für untrusted Skripte; Crash killt den Editor nicht (Restart, Timeout).

## Tests (pytest)

Komplette Python-Testsuite in `tests/` — startet selbst einen echten `RestServer`
(ephemeraler Port, temp allowed-root) und fährt den `_woodScript`-Hook e2e per
JPype (dieser Python-Prozess hostet die JVM) gegen einen echten Python-Subprozess:

```bash
# im jce-Repo zuerst: mvn compile && mvn install (jc)   -> target/classes + ~/.m2 jc jar
cd src/de/jare/jsoncasted/python_api/resources/python
python -m pip install -r requirements-dev.txt
python -m pytest            # 37 Tests
```

Umfang: `test_rest_client.py` (voller Session-Flow + Error-Mapping 400/403/404/405/413/422,
Duplikat-Session-Id mit `#` percent-encoded), `test_security.py` (Raw-Socket: Host-Rebinding,
kein Token, Path-Traversal, Header-Hygiene), `test_rest_limits.py` (Session-/Datei-Limits,
Search-Truncation, parallele Edits, Undo-Sturm), `test_model_export.py` (pydantic→Description
unit + e2e loadWithModel/validate), `test_woodscript_protocol.py` (JSON-Lines-Subprozess),
`test_hook_e2e.py` (JPype: ScriptHook + PythonProcessBridge + upper_name.py -> Edit landet
als eine Composite-Undo). Env-Overrides: `JCE_CLASSES`, `JC_JAR`, `JAVA`.

Hinweis: JPype meldet beim Interpreter-Exit auf Windows gelegentlich
"access violation"/"cannot get C stack" — passiert nach dem Test-Summary, Exit-Code bleibt 0.

## Python-Whitelist-Build (Konzept §12, Prototyp)

`jce_model_export.export_description(PydanticModel, model_name=...)` exportiert dieselbe
Description-JSON, die jce als `_woodModel` liest — jce bleibt Master/Validator, die
Python-Runtime liefert das Modell (und optional Rechenkerne als Subprozess-Hook).

Umgekehrt baut `jce_model_import` (Konzept §14) aus Description + validiertem Payload
**echte Python-Objekte**: `load_description` → `build_classes` (pydantic `create_model`,
Cache nach Description-Hash) → `deserialize` (`model_validate`) → `serialize`
(`model_dump`). Java bleibt Master für Parse/`_woodLink`-Auflösung/Validierung; die
Meta-Keys (`_woodObjectId`, `_woodLink`, …) bleiben Java-seitig und tauchen nicht als
Python-Felder auf. Round-trip: `tests/test_model_import.py`.
