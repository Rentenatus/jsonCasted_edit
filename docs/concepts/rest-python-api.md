# Concept: REST and Python API for jsonCasted_edit (jce) — `server/rest`, `python_api`, `_woodScript` hook

**Status:** concept (approved direction) — **implemented and merged to develop**: §3 REST (`feature/rest-server`, commit `798c82a`), §5 `_woodScript` hook (`feature/woodscript-hook`), §4/§12 clients + pydantic export/import (`feature/python-api`, merge `1b3f264`, §14 `jce_model_import` with Java-fixture round-trip, Python coverage 100 %). Current state verified in `docs/working/analysis-rest-python-linking.md`. Suites green: jc 257 / jce 287 / wjj 309.
**Basis:** `de.jare.jsoncasted.server.JsonEditServer` (existing in-process API), research 2026-12-07 (4 agents: code architecture, REST options, Python bridge, hook design) + the Blender `bpy` pattern as a taste pattern
**Cross-references:** [on-the-fly-parser.md](on-the-fly-parser.md) (jce), jc `docs/json-casted.md`, wjj `docs/concepts/model-view.md` (meta-key pattern `_woodModel`), wjj `docs/concepts/object-pane-wood-links.md` §11.5 (overlay/hook pattern)

---

## 1. Starting point (current state, verified in code)

- **`server/` package** (`jce/src/de/jare/jsoncasted/server/`): `JsonEditDriver` (interface, `JsonEditDriver.java:23-134`) with 12 session-based operations — `load`, `loadWithModel`, `listSessions`, `tree(session[, nodeId])`, `getNode`, `findByName`, `search`, `validate`, `setValue`, `undo`, `redo`, `diff`, `save`, `close` — plus records `SessionInfo/NodeInfo/SearchHit/SearchResult/Limits` (Limits from system properties `jsoncasted.maxFileBytes` etc., `JsonEditDriver.java:56-80`).
- **`JsonEditServer`** (`JsonEditServer.java:57-470`): implements the driver purely **in-process** — all public methods `synchronized` (javadoc `:44-46`: "serialized by the caller (MCP layer)"), no HTTP, no own thread pool. Sessions in `LinkedHashMap` (`:59`), file I/O via `java.nio.file` with `allowedRoots` containment (`checkContainment :433`) and `Limits`. Error model: `JsonEditException(type, message, ParseErrorInfo)` with `JsonEditErrorType` {INVALID_PARAMS, PARSE_ERROR, LIMIT_EXCEEDED, SESSION_NOT_FOUND, NODE_NOT_FOUND, SECURITY_ERROR, IO_ERROR, COMMAND_FAILED} (`JsonEditErrorType.java:13-21`).
- **Edit engine** (`editor/`): commands with undo/redo (`editor/command/EditCommand.java:19-100`, `AbstractEditCommand`), events (`editor/events/`): the only concrete event `HistoryEvent` with `ChangeType {CMD_EXECUTED, CMD_UNDONE, CMD_REDONE, CMD_SKIPPED, HIST_CLEARED}` (`HistoryEvent.java:30-55`), dispatch via `EventBus` (orator-based, level-prioritized). Fired from `HistoryManager.fireHistoryEvent` (`HistoryManager.java:307-320`) after every command execution/undo/redo. Registrable via `TreeEditorAbstract.addListener(HistoryListener)` (`TreeEditorAbstract.java:66-86`). Precedent listener: `ChangeRecorder` (`events/ChangeRecorder.java:57`, ring buffer of JSON-serializable ChangeRecords).
- **JSON serialization:** `EditTreeWriter.toJsonString(EditTree)` (`EditTreeWriter.java:47`) writes incl. meta keys `_woodModel`/`_woodProviders`/`_woodDefinitions` (`writeWoodModel:91`, `writeWoodProviders:153`, `writeWoodDefinitions:211`). No public subtree export — workaround `new EditTree(subtreeRoot)` + `toJsonString`.
- **Meta-key mechanism** (distributed over jc + jce): constant in jc `JsonTerms` (`_woodModel` at `JsonTerms.java:62`), import filter `JsonTreeConverter.isMetadataKey` (`JsonTreeConverter.java:458-475`), tree side `EditTree.setJsonModelDescriptor:1278` / `getDescriptionFilePath:1106`.
- **Dependencies:** jce pom = only `jsoncasted:0.1.0-SNAPSHOT` + testng (test). **No HTTP server, no JSON lib, no logging lib** (own parser `de.jare.jsoncasted.io.JsonParser`, own `de.jare.debug.JsonDebugLevel`). Java release 21.

## 2. Architecture overview

