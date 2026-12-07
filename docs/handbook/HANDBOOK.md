# jsonCasted_edit (jce) — Handbook for Standalone Use (without WoodJsonJack)

> **What this book is:** how to run the jsonCasted_edit engine headless — no Swing UI
> (that is WoodJsonJack / `wjj`). Three frontends are covered, all built on the same
> `JsonEditDriver` core:
>
> 1. **In-process Java API** — `de.jare.jsoncasted.server.JsonEditServer`
> 2. **REST server** — `de.jare.jsoncasted.server.rest.RestServer` (localhost HTTP)
> 3. **Python** — `jce_api` (JPype in-process or REST client), `_woodScript` hooks,
>    pydantic→model export
>
> Concepts: [../koncepts/CONCEPT_REST_Python_API.md](../koncepts/CONCEPT_REST_Python_API.md)

---

## 1. Setup

```xml
<dependency>
    <groupId>de.jare.jsoncasted</groupId>
    <artifactId>jsoncasted-edit</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
<!-- plus de.jare.jsoncasted:jsoncasted (jc) — see the jc handbook -->
```

Build: `mvn install` in `git_jsonCasted` (jc), then `mvn package` here (jce).
Java 21. Dependencies: jc + testng (test only) — **no HTTP/JSON/logging libs**.

---

## 2. Frontend 1 — in-process Java API (`server.JsonEditServer`)

`JsonEditServer` implements `JsonEditDriver` (12 session-based operations), with
`allowedRoots` containment and resource `Limits` (system properties
`jsoncasted.maxFileBytes`, `jsoncasted.maxSessions`, `jsoncasted.maxTreeLines`,
`jsoncasted.maxDepth`, `jsoncasted.maxSearchHits`, `jsoncasted.maxDiagnostics`).

```java
import de.jare.jsoncasted.server.JsonEditServer;
import de.jare.jsoncasted.server.JsonEditDriver.*;
import java.nio.file.Path;
import java.util.List;

JsonEditServer server = new JsonEditServer(List.of(Path.of("D:/data"))); // allowed roots; empty = all

// load (optionally with a model description file -> typed validation)
String s = server.load("D:/data/config.json");
// String s2 = server.loadWithModel("D:/data/config.json", "D:/data/config_description.json");

List<SessionInfo> sessions = server.listSessions();
String tree = server.tree(s);                    // id-annotated text tree, bounded by Limits
String sub  = server.tree(s, 42);                // subtree from node id 42
NodeInfo node = server.findByName(s, "name");    // first node with member name "name"
NodeInfo n2   = server.getNode(s, node.id());
SearchResult hits = server.search(s, "alpha");   // content search, capped at maxSearchHits
String validation = server.validate(s);          // EditValidationRunner report (writes nothing)

server.setValue(s, node.id(), "beta");           // executes SetNodeValueCommand (undoable)
String diff = server.diff(s);                    // vs. load/save baseline ("(no changes)" when clean)
server.undo(s);
server.redo(s);
server.save(s);                                  // byte-stable write via EditTreeWriter (containment-checked)
server.close(s);                                 // discards unsaved changes
```

### Errors

All failures are `JsonEditException` with a typed `JsonEditErrorType`:
`INVALID_PARAMS, PARSE_ERROR (carries line/col), LIMIT_EXCEEDED, SESSION_NOT_FOUND,
NODE_NOT_FOUND, SECURITY_ERROR, IO_ERROR, COMMAND_FAILED`.

```java
import de.jare.jsoncasted.server.JsonEditException;
try {
    server.load("D:/outside/evil.json");
} catch (JsonEditException e) {
    if (e.type() == JsonEditErrorType.SECURITY_ERROR) { /* path outside allowedRoots */ }
    if (e.parseError() != null) { /* e.parseError().line()/column() for PARSE_ERROR */ }
}
```

### Lower level: commands + history events

For UI-less tools that still want undo semantics, drive `TreeEditorModel` directly:

```java
import de.jare.jsoncasted.editor.TreeEditorModel;
import de.jare.jsoncasted.editor.command.*;
import de.jare.jsoncasted.editor.core.*;
import de.jare.jsoncasted.editor.events.*;

EditTree tree = JsonTreeConverter.fromJsonFile(new File("D:/data/config.json"));
TreeEditorModel editor = new TreeEditorModel(tree);

editor.addListener(new HistoryListener() {
    public void onAction(HistoryEvent e) {
        System.out.println(e.getChangeType() + " " + e.getCommand().getDescription());
    }
    public void onClear(HistoryEvent e) { }
});

EditNodeAbstract node = /* ...find by name... */;
editor.executeCommand(new SetNodeValueCommand(node, "42"));              // undoable
editor.executeCommand(new CompositeEditCommand("batch", List.of(cmd1, cmd2))); // one undo step
editor.undo();
editor.redo();
```

