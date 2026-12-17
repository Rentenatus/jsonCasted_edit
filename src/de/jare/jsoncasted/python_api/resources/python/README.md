# jce python_api — Python binding to jsonCasted_edit (jce)

Basis: [rest-python-api.md](../../../../../../docs/concepts/rest-python-api.md) (jce develop).
Java side: `de.jare.jsoncasted.server.rest` (REST, phase 1) and `de.jare.jsoncasted.python_api` (script hook, phase 2).

## Installation for third parties

Prerequisites: **Python ≥ 3.10**, **JDK ≥ 21**, **Maven** (only for the Java build).
The jc repo (`git_jsonCasted`) lies as a sibling directory next to the jce repo
(override: `JC_ROOT=...`).

```bash
cd src/de/jare/jsoncasted/python_api/resources/python
./install.sh                 # Linux/macOS/Git Bash: venv + pip install -e .[dev] + mvn build jc & jce
install.bat                  # Windows cmd: same
./install.sh --no-maven      # without the Java build (target/classes + ~/.m2 jar must exist)
./install.sh --no-dev        # runtime only (without pytest/pydantic/jpype1)
```

Afterwards:

```bash
./run_rest_server.sh <allowed-directory>   # starts the jce REST server, port+token on stdout
.venv/bin/python -m pytest                     # 37 tests (only with [dev] installed)
```

Windows: `run_rest_server.bat <directory>` (token via `set JSONCASTED_REST_TOKEN=...`).
The package installs as `jce-api` (py modules `jce_api`, `jce_model_export`,
`jce_model_import`, `woodscript_example`); extras: `pip install -e ".[jpype]"` (mode A), `.[model]` (pydantic export/import), `.[dev]` (tests).

## Files

| File | Purpose |
|---|---|
| `jce_api.py` | client module: mode A `JceApi` (JPype, Python hosts the JVM — analog `pip install bpy`) and mode B `RestClient` (HTTP against `server/rest`, stdlib-only via urllib) |
| `jce_model_export.py` | pydantic → description-JSON exporter (concept §12, Python whitelist build/NEMF prototype) |
| `jce_model_import.py` | description JSON + payload → real pydantic objects (concept §14: Java deserializes/validates, Python builds) |
| `woodscript_example.py` | example `_woodScript` for the JSON-Lines hook (concept §5.3) |

## Mode A — JPype in-process (trusted tools, CLI/DataSci)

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

Version binding like `bpy`: JPype wheel ↔ Python version, jce jar ↔ this module —
all pinned in one lock file. No sandbox isolation (JPype), therefore trusted only.

## Mode B — REST (external/CI clients, standard)

Start jce: `java -cp "jce.jar;jc.jar" de.jare.jsoncasted.server.rest.RestServer D:/data`
(port + token are printed once on stdout; the token can also be set via
`JSONCASTED_REST_TOKEN` or `-Djsoncasted.rest.token=...`).

```python
import jce_api
rest = jce_api.RestClient(port=8791, token="<token>")
s = rest.load("D:/data/config.json")
print(rest.tree(s))
node = rest.find_by_name(s, "name")
rest.edit(s, node["id"], "beta")
rest.save(s)
```

Equivalent with curl:

```bash
curl -X POST localhost:8791/sessions -H "Authorization: Bearer $TOKEN" -d '{"path": "D:/data/config.json"}'
curl localhost:8791/sessions -H "Authorization: Bearer $TOKEN"
curl -X POST localhost:8791/sessions/s1/edit -H "Authorization: Bearer $TOKEN" -d '{"nodeId": 42, "value": "beta"}'
```

Security (concept §3.3): binding only 127.0.0.1, bearer token also locally,
host-header allowlist against DNS rebinding, `allowedRoots` containment server-side.
Remote access only via ssh tunnel.

## `_woodScript` hook (concept §5)

In the JSON file:

```json
"_woodScript": { "scripts": [ { "file": "hooks/woodscript_example.py", "on": ["edit"], "debounceMs": 300, "timeoutMs": 5000 } ] }
```

- Runs debounced (trailing, per file, max-wait 2 s) after committed commands — never on the EDT.
- Protocol: one JSON line per request on stdin, one reply line on stdout
  (`{"id":…,"edits":[{"nodeId":…,"value":…}],"log":…}`); see `woodscript_example.py`.
- Script edits land as one undo transaction (CompositeEditCommand, origin SCRIPT);
  guards: reentrancy flag + depth limit 3 — no endless loop.
- Process boundary = isolation for untrusted scripts; a crash does not kill the editor (restart, timeout).

## Tests (pytest)

Complete Python test suite in `tests/` — starts a real `RestServer`
(ephemeral port, temp allowed-root) and drives the `_woodScript` hook e2e via
JPype (this Python process hosts the JVM) against a real Python subprocess:

```bash
# in the jce repo first: mvn compile && mvn install (jc)   -> target/classes + ~/.m2 jc jar
cd src/de/jare/jsoncasted/python_api/resources/python
python -m pip install -r requirements-dev.txt
python -m pytest            # 37 tests
```

Scope: `test_rest_client.py` (full session flow + error mapping 400/403/404/405/413/422,
duplicate session id with `#` percent-encoded), `test_security.py` (raw socket: host rebinding,
no token, path traversal, header hygiene), `test_rest_limits.py` (session/file limits,
search truncation, parallel edits, undo storm), `test_model_export.py` (pydantic→description
unit + e2e loadWithModel/validate), `test_woodscript_protocol.py` (JSON-Lines subprocess),
`test_hook_e2e.py` (JPype: ScriptHook + PythonProcessBridge + upper_name.py -> edit lands
as one composite undo). Env overrides: `JCE_CLASSES`, `JC_JAR`, `JAVA`.

Note: JPype on Windows occasionally reports "access violation"/"cannot get C stack" at
interpreter exit — happens after the test summary, exit code stays 0.

## Python whitelist build (concept §12, prototype)

`jce_model_export.export_description(PydanticModel, model_name=...)` exports the same
description JSON that jce reads as `_woodModel` — jce stays master/validator, the
Python runtime delivers the model (and optionally compute cores as a subprocess hook).

Conversely, `jce_model_import` (concept §14) builds **real Python objects** from description +
validated payload: `load_description` → `build_classes` (pydantic `create_model`,
cache by description hash) → `deserialize` (`model_validate`) → `serialize`
(`model_dump`). Java stays master for parse/`_woodLink` resolution/validation; the
meta keys (`_woodObjectId`, `_woodLink`, …) stay on the Java side and do not appear as
Python fields. Round-trip: `tests/test_model_import.py`.