```
┌──────────────────────── jce (Java) ─────────────────────────┐
│  server/JsonEditServer  (in-process, synchronized, sessions) │
│     ▲                    ▲                                   │
│     │ REST (outside)     │ script hook (inside)             │
│  server/rest/          python_api/ScriptHook                │
│  jdk.httpserver         HistoryListener → Python subprocess  │
│  127.0.0.1 + token       (JSON-Lines stdin/stdout)           │
└──────────────────────────────────────────────────────────────┘
        ▲                                   ▲
   REST clients                        _woodScript scripts
   (curl, browser, requests, CI)       (subprocess, untrusted-safe)
        ▲
   python_api/jce_api (JPype: Python hosts the JVM, calls jce directly)
```

**Principle (adopted from the `server/` design):** `server/` stays frontend-agnostic (no HTTP/Python import); `rest` and `python_api` are pure transport/trigger adapters on `JsonEditDriver`.

## 3. `server/rest` — HTTP API for external clients

### 3.1 Transport choice (research 2026)

| Criterion | `com.sun.net.httpserver` (JDK) | Javalin 7 | Spring Boot | Micronaut 4 |
|---|---|---|---|---|
| Startup | ~0.2–0.4 s | ~0.5–1 s | 1.9–4 s | ~0.5–0.7 s |
| RAM idle | ~30–50 MB | ~50–160 MB | ~120–400 MB | ~30–60 MB |
| Extra deps | **0** | 1 artifact + Jetty | starter-web (Tomcat, Jackson, …) | moderate |
| JSON | own parser (JDK JSON only from JDK 28, JEP 540) | Jackson pluggable | built in | built in |
| Testability | handler directly unit-testable | `javalin-testtools` (without port) | `@SpringBootTest` | `@MicronautTest` |

**Recommendation: JDK `HttpServer`** — jce deliberately has no third-party libs; 12 endpoints justify no framework. Executor: `newVirtualThreadPerTaskExecutor()` (from JDK 21). Fallback Javalin 7 if comfort (routing, before-handlers) outweighs later.

### 3.2 Endpoints (1:1 `JsonEditDriver`)

```
POST   /sessions                 {"path": "...", "model": "optional descr"}  → SessionInfo
GET    /sessions                 → SessionInfo[]
GET    /sessions/{id}/tree[?nodeId=&maxDepth=]   → JSON tree (bounded, like renderTree JsonEditServer.java:219-262)
GET    /sessions/{id}/node/{nodeId}              → NodeInfo
GET    /sessions/{id}/search?q=...               → SearchResult
POST   /sessions/{id}/validate                   → ValidationReport
POST   /sessions/{id}/edit       {"nodeId":…, "value":…}  → CommandResult (SetNodeValueCommand, JsonEditServer.java:373-388)
POST   /sessions/{id}/undo | /redo               → HistoryEvent
GET    /sessions/{id}/diff                       → DiffPreview (preview only, :455-470)
POST   /sessions/{id}/save                       → {"saved": true, "bytes": n}
DELETE /sessions/{id}                            → close
```

Errors: `JsonEditException` → HTTP status from `JsonEditErrorType` (INVALID_PARAMS→400, SECURITY_ERROR→403, *_NOT_FOUND→404, LIMIT_EXCEEDED→413, PARSE_ERROR→422 with line/col, COMMAND_FAILED→500) + JSON body `{"error": {"type": …, "message": …, "line": …, "col": …}}`.

**Example:**

```
curl -X POST localhost:8791/sessions -H "Authorization: Bearer $TOKEN" \
     -d '{"path": "D:/data/config.json"}'
→ {"id": "s1", "path": "...", "nodes": 1234}

curl localhost:8791/sessions/s1/tree?nodeId=42 -H "Authorization: Bearer $TOKEN"
→ {"id": 42, "name": "server", "children": […]}      (bounded via Limits/maxDepth)

curl -X POST localhost:8791/sessions/s1/edit -H "Authorization: Bearer $TOKEN" \
     -d '{"nodeId": 42, "value": "8080"}'
→ {"action": "UPDATED", "updatedNodes": 1, "undoable": true}
```

### 3.3 Security baseline (localhost tool, research 2026)

- Binding explicitly `127.0.0.1` (`HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)` — ephemeral port, port is logged/read).
- **Bearer token also locally** (randomly generated, new per start, via env/arg — never in code).
- **Host-header allowlist** against DNS rebinding (CVE-2025-24010 class, Vite Jan 2025); additionally `Origin` check for browser-reachable UI.
- No cookie sessions → no CSRF. `allowedRoots` containment from `JsonEditServer.checkContainment :433` stays active (path manipulation).
- TLS omitted (localhost only); those who want remote use ssh tunnels.

### 3.4 Package

```
de/jare/jsoncasted/server/rest/
├── RestServer.java        (jdk.httpserver, executor, lifecycle start/stop, port discovery)
├── RestRoutes.java        (routing table → JsonEditDriver, request/response mapping)
├── RestAuth.java          (Bearer token + host allowlist, filter before every handler)
└── RestErrorMapper.java   (JsonEditErrorType → HTTP status + JSON body)
```