`HistoryEvent.ChangeType`: `CMD_EXECUTED, CMD_UNDONE, CMD_REDONE, CMD_SKIPPED, HIST_CLEARED`.

---

## 3. Frontend 2 — REST server (`server.rest.RestServer`)

Zero-dependency HTTP frontend (JDK `HttpServer`, virtual threads), bound to **127.0.0.1
only**, bearer token + Host-header allowlist (DNS-rebinding protection).

### 3.1 Start it

```bash
# standalone (prints port + token once)
java -Djsoncasted.rest.token=secret -cp "jce.jar;jc.jar" \
    de.jare.jsoncasted.server.rest.RestServer D:/data
# -> jsoncasted-edit REST server listening on http://127.0.0.1:61369 (token: secret)
```

or embedded:

```java
import de.jare.jsoncasted.server.JsonEditServer;
import de.jare.jsoncasted.server.rest.RestServer;

try (RestServer server = new RestServer(new JsonEditServer(List.of(Path.of("D:/data"))))) {
    server.start();
    System.out.println("http://127.0.0.1:" + server.port() + "  token=" + server.token());
    // ... server runs until stop()
}
```

Token precedence: `-Djsoncasted.rest.token` → env `JSONCASTED_REST_TOKEN` → random per
start (read via `server.token()`).

### 3.2 Endpoints (1:1 `JsonEditDriver`)

```
POST   /sessions                              {"path": "...", "model": "optional descr"} -> 201 SessionInfo
GET    /sessions                              -> 200 [SessionInfo]
DELETE /sessions/{id}                         -> 200 {"closed": id}
GET    /sessions/{id}/tree[?nodeId=]          -> 200 {"session":..., "tree": "..."}
GET    /sessions/{id}/node/{nodeId}           -> 200 {"id","name","value"}
GET    /sessions/{id}/find?name=...           -> 200 NodeInfo
GET    /sessions/{id}/search?q=...            -> 200 {"hits":[...], "scanned":n, "truncated":bool}
POST   /sessions/{id}/validate                -> 200 {"validation": "..."}
POST   /sessions/{id}/edit  {"nodeId":.., "value":..}  -> 200 {"action":"UPDATED", "undoable":true}
POST   /sessions/{id}/undo | /redo            -> 200 {"action":"UNDONE"|"REDONE"}
GET    /sessions/{id}/diff                    -> 200 {"diff": "..."}
POST   /sessions/{id}/save                    -> 200 {"saved": true}
GET    /health                                -> 200 {"status":"ok"}
```

Session ids may contain `#` (duplicate file names become `config.json#2`) — clients must
percent-encode path segments (the Python `RestClient` does this for you).

### 3.3 curl examples

```bash
TOKEN=secret; PORT=61369; H="Authorization: Bearer $TOKEN"

curl -X POST localhost:$PORT/sessions -H "$H" -d '{"path": "D:/data/config.json"}'
# -> {"id":"config.json","name":"config.json","path":"...","nodes":10,"modelLoaded":false}

curl localhost:$PORT/sessions -H "$H"
curl "localhost:$PORT/sessions/config.json/tree" -H "$H"
curl "localhost:$PORT/sessions/config.json/find?name=name" -H "$H"
# -> {"id": 42, "name": "name", "value": "\"alpha\""}
curl -X POST localhost:$PORT/sessions/config.json/edit -H "$H" -d '{"nodeId": 42, "value": "beta"}'
curl localhost:$PORT/sessions/config.json/diff -H "$H"
curl -X POST localhost:$PORT/sessions/config.json/save -H "$H"
curl -X DELETE localhost:$PORT/sessions/config.json -H "$H"
```

### 3.4 Error mapping

`JsonEditErrorType` → HTTP status, uniform JSON body
`{"error": {"type": ..., "message": ..., "line": ..., "col": ...}}` (line/col only for PARSE_ERROR):

| type | status |
|---|---|
| INVALID_PARAMS | 400 |
| SECURITY_ERROR | 403 |
| SESSION_NOT_FOUND / NODE_NOT_FOUND | 404 |
| LIMIT_EXCEEDED | 413 |
| PARSE_ERROR | 422 |
| IO_ERROR / COMMAND_FAILED | 500 |

Auth failures: 401 (missing/wrong bearer token), 403 (Host header not in
`localhost`/`127.0.0.1`/`[::1]`). Unknown route → 404, wrong method → 405.

```bash
curl localhost:$PORT/sessions -H "$H"          # wrong/missing token -> 401
curl -X POST localhost:$PORT/sessions -H "$H" -d '{"path": "C:/Windows/win.ini"}'
# -> 403 {"error":{"type":"SECURITY_ERROR", ...}}   (outside allowedRoots)
```

---

## 4. Frontend 3 — Python (`python_api` resources)

Everything lives in `src/de/jare/jsoncasted/python_api/resources/python/`
(installable package `jce-api`, see its README + `install.sh`).