## 4. `python_api` — Python calls jce

Two modes (Blender precedent: embedded vs standalone `pip install bpy` — offer both, clearly separated):

### 4.1 Mode A: JPype client (`jce_api`) — "Python hosts the JVM" (analogous to the bpy wheel)

- External Python installs `jce_api` (package as a resource under `python_api/resources/python/jce_api.py` or its own PyPI) and does:

```python
import jce_api
jce = jce_api.connect(classpath=["jce.jar", "jc.jar"])   # jpype.startJVM(...)
s = jce.load("D:/data/config.json")
tree = jce.tree(s)
jce.set_value(s, node_id=42, value="8080")
jce.undo(s)
jce.save(s)
```

- **Caveats (adopted from bpy/JPype):** version binding — JPype wheel per Python version, jce version pinned (like bpy 4.x ↔ Python 3.11); heed JVM shutdown semantics (JPype "requests" shutdown, exit hooks); GIL serializes; **no sandbox isolation** → only for trusted Python tools (CLI, DataSci).
- JPype 1.7.1 (May 2026) actively maintained; numpy/array transfer optimized.

### 4.2 Mode B: Python as REST client

No JPype needed — `requests` against `server/rest` (localhost). Standard for external/CI clients.

### 4.3 Mode C (trusted only): embedded — GraalPy/jep in-process

Only when scripts are trusted and latency-critical: GraalPy (GraalVM, sandbox policies TRUSTED…UNTRUSTED, host-access allowlist) or jep (JNI/CPython). **Not for untrusted user scripts.** Jython not in 2026 (2.7 only, dead).

## 5. Script hook: "run script on JsonTree change" (`_woodScript`)

### 5.1 Meta key (analogous to `_woodModel`, distributed over jc + jce)

- Constant in jc: `JsonTerms.TERM_WOOD_SCRIPT = "_woodScript"` (next to `TERM_WOOD_MODEL`, `JsonTerms.java:62`).
- Import filter: include in `JsonTreeConverter.isMetadataKey` (`JsonTreeConverter.java:463`); jc analogon `JsonObjectConverter.java:232`.
- Tree side: field + getter/setter on `EditTree` next to `setJsonModelDescriptor:1278`.
- Writer: `EditTreeWriter` next to `writeWoodModel:91`.
- Format in the JSON:

```json
"_woodScript": {
  "file": "config.validate.py",
  "version": 1,
  "enabled": true,
  "on": ["change", "save"],
  "debounceMs": 300,
  "timeoutMs": 2000
}
```

### 5.2 Hook point and flow

Hook on **committed commands**, not raw edits (Blender/VBA precedent `Application.EnableEvents`): `HistoryListener` on `CMD_EXECUTED` (optional `CMD_UNDONE/CMD_REDONE`), registered via `TreeEditorAbstract.addListener` — covers undo/redo automatically, every change is an undoable unit.

```
user edit → Command.execute → HistoryManager.fireHistoryEvent(CMD_EXECUTED)   [EDT, notification only]
  → ScriptHook.onCommandCommitted(ev):
       guards: reentrancy flag + depth<MAX(3) + origin tag
       coalescing: pending[path] = ev (latest wins) + javax.swing.Timer (trailing, 300 ms) + max-wait 2 s
  → timer fire (EDT): only submit to ExecutorService                      [EDT never blocked]
  → PythonProcessBridge.send({"event":"treeChanged","path":…,"txId":…})  [JSON line via stdin]
  → reply JSON line via stdout → invokeLater → status badge/log
  → script changes on the tree: only via commands with origin=SCRIPT, bundled as one undo transaction
```

### 5.3 Execution: persistent subprocess (JSON lines)

- `ProcessBuilder(python, "-u", script)`, protocol: one JSON line per event on stdin, one reply line on stdout (MCP-stdio-/Bazel pattern — established, debuggable, script standalone-testable).
- Worker pool 2–4 processes, heartbeat, timeout (`timeoutMs`), crash → restart. **Process boundary = isolation for untrusted scripts** (Blender hosts embedded; we prefer subprocess for user scripts).
- One-shot alternative (analogous to `blender -b -P script.py`): `java -cp … ScriptRunner script.py --json '<event>'`.

### 5.4 Guards (triple, never only one)

1. **Reentrancy flag** (`AtomicBoolean inHook`) — symmetric to VBA `EnableEvents=False…True`, but as a flag (not a global switch).
2. **Depth limit** (`MAX_DEPTH=3`) — script triggers script triggers script → drop + log.
3. **Origin tagging** — events with `origin=SCRIPT` are counted, not suppressed; script edits land as a visible, bundled undo transaction (`CompoundEdit`), marked `origin=SCRIPT` in the undo menu.

### 5.5 Error handling

`catch (Throwable)` around the execution; errors → status in the editor + log, hook disabled for this script; the editor never hangs. `enabled:false` in `_woodScript` disables without deleting the file; `version` allows schema migration (on change: script disabled + message).

### 5.6 Package

```
de/jare/jsoncasted/python_api/
├── ScriptHook.java            (implements HistoryListener; guards, coalescing, debounce timer)
├── PythonProcessBridge.java   (ProcessBuilder, JSON-Lines stdin/stdout, pool, heartbeat, timeout, restart)
├── PythonScript.java          (record: file, version, enabled, on[], debounceMs, timeoutMs)
├── PythonScriptException.java
└── resources/python/jce_api.py  (JPype client package, mode 4.1)
```

## 6. Blender comparison (taste pattern, research 2026-12-07)

| Blender | jce equivalent |
|---|---|
| CPython embedded in C++ app, `bpy` as a C module via the RNA bridge | optional GraalPy/jep with a narrow `jce` module (mode 4.3) |
| `pip install bpy` — external Python imports the complete binary (version-bound to one Python version) | `jce_api` via JPype — Python hosts the JVM with jce on the classpath (mode 4.1); version binding JPype wheel ↔ jce pinnable |
| `blender -b -P script.py` — headless subprocess per run | persistent JSON-Lines subprocess (better for many events) + one-shot `ScriptRunner` (5.3) |
| addons with `register()`/`unregister()` | `_woodScript.enabled` + hook register/unregister on load/unload (5.5) |
| narrow, versioned RNA API | `JsonEditDriver` (12 operations, JSON) — scripts never touch raw EditNodes |

## 7. Risks & mitigation

| Risk | Mitigation |
|---|---|
| Endless recursion script↔hook | triple: flag + depth limit + origin tagging (5.4) |
| EDT freeze by script | never execute on the EDT; executor + timeout + status instead of exception (5.2/5.5) |
| Event storm on fast editing | coalescing per path + trailing timer + max-wait cap (5.2) |
| Script crash kills editor | own process/thread, `catch(Throwable)`, sandbox when embedded (5.3/5.5) |
| DNS rebinding on localhost REST | host-header allowlist + bearer + 127.0.0.1 (3.3) |
| Path manipulation via API | pass through the existing `allowedRoots` containment from `JsonEditServer` (3.3) |
| Version drift Python/JPype/jce | document pinning (4.1), `_woodScript.version` (5.5) |
| Undo/redo "destroyed" by script | script edits as their own bundled undo transaction with origin=SCRIPT (5.4) |

## 8. Implementation order

1. `server/rest` with JDK `HttpServer` (immediate benefit, handler-based unit-testable without a port) + security baseline 3.3
2. `_woodScript` meta (jc `JsonTerms` + jce filter/writer) + `ScriptHook` with subprocess (5.2/5.3)
3. `python_api`/`jce_api` as a JPype client package (4.1) — Python-first clients
4. Optional: GraalPy embedded for trusted latency-critical scripts (4.3)

## 9. Sources (research 2026-12-07)

- GraalVM JDK 25 Security Guide (sandboxing policies): https://docs.oracle.com/en/graalvm/jdk/25/docs/security-guide/sandboxing/
- GraalVM Embedding Languages: https://docs.oracle.com/en/graalvm/jdk/25/docs/reference-manual/embed-languages/
- JPype changelog (1.7.1, 2026-05): https://jpype.readthedocs.io/en/stable/CHANGELOG.html
- Javalin 7 release: https://javalin.io/news/javalin-7.0.0-stable.html ; startup benchmarks: https://gillius.org/blog/2025/10/java-25-framework-startup.html ; https://www.netguru.com/blog/java-backend-frameworks ; TechEmpower R23: https://www.techempower.com/blog/2025/03/17/framework-benchmarks-round-23/
- JDK HttpServer module: https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/module-summary.html ; JEP 540 (JSON in JDK 28): https://www.happycoders.eu/java/java-json-api/
- DNS rebinding/host header: https://github.blog/security/application-security/dns-rebinding-attacks-explained-the-lookup-is-coming-from-inside-the-house/
- Blender Python API (bpy/RNA bridge): https://deepwiki.com/blender/blender/12-python-api-and-scripting ; bpy wheel: Stack Overflow 2026 ("pip install bpy", version-bound); addons register/unregister: https://salivity.github.io/blender/
- Hook precedents: VSCode tasks/watch + FileSystemWatcher API; Obsidian `vault.on('modify')`; Excel VBA `Application.EnableEvents` (cpearson.com/excel/Events.aspx); Oracle tutorial DocumentListener
- OpenAPI 3.2 (2025/26; upgrading 3.1→3.2): https://learn.openapis.org/upgrading/v3.1-to-v3.2.html
- JSON:API v1.1: https://jsonapi.org/format/
- RFC 9535 JSONPath (2024): https://www.rfc-editor.org/rfc/rfc9535.html