### 4.1 Install (for third parties)

```bash
cd src/de/jare/jsoncasted/python_api/resources/python
./install.sh                 # venv + pip install -e .[dev] + maven build of jc & jce
./run_rest_server.sh D:/data # start the REST server (port+token on stdout)
```

### 4.2 Modus B — REST client (standard for external/CI)

```python
from jce_api import RestClient
rest = RestClient(port=61369, token="secret")
s = rest.load("D:/data/config.json")
print(rest.tree(s))
node = rest.find_by_name(s, "name")
rest.edit(s, node["id"], "beta")
print(rest.diff(s))
rest.save(s)
rest.close(s)
```

### 4.3 Modus A — JPype in-process (Python hosts the JVM; analog to `pip install bpy`)

```python
import jce_api
jce = jce_api.JceApi.connect(classpath=["jce.jar", "jc.jar"], allowed_roots=["D:/data"])
s = jce.load("D:/data/config.json")
print(jce.tree(s))
node = jce.find_by_name(s, "name")
jce.set_value(s, node["id"], "beta")
jce.save(s)
```

Pin JPype wheel ↔ Python version ↔ jce jar together (like bpy). **Trusted tools only** —
JPype has no sandbox isolation.

### 4.4 `_woodScript` — run Python when the JSON tree changes

Put a hook section into the JSON file (meta key, filtered from the editable tree,
written back on save — never stripped):

```json
{
  "_woodScript": { "scripts": [ { "file": "hooks/normalize.py", "on": ["edit"], "debounceMs": 300, "timeoutMs": 5000 } ] },
  "name": "alpha"
}
```

Wire it up in Java:

```java
import de.jare.jsoncasted.python_api.*;

EditTree tree = JsonTreeConverter.fromJsonFile(new File("D:/data/config.json"));
TreeEditorModel editor = new TreeEditorModel(tree);
try (PythonProcessBridge bridge = new PythonProcessBridge(List.of("python", "-u"))) {
    ScriptHook hook = ScriptHook.attach(editor, bridge, status -> log(status));
    // every committed command now schedules the script (debounced, off the EDT)
}
```

Protocol — JSON-Lines on the subprocess's stdin/stdout (one line per request/response):

```
-> {"id": 1, "type": "onEdit", "script": "hooks/normalize.py", "version": 1,
    "tree": "{...}", "treeView": "Subtree from ... id=42 ..."}   <- treeView carries edit ids
<- {"id": 1, "edits": [{"nodeId": 42, "value": "ALPHA"}], "log": "ok"}
   or {"id": 1, "error": "..."}
```

Guarantees (see `ScriptHook`): trailing debounce per script file (default 300 ms,
max-wait 2 s), execution never on the EDT, reentrancy flag + depth limit 3 (no
feedback loops), script edits applied as **one composite undo step**, subprocess crash
→ restart + timeout, editor never dies. A runnable example is
`resources/python/woodscript_example.py`.

### 4.5 pydantic → model description (NEMF prototype, concept §12)

```python
import jce_model_export as exp
from pydantic import BaseModel

class AppConfig(BaseModel):
    name: str
    count: int

descr = exp.export_description(AppConfig, model_name="PyApp")
exp.write_description(descr, "pyapp_description.json")
# jce side: server.loadWithModel("config.json", "pyapp_description.json")  ->  modelLoaded=true
```

jce consumes the Python-built description exactly like a Java-annotated one and
validates instances against it (`validate`).

---

## 5. Testing

```bash
# Java (TestNG suite, working dir test_assets)
mvn test                                  # e.g. 278 tests: editor core, server, rest, python_api hook

# Python (pytest, self-starting RestServer)
cd src/de/jare/jsoncasted/python_api/resources/python
.venv/bin/python -m pytest                # 42 tests
.venv/bin/python -m pytest --cov=jce_api --cov=jce_model_export --cov-report=term-missing
                                          # coverage: jce_api 99 %, jce_model_export 100 %
```

---

## 6. FAQ / troubleshooting

- **`FileNotFoundException: _____configDesc.json`** when opening a bundle model — the
  description file name in `_woodModel` is resolved relative to the JSON file
  (`WoodElementResolver.findDescriptionFile`); check the path.
- **PARSE_ERROR with line/col** — the jc parser is lenient (unquoted keys OK); truly
  broken input (unterminated) throws with `[line:col]`.
- **403 SECURITY_ERROR** — path outside `allowedRoots`; pass more roots to the
  `JsonEditServer`/`RestServer` constructor.
- **Session id with `#`** (`config.json#2`) — percent-encode in URLs (`%23`).
- **Saved files use wood-JSON** (unquoted member keys) — fine for jc/jce/wjj, but strict
  JSON tools (Python `json.loads`) need a lenient parser (e.g. `json5`).
- **REST only on localhost** — for remote access use an ssh tunnel; do not bind 0.0.0.0.