---

## 10. Use cases: where does Python embedding really pay off? (analysis 2026-12-07)

Strictly separated into **normal JSON editing** (A) and **NEMF modeling operation** (B). Modes: **in-process** (GraalPy/jep in the JVM), **subprocess** (CPython, JSON-Lines/CLI/LSP), **REST** (HTTP client).

### A. Normal JSON editing (without model) — Python: subprocess/CLI is the default, embedded rarely needed

| Use case | Value | Mode | Reason |
|---|---|---|---|
| Schema validation / linting (`jsonschema`, `check-jsonschema`) | high | subprocess (LSP/CLI) | syntax native in the editor; schema check is a Python sweet spot; LSP-stdio precedent (VSCode) |
| Schema migration / codemods | high | subprocess/CI (batch, pre-commit) | `$ref` resolution across drafts via `referencing` |
| ETL / data cleaning (`pandas.json_normalize`, `orjson`, `pandera`/`pydantic`) | high | subprocess/job | only real CPython (C extensions) — **not GraalPy** |
| Codegen from JSON/schema (`datamodel-code-generator` → pydantic) | high | subprocess, on schema change via watch | one-off, offline |
| Semantic diff/merge (`DeepDiff`, RFC 6902/7396) | medium | subprocess or in-process | human-readable semantic diffs |
| Test data (`hypothesis-jsonschema`, Faker) | medium | CLI / in tests | property-based instead of a single sample |
| Config management (live validation, `$schema` binding) | medium–high | subprocess (LSP); REST only for schemastore.org schema fetch | VSCode precedent: schema cached via REST, validation local |

**Rule of thumb A:** pure JSON manipulation (parse/patch/diff/schema-validate) → GraalJS is enough. Anything with data analysis/migration/codegen/test data → CPython subprocess. REST only for shared schemas/policies. In-process (GraalPy) only with a JVM host and latency < 10 ms.

### B. NEMF modeling operation (JSON serializes a model) — here Python is the primary language

Code anchors in jc/jce: `sst/dsl/DslComparatorDef` (DSL as pure data in the model, `JsonFieldDescriptor.java:48/243`, `JsonModelDescriptorDefinition.java:78-81`), `SortNodesCommand` consumes the comparator; `EditStringEvaluator` (deliberately restricted: "nothing that executes code"); `ValidationRunner.addContributor:70` / `EditValidationRunner` (contributor API, trigger `JsonEditServer.validate :263-266`); `TypeParserService` resolves EditNodes against `JsonModelDescriptor`.

| Use case | Value | Mode | Code anchor / precedent |
|---|---|---|---|
| Extend the SST DSL: Python as query/filter/transform/keyfn provider instead of the 4 hardcoded fns (`lower/upper/len/abs`) | **very high** | subprocess (JSON in/out via `SstNode`) or embedded GraalPy | `DslComparator.parseLevel:66-75`, `SstNode.java:37` ("no classes loaded") |
| Python validators against model/instance (ontological/statistical consistency, not just syntax) | **very high** | subprocess, diagnostics as JSON back | contributor API `ValidationRunner:70`, `EditValidationRunner`; precedent SysML-v2 API + Jupyter, ASAM ODS pyHQL |
| Richer editString templates (Jinja2 instead of restricted `${field}|filter`) | high | subprocess with JSON payload | `EditStringEvaluator` javadoc ~line 41 |
| Codegen/transformation of large models (pandas/NumPy on exported JSON, Jinja2 templates) | **very high** | subprocess/CI or REST | EMF Cloud emfjson, SysML-v2 pilot, OpenAPI-Generator templates |
| Interactive in-editor scripting against the Java model API | medium | embedded GraalPy (EASE/python4capella precedent; Jython dead) | Eclipse EASE, labs4capella |

**Rule of thumb B:** data-heavy (>10k elements, statistics, ML connection) → CPython subprocess or REST; interactive in-app scripting → GraalPy embedded. Pure CRUD on small JSON models → Python brings nothing.

## 11. Competition & impact (analysis 2026-12-07)

### 11.1 Competing JSON editors with an API

VSCode/Theia/Monaco (LSP + JS API; Python only indirectly via tasks), josdejong/jsoneditor (JS API), Postman/Bruno/Hoppscotch/Insomnia (API clients, CLI, JS scripts), JSON-MCP servers (JSON-RPC stdio, spec 2026 matured), check-jsonschema/quicktype/datamodel-code-generator (Python CLI), jq/fx/yq. **Key finding:** GitHub search `language:Java "json editor server" REST API` → 0 hits; all desktop editors are Electron/TS or Eclipse plugins. The niche "local Java/Swing editor with embedded JSON edit server + Python hooks" is **unoccupied**.

### 11.2 Competing MDE with JSON + Python

SysML v2 pilot (JSON standardized since OMG adoption 2025-07-21, Jupyter kernel + REST — server/PoC, no local editor), EMF Cloud emfjson (REST model server, web focus, XMI), EASE/python4capella (embedded Python in Eclipse RCP, XMI), Node-RED (flows as JSON + Python via exec — closest, but a runtime platform), Langium/Xtext headless LSP, OpenAPI/AsyncAPI tooling, ASAM ODS pyHQL (REST), pyecore (XMI-primary). **Gap:** a lightweight, offline, JSON-native, Python-hooked modeling tool does not exist.

### 11.3 Own feature matrix (jc+jce+wjj) and gaps

Implemented + tested: JsonEditServer (12 ops, in-process), SST across both layers, SST DSL, editString templates, two-stage validators (contributor API), WoodProvider/`_woodModel`, harness, model view, diff, undo/redo, bundle sessions. **Missing:** REST/HTTP server, LSP, foreign-language bindings, web frontend, collaboration, end-to-end file:line in diagnostics (only parse errors deliver `[line:col]`).

### 11.4 Impact assessment of this solution

| Gap | Competition coverage | Impact |
|---|---|---|
| REST/HTTP for local JSON editing | only MCP islands (TS/Python) and EMF Cloud (web/XMI) | **high** — a real gap, positioning "offline, local, localhost-REST" |
| Python hooks first-class | nowhere (VSCode only tasks, Node-RED only exec) | **high** — `_woodScript` + subprocess/JPype as a unique selling point |
| JSON-native modeling (NEMF) without metamodel overhead | SysML v2/EMF need metamodel + server | **high in NEMF operation** — SST DSL + Python validators as a lightweight alternative |
| LSP / file:line in diagnostics | VSCode/Theia/GLSP have it | medium — later optional for IDE integration |

**Conclusion:** in normal JSON editing the impact is medium (competition with CLI/LSP suffices); in NEMF modeling operation it is **high** — exactly there the combination of a local Java editor + localhost REST + Python hooks is competition-free in 2026.

---

## 12. Extension: Python-side whitelist build of a modeling (NEMF) — runtime Python, surface wjj (concept sketch 2026-12-07)

**Idea:** not Java annotations define the model, but **Python classes** (pydantic/dataclasses/attrs). They export the same description JSON that jc/jce read today as `_woodModel`; jce remains master/validator, wjj the Swing surface, the **Python runtime** computes (compute core = Python calculators analogous to the Java harness `de.jare.harness` in the jsonCasted_harnes repo (Calculator+Builder+Registry)).

### 12.1 Exchange format: JSON description in both directions

| Java side (today) | Python equivalent | Exchange |
|---|---|---|
| `@JsonClass`/`@JsonField` (`model/item/`) | pydantic `BaseModel` / dataclasses / attrs | JSON Schema (bidirectional: `datamodel-code-generator` Java→pydantic, quicktype pydantic→Java) |
| `JsonModelDescriptor` as registry (`model/descriptor/`) | pydantic module exports itself as a descriptor | the `_woodModel` description JSON (same file) |
| `JsonModellClassBuilder`/`BuilderService` (`model/JsonModellClassBuilder.java:36`) | pydantic validation itself (`model_validate(json)`) | JSON |
| `DslComparatorDef` as pure data ("no classes or jars are loaded") | Python dict/literal with a `spec` string | JSON in the model |

Core: because the model on the Java side is already kept as **data** (description JSON), jce needs hardly any server-side changes — Python delivers the description, jce consumes it like a Java-annotated one. Conversely, jce can play back the whitelist (allowed type/field names, DSL specs) as `_woodModel` JSON to Python.

### 12.2 Architecture

```
wjj (Swing surface)
  │  localhost REST (§3)  or  JPype in-process (§4.1)
  ▼
jce JsonEditServer (sessions, edit, undo, validation — master)
  │  _woodModel description (JSON, built by Python) + _woodScript (§5)
  ▼
Python runtime: pydantic models (whitelist) + compute core
  (subprocess JSON-Lines recommended; JPype/GraalPy only trusted)
```

- **Model definition:** Python (pydantic) → description JSON → jce loads it as a descriptor; `EditValidationRunner` contributors validate instances against the Python-built model.
- **Compute core in Python:** calculator registry as a Python module; call as a subprocess (untrusted-safe, pandas/NumPy available) or JPype (trusted, µs). wjj only displays results.
- **Runtime modes per use case:** interactive editing → REST/local subprocess; data-heavy cores → CPython subprocess; trusted inline checks → GraalPy.

### 12.3 Assessment

**For:** one model, two languages (JSON description shared); pydantic is the de-facto standard and validates on the side; JSON Schema as a neutral intermediate format (no JPype needed for the pure model); Python compute cores immediately get NumPy/pandas/SciPy (harness compute logic outsourcable); whitelist semantics more natural in Python (name sets instead of annotation scan).

**Against/risks:** two runtimes (Java UI + Python runtime) → versioning, deployment, cross-process debugging; JPype/GraalPy bring JVM-shutdown/GIL topics; JSON serialization per call costs latency vs. in-process Java calculators; type safety suffers without a codegen step.

**Conclusion:** feasible with minimal jce intervention (the description JSON is already the exchange format). First step: **pydantic→description exporter** + **Python calculator registry as a subprocess hook** — covered by `server/rest` (§3), `python_api` (§4) and `_woodScript` (§5).

---

## 13. Verified code anchors (rewisp search_source, 2026-12-07)

All locations checked via rewisp in jce/jc (file:line):

**REST layer (jce `server/`):** `JsonEditDriver.java:18` (interface, 12 ops; `validate` at `:109`) · `JsonEditServer.java:40` (`implements JsonEditDriver`; `synchronized validate` at `:263`) · `JsonEditException`/`JsonEditErrorType` (error model → HTTP mapping §3.2)

**Script hook (jce `editor/`):** `HistoryManager.java:23`, `fireHistoryEvent` at `:106/129/152/175/209` (CMD_EXECUTED/UNDONE/REDONE/…) · `EditValidationRunner.java:25`, `addContributor :42` (Python validator docking point) · `EditStringEvaluator.java:41` (restricted templates)

**Meta key `_woodScript` (analogous to `_woodModel`):** jc `JsonTerms.java:62` (`TERM_WOOD_MODEL`) · jce `JsonTreeConverter.java:458` `isMetadataKey` (`:463`, call `:394`) · `EditTreeWriter.java:91` `writeWoodModel` (call `:80`) · `EditTree.java:1278` `setJsonModelDescriptor` (`JsonTreeConverter.java:107/193`) · `adoptMetaDescriptorIfDescription` `JsonTreeConverter.java:78` (`EditBundle.java:89/138`)

**Model/DSL (jc — basis for the §12 Python whitelist build):** `model/JsonModelDescriptor.java:47` · `model/JsonModel.java:606` `newJsonReflect(Class)` (Java→descriptor via reflection; Python analogon: pydantic→description export) · `model/descriptor/JsonModelDescriptorAsFile.java:19` · `item/builder/BuilderService.java:42` (model→object; Python: `model_validate`) · `sst/SstNode.java:31` (query view, Python bridge target) · `sst/dsl/DslComparatorDef.java:32` (registered in `model/descriptor/def/JsonModelDescriptorDefinition.java:81`) · `validation/model/ValidationRunner.java:38`

**Edit layer (jce):** `EditTree.java:33` · `TypeParserService.java:54` (model→instance, SOFT/HARD)

---

## 14. Python builder library (`jce_model_import`) — Java deserializes, Python builds real objects (concept 2026-12-10, **implemented v1** on `feature/python-api`: `python_api/resources/python/jce_model_import.py` + `tests/test_model_import.py`, 14 pytest, round-trip against `jce_model_export`)

**Core idea (aligned):** jc/jce remain master/validator — parse, link resolution (`_woodLink` via provider/bundles), wood IDs and validation run in the JVM. The Python library gets the **validated, typed JSON** (via REST §3 or JPype §4.1) plus the description JSON and builds **real Python constructs** from it (pydantic `BaseModel` instances via `create_model`/`type()` + `model_validate`). The result is not a JPype proxy but a native Python object that can be further processed in Python and re-serialized.

**Cut:** Java = the deserialization process (parse+resolve+validate); Python = object construction (builder). Thus the deserialization is independent of Java except for exactly this process — the runtime of the result is pure Python.

### 14.1 API sketch (symmetric to the existing export `jce_model_export.py` §12)

```python
import jce_model_import as imp

spec   = imp.load_description("pyconfig_description.json")   # description JSON -> ModelSpec
classes = imp.build_classes(spec)                                # typeName -> pydantic class (cached)
obj    = imp.deserialize(payload_json, spec)                   # model_validate -> real Python object
json2  = imp.serialize(obj)                                      # round-trip back to jce for saving
```

- Payload source v1: REST/JPype (Java has parsed+validated). Fallback without JVM (later): description + raw JSON directly in Python — then without link resolution, pure whitelist.
- Class cache: key = model name + hash of the description (otherwise every call creates new classes).

### 14.2 Delimitation from the existing export

| Direction | Module | Mechanism |
|---|---|---|
| Python -> description JSON (define the model) | `jce_model_export.py` (existing, §12) | pydantic `BaseModel` -> `export_description` |
| description+JSON -> Python object (deserialize) | `jce_model_import.py` (new, this section) | `load_description` + `build_classes` + `model_validate` |

### 14.3 Type mapping and documented limits

- Mapping jc <-> Python as in the export: `String`/`long`/`double`/`boolean`, FQCN <-> `module.Qualname`, `array`/`list` -> `list[X]`; `dict` degrades (jc `JsonCollectionType` knows no map — prototype limitation, documented in the export, mirrored here).
- Meta keys (`_woodObjectId`, `_woodLink`, `_woodProviders`, `_woodDefinitions` …) remain captured by the Java parse and are written again by the Java writer on round-trip; Python does not see them as fields (meta guard, see jce `EditNode.hasMetaAncestor`/`JsonTerms.isWoodMetaTerm`).

### 14.4 Example: existing AppConfig model (jc `de.jare.jsonconfig`) rebuilt as Python classes

Java template: jc `src/de/jare/jsonconfig/item/` — `ConfigRoot{ String[] comments, ConfigLogging mainLogging, List<ConfigProfile> profiles }`, `ConfigLogging{ String level, String path }`, `ConfigProfile{ comments, profile, ConfigProfileType type, profileLogging, List<ConfigFeature> features }`, `ConfigFeature{ featureLogging, feature, comments, JsonInstance<String> settings, JsonInstance<String[]> labels, JsonInstance<Boolean> enablements }`, enum `ConfigProfileType{ NONE, DEV, TEST, PREPROD, PROD }`.

Python equivalent (target image of the import, identical description names):

```python
class ConfigLogging(BaseModel):
    level: str
    path: str

class ConfigFeature(BaseModel):
    feature_logging: ConfigLogging
    feature: str
    comments: list[str]
    settings: dict[str, str]
    labels: dict[str, list[str]]
    enablements: dict[str, bool]

class ConfigProfile(BaseModel):
    profile_logging: ConfigLogging
    profile: str
    type: Literal["NONE", "DEV", "TEST", "PREPROD", "PROD"] | None
    comments: list[str]
    features: list[ConfigFeature]

class ConfigRoot(BaseModel):
    main_logging: ConfigLogging
    comments: list[str]
    profiles: list[ConfigProfile]
```

Note: `JsonInstance<String>` (map values in jc) maps to Python `dict[str, X]` — documented as a limitation in the export, modeled as `dict` here.

### 14.5 Implementation plan (order)

1. `jce_model_import.py`: `load_description` (parse description JSON, validate against the meta-model), `build_classes` (pydantic `create_model` per describedType, enum via `Literal`/Enum, cache by description hash).
2. `deserialize(payload, spec)`: `model_validate` on the root class; pass through collection errors as `ValidationError`.
3. `serialize(obj)`: `model_dump(mode="json")`; field order + meta keys remain preserved on the Java side.
4. Connection: v1 only with a Java payload (REST §3 / JPype §4.1 — Java has parsed/validated); pure Python path (without JVM) as v2, then without link resolution.
5. Tests: `tests/test_model_import.py` — round-trip export->import->export (description stable), the AppConfig example above against `sandbox`/test fixtures, link fields carried as `dict`, meta keys not as fields.

### 14.6 Verified code anchors for §14 (2026-12-10)

- Export (existing): jce `python_api/resources/python/jce_model_export.py` — `export_description :81`, `write_description :126`, `_field_type :49` (mapping table).
- Client bridges: `python_api/resources/python/jce_api.py` — `JceApi.connect :62` (JPype), `RestClient :152` (REST); `load_with_model :86` (server-side load with descriptor).
- Java deserialization (master): jc `item/builder/BuilderService.java:42` (model→object), jc `model/JsonModel.java:606` `newJsonReflect`; jce `TypeParserService.java:54` (SOFT/HARD parse), `JsonTreeConverter` `isMetadataKey`/`isWoodMetaTerm` (meta keys), `EditNode.hasMetaAncestor` (meta subtree exempt).
- Link/ID resolution (stays Java): jce `EditBundle.resolveLink`, `EditLinkingSet` (`findLinkTarget`, `getUnmodifiableObjectIdMap`).
- Example model: jc `de/jare/jsonconfig/item/ConfigRoot|ConfigProfile|ConfigFeature|ConfigLogging|ConfigProfileType.java`, definition `de/jare/jsonconfig/def/JsonConfigDefinition.java:113` (`configRoot = model.newJsonReflect(ConfigRoot.class)`).
- Concept basis: §12 (whitelist build), §13 (anchors), wjj `project-imports.md` (bundle/project level for scenario linking).

### 14.7 Open points

- Should `build_classes` use pydantic `create_model` or `dataclasses`/`attrs` as default? (pydantic because of `model_validate` + de-facto standard; attrs as a lean alternative.)
- Should Java-annotated models (like `JsonConfigDefinition`) additionally be mirrored to Python via a reflection dump (Java -> description), or is the Python-defined export enough? (Recommendation: both, but Python-defined first.)
- Security model: pure Python path (v2) only for local, trusted descriptions (no code exec — the description is data, classes are built via `create_model`, never `eval`).
