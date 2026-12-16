# Konzept: REST- und Python-API für jsonCasted_edit (jce) — `server/rest`, `python_api`, `_woodScript`-Hook

**Status:** Konzept (approved direction) — **umgesetzt und auf develop gemergt**: §3 REST (`feature/rest-server`, Commit `798c82a`), §5 `_woodScript`-Hook (`feature/woodscript-hook`), §4/§12 Clients + pydantic-Export/Import (`feature/python-api`, Merge `1b3f264`, §14 `jce_model_import` mit Java-Fixture-Round-trip, Python-Coverage 100 %). Ist-Stand verifiziert in `docs/working/ANALYSE_REST_Python_Linking_Stand.md`. Suites grün: jc 257 / jce 287 / wjj 309.
**Basis:** `de.jare.jsoncasted.server.JsonEditServer` (bestehendes In-Process-API), Recherche 2026-12-07 (4 Agenten: Code-Architektur, REST-Optionen, Python-Bridge, Hook-Design) + Blender-`bpy`-Muster als Geschmacksmuster
**Querverweise:** [CONCEPT_OnTheFlyParser.md](CONCEPT_OnTheFlyParser.md) (jce), jc `docs/JSON_CASTED.md`, wjj `docs/concepts/CONCEPT_ModelView.md` (Meta-Key-Muster `_woodModel`), wjj `docs/concepts/CONCEPT_ObjectPane_WoodLinks.md` §11.5 (Overlay/Hook-Muster)

---

## 1. Ausgangslage (Ist-Zustand, verifiziert im Code)

- **`server/` Package** (`jce/src/de/jare/jsoncasted/server/`): `JsonEditDriver` (Interface, `JsonEditDriver.java:23-134`) mit 12 session-basierten Operationen — `load`, `loadWithModel`, `listSessions`, `tree(session[, nodeId])`, `getNode`, `findByName`, `search`, `validate`, `setValue`, `undo`, `redo`, `diff`, `save`, `close` — plus Records `SessionInfo/NodeInfo/SearchHit/SearchResult/Limits` (Limits aus Systemproperties `jsoncasted.maxFileBytes` etc., `JsonEditDriver.java:56-80`).
- **`JsonEditServer`** (`JsonEditServer.java:57-470`): implementiert den Driver rein **in-process** — alle public Methoden `synchronized` (Javadoc `:44-46`: „serialized by the caller (MCP layer)“), kein HTTP, kein eigener Thread-Pool. Sessions in `LinkedHashMap` (`:59`), Datei-I/O via `java.nio.file` mit `allowedRoots`-Containment (`checkContainment :433`) und `Limits`. Fehlermodell: `JsonEditException(type, message, ParseErrorInfo)` mit `JsonEditErrorType` {INVALID_PARAMS, PARSE_ERROR, LIMIT_EXCEEDED, SESSION_NOT_FOUND, NODE_NOT_FOUND, SECURITY_ERROR, IO_ERROR, COMMAND_FAILED} (`JsonEditErrorType.java:13-21`).
- **Edit-Engine** (`editor/`): Commands mit undo/redo (`editor/command/EditCommand.java:19-100`, `AbstractEditCommand`), Events (`editor/events/`): einziger konkreter Event `HistoryEvent` mit `ChangeType {CMD_EXECUTED, CMD_UNDONE, CMD_REDONE, CMD_SKIPPED, HIST_CLEARED}` (`HistoryEvent.java:30-55`), Dispatch über `EventBus` (Orator-basiert, level-priorisert). Gefeuert aus `HistoryManager.fireHistoryEvent` (`HistoryManager.java:307-320`) nach jeder Command-Ausführung/Undo/Redo. Registrierbar über `TreeEditorAbstract.addListener(HistoryListener)` (`TreeEditorAbstract.java:66-86`). Vorbild-Listener: `ChangeRecorder` (`events/ChangeRecorder.java:57`, ring-buffer JSON-serialisierbarer ChangeRecords).
- **JSON-Serialisierung:** `EditTreeWriter.toJsonString(EditTree)` (`EditTreeWriter.java:47`) schreibt inkl. Meta-Keys `_woodModel`/`_woodProviders`/`_woodDefinitions` (`writeWoodModel:91`, `writeWoodProviders:153`, `writeWoodDefinitions:211`). Kein öffentlicher Subtree-Export — Workaround `new EditTree(subtreeRoot)` + `toJsonString`.
- **Meta-Key-Mechanismus** (verteilt über jc + jce): Konstante in jc `JsonTerms` (`_woodModel` bei `JsonTerms.java:62`), Import-Filter `JsonTreeConverter.isMetadataKey` (`JsonTreeConverter.java:458-475`), Tree-Seite `EditTree.setJsonModelDescriptor:1278` / `getDescriptionFilePath:1106`.
- **Dependencies:** jce pom = nur `jsoncasted:0.1.0-SNAPSHOT` + testng (test). **Kein HTTP-Server, kein JSON-Lib, kein Logging-Lib** (eigener Parser `de.jare.jsoncasted.io.JsonParser`, eigenes `de.jare.debug.JsonDebugLevel`). Java release 21.

## 2. Architektur-Überblick

```
┌──────────────────────── jce (Java) ─────────────────────────┐
│  server/JsonEditServer  (in-process, synchronized, Sessions) │
│     ▲                    ▲                                   │
│     │ REST (außen)       │ Script-Hook (innen)               │
│  server/rest/          python_api/ScriptHook                │
│  jdk.httpserver         HistoryListener → Python-Subprozess  │
│  127.0.0.1 + Token       (JSON-Lines stdin/stdout)           │
└──────────────────────────────────────────────────────────────┘
        ▲                                   ▲
   REST-Clients                        _woodScript-Skripte
   (curl, Browser, requests, CI)       (Subprozess, untrusted-sicher)
        ▲
   python_api/jce_api (JPype: Python hostet JVM, ruft jce direkt)
```

**Prinzip (aus `server/`-Design übernommen):** `server/` bleibt frontend-agnostisch (kein HTTP/Python-Import); `rest` und `python_api` sind reine Transport-/Trigger-Adapter auf `JsonEditDriver`.

## 3. `server/rest` — HTTP-API für externe Clients

### 3.1 Transport-Wahl (Recherche 2026)

| Kriterium | `com.sun.net.httpserver` (JDK) | Javalin 7 | Spring Boot | Micronaut 4 |
|---|---|---|---|---|
| Startup | ~0,2–0,4 s | ~0,5–1 s | 1,9–4 s | ~0,5–0,7 s |
| RAM idle | ~30–50 MB | ~50–160 MB | ~120–400 MB | ~30–60 MB |
| Zusatz-Deps | **0** | 1 Artefakt + Jetty | starter-web (Tomcat, Jackson, …) | moderat |
| JSON | eigener Parser (JDK-JSON erst ab JDK 28, JEP 540) | Jackson pluggable | eingebaut | eingebaut |
| Testbarkeit | Handler direkt unit-testbar | `javalin-testtools` (ohne Port) | `@SpringBootTest` | `@MicronautTest` |

**Empfehlung: JDK-`HttpServer`** — jce hat bewusst keine Drittlibs; 12 Endpunkte rechtfertigen kein Framework. Executor: `newVirtualThreadPerTaskExecutor()` (ab JDK 21). Fallback Javalin 7, falls Komfort (Routing, before-Handler) später überwiegt.

### 3.2 Endpunkte (1:1 `JsonEditDriver`)

```
POST   /sessions                 {"path": "...", "model": "optional descr"}  → SessionInfo
GET    /sessions                 → SessionInfo[]
GET    /sessions/{id}/tree[?nodeId=&maxDepth=]   → JSON-Tree (bounded, wie renderTree JsonEditServer.java:219-262)
GET    /sessions/{id}/node/{nodeId}              → NodeInfo
GET    /sessions/{id}/search?q=...               → SearchResult
POST   /sessions/{id}/validate                   → ValidationReport
POST   /sessions/{id}/edit       {"nodeId":…, "value":…}  → CommandResult (SetNodeValueCommand, JsonEditServer.java:373-388)
POST   /sessions/{id}/undo | /redo               → HistoryEvent
GET    /sessions/{id}/diff                       → DiffPreview (Preview-only, :455-470)
POST   /sessions/{id}/save                       → {"saved": true, "bytes": n}
DELETE /sessions/{id}                            → close
```

Fehler: `JsonEditException` → HTTP-Status aus `JsonEditErrorType` (INVALID_PARAMS→400, SECURITY_ERROR→403, *_NOT_FOUND→404, LIMIT_EXCEEDED→413, PARSE_ERROR→422 mit line/col, COMMAND_FAILED→500) + JSON-Body `{"error": {"type": …, "message": …, "line": …, "col": …}}`.

**Beispiel:**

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

### 3.3 Security-Baseline (localhost-Tool, Recherche 2026)

- Bindung explizit `127.0.0.1` (`HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)` — ephemeraler Port, Port wird geloggt/gelesen).
- **Bearer-Token auch lokal** (zufällig generiert, pro Start neu, via Env/Arg — nie im Code).
- **Host-Header-Allowlist** gegen DNS-Rebinding (CVE-2025-24010-Klasse, Vite Jan 2025); zusätzlich `Origin`-Check bei browser-erreichbarem UI.
- Keine Cookie-Sessions → kein CSRF. `allowedRoots`-Containment aus `JsonEditServer.checkContainment :433` bleibt aktiv (Pfad-Manipulation).
- TLS entfällt (localhost only); wer remote will, ssh-tunneln.

### 3.4 Package

```
de/jare/jsoncasted/server/rest/
├── RestServer.java        (jdk.httpserver, Executor, Lifecycle start/stop, Port-Ermittlung)
├── RestRoutes.java        (Routing-Tabelle → JsonEditDriver, Request/Response-Mapping)
├── RestAuth.java          (Bearer-Token + Host-Allowlist, Filter vor jedem Handler)
└── RestErrorMapper.java   (JsonEditErrorType → HTTP-Status + JSON-Body)
```

## 4. `python_api` — Python ruft jce

Zwei Modi (Blender-Vorbild: embedded vs standalone `pip install bpy` — beides anbieten, klar getrennt):

### 4.1 Modus A: JPype-Client (`jce_api`) — „Python hostet JVM“ (analog bpy-Wheel)

- Externes Python installiert `jce_api` (Paket liegt als Resource unter `python_api/resources/python/jce_api.py` oder eigenem PyPI) und macht:

```python
import jce_api
jce = jce_api.connect(classpath=["jce.jar", "jc.jar"])   # jpype.startJVM(...)
s = jce.load("D:/data/config.json")
tree = jce.tree(s)
jce.set_value(s, node_id=42, value="8080")
jce.undo(s)
jce.save(s)
```

- **Caveats (von bpy/JPype übernommen):** Versionsbindung — JPype-Wheel pro Python-Version, jce-Version gepinnt (wie bpy 4.x ↔ Python 3.11); JVM-Shutdown-Semantik beachten (JPype „requestet“ Shutdown, Exit-Hooks); GIL serialisiert; **keine Sandbox-Isolation** → nur für trusted Python-Tools (CLI, DataSci).
- JPype 1.7.1 (Mai 2026) aktiv gepflegt; numpy/Array-Transfer optimiert.

### 4.2 Modus B: Python als REST-Client

Kein JPype nötig — `requests` gegen `server/rest` (localhost). Standard für externe/CI-Clients.

### 4.3 Modus C (nur trusted): embedded — GraalPy/jep in-process

Nur wenn Skripte trusted und latency-kritisch: GraalPy (GraalVM, Sandbox-Policies TRUSTED…UNTRUSTED, Host-Access-Allowlist) oder jep (JNI/CPython). **Nicht für untrusted User-Skripte.** Jython 2026 nicht (2.7 only, tot).

## 5. Script-Hook: „bei JsonTree-Änderung Skript mitlaufen“ (`_woodScript`)

### 5.1 Meta-Key (analog `_woodModel`, verteilt über jc + jce)

- Konstante in jc: `JsonTerms.TERM_WOOD_SCRIPT = "_woodScript"` (neben `TERM_WOOD_MODEL`, `JsonTerms.java:62`).
- Import-Filter: in `JsonTreeConverter.isMetadataKey` aufnehmen (`JsonTreeConverter.java:463`); jc-Analogon `JsonObjectConverter.java:232`.
- Tree-Seite: Feld + Getter/Setter auf `EditTree` neben `setJsonModelDescriptor:1278`.
- Schreiben: `EditTreeWriter` neben `writeWoodModel:91`.
- Format im JSON:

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

### 5.2 Hook-Punkt und Ablauf

Hook an **committete Commands**, nicht rohe Edits (Blender/VBA-Vorbild `Application.EnableEvents`): `HistoryListener` auf `CMD_EXECUTED` (optional `CMD_UNDONE/CMD_REDONE`), registriert via `TreeEditorAbstract.addListener` — deckt Undo/Redo automatisch ab, jede Änderung ist eine undoable Einheit.

```
User-Edit → Command.execute → HistoryManager.fireHistoryEvent(CMD_EXECUTED)   [EDT, nur Notification]
  → ScriptHook.onCommandCommitted(ev):
       Guards: reentrancy-flag + depth<MAX(3) + origin-Tag
       Coalescing: pending[path] = ev (latest wins) + javax.swing.Timer (trailing, 300 ms) + Max-Wait 2 s
  → Timer-Fire (EDT): nur submit an ExecutorService                      [EDT nie blockiert]
  → PythonProcessBridge.send({"event":"treeChanged","path":…,"txId":…})  [JSON-Line via stdin]
  → Antwort JSON-Line via stdout → invokeLater → Status-Badge/Log
  → Skript-Änderungen am Tree: nur über Commands mit origin=SCRIPT, gebündelt als eine Undo-Transaktion
```

### 5.3 Ausführung: persistenter Subprozess (JSON-Lines)

- `ProcessBuilder(python, "-u", script)`, Protokoll: eine JSON-Zeile pro Event auf stdin, eine Antwort-Zeile auf stdout (MCP-stdio-/Bazel-Muster — etabliert, debuggbar, Skript standalone testbar).
- Worker-Pool 2–4 Prozesse, Heartbeat, Timeout (`timeoutMs`), Crash → Restart. **Prozessgrenze = Isolation für untrusted Skripte** (Blender hostet embedded; wir bevorzugen Subprozess für User-Skripte).
- One-shot-Alternative (analog `blender -b -P script.py`): `java -cp … ScriptRunner script.py --json '<event>'`.

### 5.4 Guards (dreifach, nie nur einer)

1. **Reentrancy-Flag** (`AtomicBoolean inHook`) — symmetrisch zu VBA `EnableEvents=False…True`, aber als Flag (nicht globaler Schalter).
2. **Depth-Limit** (`MAX_DEPTH=3`) — Skript triggert Skript triggert Skript → drop + log.
3. **Origin-Tagging** — Events mit `origin=SCRIPT` werden mitgezählt, nicht unterdrückt; Skript-Edits landen als sichtbare, gebündelte Undo-Transaktion (`CompoundEdit`), im Undo-Menü als `origin=SCRIPT` kennzeichnen.

### 5.5 Fehlerbehandlung

`catch (Throwable)` um die Ausführung; Fehler → Status im Editor + Log, Hook für dieses Skript deaktiviert; Editor hängt nie. `enabled:false` im `_woodScript` deaktiviert ohne Datei löschen; `version` erlaubt Schema-Migration (bei Wechsel: Skript disabled + Meldung).

### 5.6 Package

```
de/jare/jsoncasted/python_api/
├── ScriptHook.java            (implements HistoryListener; Guards, Coalescing, Debounce-Timer)
├── PythonProcessBridge.java   (ProcessBuilder, JSON-Lines stdin/stdout, Pool, Heartbeat, Timeout, Restart)
├── PythonScript.java          (record: file, version, enabled, on[], debounceMs, timeoutMs)
├── PythonScriptException.java
└── resources/python/jce_api.py  (JPype-Client-Paket, Modus 4.1)
```

## 6. Blender-Vergleich (Geschmacksmuster, Recherche 2026-12-07)

| Blender | jce-Entsprechung |
|---|---|
| CPython embedded in C++-App, `bpy` als C-Modul über RNA-Bridge | optional GraalPy/jep mit schmalem `jce`-Modul (Modus 4.3) |
| `pip install bpy` — externes Python importiert komplettes Binary (versionsgebunden an eine Python-Version) | `jce_api` via JPype — Python hostet JVM mit jce auf dem Classpath (Modus 4.1); Versionsbindung JPype-Wheel ↔ jce pinibel |
| `blender -b -P script.py` — Headless-Subprozess pro Lauf | persistenter JSON-Lines-Subprozess (besser für viele Events) + one-shot `ScriptRunner` (5.3) |
| Addons mit `register()`/`unregister()` | `_woodScript.enabled` + Hook-Register/Unregister beim Laden/Entladen (5.5) |
| Schmale, versionierte RNA-API | `JsonEditDriver` (12 Operationen, JSON) — Skripte fassen nie rohe EditNodes an |

## 7. Risiken & Mitigation

| Risiko | Mitigation |
|---|---|
| Endlos-Rekursion Skript↔Hook | dreifach: Flag + Depth-Limit + Origin-Tagging (5.4) |
| EDT-Freeze durch Skript | nie auf EDT ausführen; Executor + Timeout + Status statt Exception (5.2/5.5) |
| Event-Sturm bei schnellem Editing | Coalescing per Pfad + trailing Timer + Max-Wait-Cap (5.2) |
| Skript-Crash killt Editor | eigener Prozess/Thread, `catch(Throwable)`, Sandbox bei embedded (5.3/5.5) |
| DNS-Rebinding auf localhost-REST | Host-Header-Allowlist + Bearer + 127.0.0.1 (3.3) |
| Pfad-Manipulation über API | bestehendes `allowedRoots`-Containment aus `JsonEditServer` durchreichen (3.3) |
| Versionsdrift Python/JPype/jce | Pinning dokumentieren (4.1), `_woodScript.version` (5.5) |
| Undo/Redo durch Skript „zerstört“ | Skript-Edits als eigene gebündelte Undo-Transaktion mit origin=SCRIPT (5.4) |

## 8. Umsetzungsreihenfolge

1. `server/rest` mit JDK-`HttpServer` (sofortiger Nutzen, handlerbasiert unit-testbar ohne Port) + Security-Baseline 3.3
2. `_woodScript`-Meta (jc `JsonTerms` + jce Filter/Writer) + `ScriptHook` mit Subprozess (5.2/5.3)
3. `python_api`/`jce_api` als JPype-Client-Paket (4.1) — Python-first-Clients
4. Optional: GraalPy-embedded für trusted latency-kritische Skripte (4.3)

## 9. Quellen (Recherche 2026-12-07)

- GraalVM JDK 25 Security Guide (Sandboxing-Policies): https://docs.oracle.com/en/graalvm/jdk/25/docs/security-guide/sandboxing/
- GraalVM Embedding Languages: https://docs.oracle.com/en/graalvm/jdk/25/docs/reference-manual/embed-languages/
- JPype changelog (1.7.1, 2026-05): https://jpype.readthedocs.io/en/stable/CHANGELOG.html
- Javalin 7 release: https://javalin.io/news/javalin-7.0.0-stable.html ; Startup-Benchmarks: https://gillius.org/blog/2025/10/java-25-framework-startup.html ; https://www.netguru.com/blog/java-backend-frameworks ; TechEmpower R23: https://www.techempower.com/blog/2025/03/17/framework-benchmarks-round-23/
- JDK HttpServer-Modul: https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/module-summary.html ; JEP 540 (JSON im JDK 28): https://www.happycoders.eu/java/java-json-api/
- DNS-Rebinding/Host-Header: https://github.blog/security/application-security/dns-rebinding-attacks-explained-the-lookup-is-coming-from-inside-the-house/
- Blender Python API (bpy/RNA-Bridge): https://deepwiki.com/blender/blender/12-python-api-and-scripting ; bpy-Wheel: Stack Overflow 2026 („pip install bpy“, versionsgebunden); Addons register/unregister: https://salivity.github.io/blender/
- Hook-Vorbilder: VSCode tasks/watch + FileSystemWatcher API; Obsidian `vault.on('modify')`; Excel VBA `Application.EnableEvents` (cpearson.com/excel/Events.aspx); Oracle-Tutorial DocumentListener

---

## 10. Use-Cases: Wo bringt die Python-Einbettung wirklich viel? (Analyse 2026-12-07)

Strikt getrennt nach **normaler JSON-Editierung** (A) und **NEMF-Modellierungsbetrieb** (B). Modi: **in-process** (GraalPy/jep in der JVM), **Subprozess** (CPython, JSON-Lines/CLI/LSP), **REST** (HTTP-Client).

### A. Normale JSON-Editierung (ohne Modell) — Python: Subprozess/CLI ist Default, embedded selten nötig

| Use-Case | Nutzen | Modus | Begründung |
|---|---|---|---|
| Schema-Validierung / Linting (`jsonschema`, `check-jsonschema`) | hoch | Subprozess (LSP/CLI) | Syntax nativ im Editor; Schema-Check ist Python-Sweetspot; LSP-stdio-Vorbild (VSCode) |
| Schema-Migration / Codemods | hoch | Subprozess/CI (Batch, pre-commit) | `$ref`-Auflösung über Drafts via `referencing` |
| ETL / Datenbereinigung (`pandas.json_normalize`, `orjson`, `pandera`/`pydantic`) | hoch | Subprozess/Job | nur echtes CPython (C-Extensions) — **nicht GraalPy** |
| Codegen aus JSON/Schema (`datamodel-code-generator` → pydantic) | hoch | Subprozess, bei Schema-Change via Watch | einmalig, offline |
| Semantischer Diff/Merge (`DeepDiff`, RFC 6902/7396) | mittel | Subprozess oder in-process | menschenlesbare semantische Diffs |
| Testdaten (`hypothesis-jsonschema`, Faker) | mittel | CLI / in Tests | property-based statt nur ein Sample |
| Config-Management (Live-Validierung, `$schema`-Binding) | mittel–hoch | Subprozess (LSP); REST nur für schemastore.org-Schema-Fetch | Vorbild VSCode: Schema per REST gecacht, Validierung lokal |

**Faustregel A:** Reine JSON-Manipulation (parse/patch/diff/schema-validate) → GraalJS reicht. Alles mit Datenanalyse/Migration/Codegen/Testdaten → CPython-Subprozess. REST nur für geteilte Schemas/Policies. In-process (GraalPy) nur bei JVM-Host und Latenz < 10 ms.

### B. NEMF-Modellierungsbetrieb (JSON serialisiert ein Modell) — hier ist Python Primärsprache

Code-Anker in jc/jce: `sst/dsl/DslComparatorDef` (DSL als reine Daten im Modell, `JsonFieldDescriptor.java:48/243`, `JsonModelDescriptorDefinition.java:78-81`), `SortNodesCommand` konsumiert den Comparator; `EditStringEvaluator` (bewusst restricted: „nothing that executes code“); `ValidationRunner.addContributor:70` / `EditValidationRunner` (Contributor-API, Trigger `JsonEditServer.validate :263-266`); `TypeParserService` löst EditNodes gegen `JsonModelDescriptor` auf.

| Use-Case | Nutzen | Modus | Code-Anker / Vorbild |
|---|---|---|---|
| SST-DSL erweitern: Python als Query-/Filter-/Transform-/Keyfn-Provider statt der 4 hartkodierten fns (`lower/upper/len/abs`) | **sehr hoch** | Subprozess (JSON in/out über `SstNode`) oder embedded GraalPy | `DslComparator.parseLevel:66-75`, `SstNode.java:37` („no classes loaded“) |
| Python-Validatoren gegen Modell/Instanz (ontologische/statistische Konsistenz, nicht nur Syntax) | **sehr hoch** | Subprozess, Diagnostics als JSON zurück | Contributor-API `ValidationRunner:70`, `EditValidationRunner`; Vorbild SysML-v2-API + Jupyter, ASAM ODS pyHQL |
| Reichere editString-Templates (Jinja2 statt restricted `${field}|filter`) | hoch | Subprozess mit JSON-Payload | `EditStringEvaluator` javadoc ~Z41 |
| Codegen/Transformation großer Modelle (pandas/NumPy auf exportiertem JSON, Jinja2-Templates) | **sehr hoch** | Subprozess/CI oder REST | EMF Cloud emfjson, SysML-v2-Pilot, OpenAPI-Generator-Templates |
| Interaktives In-Editor-Scripting gegen die Java-Modell-API | mittel | embedded GraalPy (EASE/python4capella-Vorbild; Jython tot) | Eclipse EASE, labs4capella |

**Faustregel B:** datenlastig (>10k Elemente, Statistik, ML-Anbindung) → CPython-Subprozess oder REST; interaktives In-App-Scripting → GraalPy-embedded. Reines CRUD auf kleinen JSON-Modellen → Python bringt nichts.

## 11. Konkurrenz & Impact (Analyse 2026-12-07)

### 11.1 Konkurrenz JSON-Editoren mit API

VSCode/Theia/Monaco (LSP + JS-API; Python nur indirekt via Tasks), josdejong/jsoneditor (JS-API), Postman/Bruno/Hoppscotch/Insomnia (API-Clients, CLI, JS-Skripte), JSON-MCP-Server (JSON-RPC stdio, Spec 2026 gereift), check-jsonschema/quicktype/datamodel-code-generator (Python-CLI), jq/fx/yq. **Kernerkenntnis:** GitHub-Suche `language:Java "json editor server" REST API` → 0 Treffer; alle Desktop-Editoren sind Electron/TS oder Eclipse-Plugins. Die Nische „lokaler Java/Swing-Editor mit eingebettetem JSON-Edit-Server + Python-Hooks“ ist **unbesetzt**.

### 11.2 Konkurrenz MDE mit JSON + Python

SysML v2 Pilot (JSON standardisiert seit OMG-Adoption 21.07.2025, Jupyter-Kernel + REST — Server/PoC, kein lokaler Editor), EMF Cloud emfjson (REST Model Server, Web-Fokus, XMI), EASE/python4capella (embedded Python in Eclipse-RCP, XMI), Node-RED (Flows als JSON + Python via exec — am nächsten dran, aber Runtime-Plattform), Langium/Xtext headless LSP, OpenAPI/AsyncAPI-Tooling, ASAM ODS pyHQL (REST), pyecore (XMI-primär). **Lücke:** leichtgewichtiges, offline, JSON-natives, Python-gehaktes Modellierungswerkzeug existiert nicht.

### 11.3 Eigene Feature-Matrix (jc+jce+wjj) und Lücken

Umgesetzt + getestet: JsonEditServer (12 Ops, in-process), SST über beide Layer, SST-DSL, editString-Templates, zweistufige Validatoren (Contributor-API), WoodProvider/`_woodModel`, Harness, Model-View, Diff, Undo/Redo, Bundle-Sessions. **Fehlt:** REST/HTTP-Server, LSP, Fremdsprachen-Bindings, Web-Frontend, Kollaboration, durchgängiges file:line in Diagnostics (nur Parse-Fehler liefern `[line:col]`).

### 11.4 Impact-Bewertung dieser Lösung

| Lücke | Konkurrenz-Deckung | Impact |
|---|---|---|
| REST/HTTP für JSON-Editing lokal | nur MCP-Inseln (TS/Python) und EMF Cloud (Web/XMI) | **hoch** — echte Lücke, Positionierung „offline, lokal, localhost-REST“ |
| Python-Hooks first-class | nirgendwo (VSCode nur Tasks, Node-RED nur exec) | **hoch** — `_woodScript` + Subprozess/JPype als Alleinstellungsmerkmal |
| JSON-native Modellierung (NEMF) ohne Metamodell-Overhead | SysML v2/EMF brauchen Metamodell + Server | **hoch im NEMF-Betrieb** — SST-DSL + Python-Validatoren als leichte Alternative |
| LSP / file:line in Diagnostics | VSCode/Theia/GLSP haben es | mittel — später optional für IDE-Integration |

**Fazit:** Bei normaler JSON-Editierung ist der Impact mittel (Konkurrenz mit CLI/LSP reicht), im NEMF-Modellierungsbetrieb **hoch** — genau dort ist die Kombination lokaler Java-Editor + localhost-REST + Python-Hooks 2026 konkurrenzarm.

---

## 12. Erweiterung: Python-seitiger Whitelist-Build einer Modellierung (NEMF) — Laufzeit Python, Oberfläche wjj (Konzeptskizze 2026-12-07)

**Idee:** Nicht Java-Annotationen definieren das Modell, sondern **Python-Klassen** (pydantic/dataclasses/attrs). Sie exportieren dieselbe Description-JSON, die jc/jce heute als `_woodModel` lesen; jce bleibt Master/Validator, wjj die Swing-Oberfläche, die **Python-Runtime** rechnet (Rechenkern = Python-Calculators analog zum Java-Harness `src_jh/.../Calculator+Builder+Registry`).

### 12.1 Austauschformat: JSON-Description in beide Richtungen

| Java-Seite (heute) | Python-Äquivalent | Austausch |
|---|---|---|
| `@JsonClass`/`@JsonField` (`model/item/`) | pydantic `BaseModel` / dataclasses / attrs | JSON Schema (bidirektional: `datamodel-code-generator` Java→pydantic, quicktype pydantic→Java) |
| `JsonModelDescriptor` als Registry (`model/descriptor/`) | pydantic-Modul exportiert sich selbst als Descriptor | die `_woodModel`-Description-JSON (gleiche Datei) |
| `JsonModellClassBuilder`/`BuilderService` (`model/JsonModellClassBuilder.java:36`) | pydantic-Validierung selbst (`model_validate(json)`) | JSON |
| `DslComparatorDef` als reine Daten („no classes or jars are loaded“) | Python-Dict/Literal mit `spec`-String | JSON im Modell |

Kern: Weil das Modell auf Java-Seite bereits als **Daten** (Description-JSON) geführt wird, braucht jce serverseitig kaum Änderungen — Python liefert die Description, jce konsumiert sie wie eine Java-annotierte. Umgekehrt kann jce die Whitelist (erlaubte Typ-/Feldnamen, DSL-Specs) als `_woodModel`-JSON an Python zurückspielen.

### 12.2 Architektur

```
wjj (Swing-Oberfläche)
  │  localhost-REST (§3)  oder  JPype in-process (§4.1)
  ▼
jce JsonEditServer (Sessions, Edit, Undo, Validation — Master)
  │  _woodModel-Description (JSON, von Python gebaut) + _woodScript (§5)
  ▼
Python-Runtime: pydantic-Modelle (Whitelist) + Rechenkern
  (Subprozess JSON-Lines empfohlen; JPype/GraalPy nur trusted)
```

- **Modell-Definition:** Python (pydantic) → Description-JSON → jce lädt als Descriptor; `EditValidationRunner`-Contributoren validieren Instanzen gegen das Python-gebaute Modell.
- **Rechenkern in Python:** Calculator-Registry als Python-Modul; Aufruf als Subprozess (untrusted-sicher, pandas/NumPy verfügbar) oder JPype (trusted, µs). wjj zeigt nur Ergebnisse an.
- **Laufzeit-Modi je Use-Case:** interaktives Editieren → REST/lokaler Subprozess; datenlastige Kerne → CPython-Subprozess; trusted Inline-Checks → GraalPy.

### 12.3 Bewertung

**Dafür:** ein Modell, zwei Sprachen (JSON-Description geteilt); pydantic ist De-facto-Standard und validiert nebenbei; JSON Schema als neutrales Zwischenformat (kein JPype nötig für reines Modell); Python-Rechenkerne bekommen sofort NumPy/pandas/SciPy (Harness-Rechenlogik auslagerbar); Whitelist-Semantik in Python natürlicher (Name-Sets statt Annotation-Scan).

**Dagegen/Risiken:** zwei Laufzeiten (Java-UI + Python-Runtime) → Versionierung, Deployment, Cross-Prozess-Debugging; JPype/GraalPy bringen JVM-Shutdown-/GIL-Thematik; JSON-Serialisierung pro Aufruf kostet Latenz vs. in-process Java-Calculators; Typsicherheit ohne Codegen-Schritt leidet.

**Fazit:** machbar mit minimalem jce-Eingriff (Description-JSON ist schon das Austauschformat). Erster Schritt: **pydantic→Description-Exporter** + **Python-Calculator-Registry als Subprozess-Hook** — abgedeckt durch `server/rest` (§3), `python_api` (§4) und `_woodScript` (§5).

---

## 13. Verifizierte Code-Anker (rewisp search_source, 2026-12-07)

Alle Stellen per rewisp in jce/jc geprüft (File:Line):

**REST-Schicht (jce `server/`):** `JsonEditDriver.java:18` (Interface, 12 Ops; `validate` bei `:109`) · `JsonEditServer.java:40` (`implements JsonEditDriver`; `synchronized validate` bei `:263`) · `JsonEditException`/`JsonEditErrorType` (Fehlermodell → HTTP-Mapping §3.2)

**Script-Hook (jce `editor/`):** `HistoryManager.java:23`, `fireHistoryEvent` bei `:106/129/152/175/209` (CMD_EXECUTED/UNDONE/REDONE/…) · `EditValidationRunner.java:25`, `addContributor :42` (Python-Validator-Andockpunkt) · `EditStringEvaluator.java:41` (restricted Templates)

**Meta-Key `_woodScript` (analog `_woodModel`):** jc `JsonTerms.java:62` (`TERM_WOOD_MODEL`) · jce `JsonTreeConverter.java:458` `isMetadataKey` (`:463`, Aufruf `:394`) · `EditTreeWriter.java:91` `writeWoodModel` (Aufruf `:80`) · `EditTree.java:1278` `setJsonModelDescriptor` (`JsonTreeConverter.java:107/193`) · `adoptMetaDescriptorIfDescription` `JsonTreeConverter.java:78` (`EditBundle.java:89/138`)

**Modell/DSL (jc — Basis für §12 Python-Whitelist-Build):** `model/JsonModelDescriptor.java:47` · `model/JsonModel.java:606` `newJsonReflect(Class)` (Java→Descriptor per Reflection; Python-Analogon: pydantic→Description-Export) · `model/descriptor/JsonModelDescriptorAsFile.java:19` · `item/builder/BuilderService.java:42` (Modell→Objekt; Python: `model_validate`) · `sst/SstNode.java:31` (Query-Sicht, Python-Bridge-Ziel) · `sst/dsl/DslComparatorDef.java:32` (registriert in `model/descriptor/def/JsonModelDescriptorDefinition.java:81`) · `validation/model/ValidationRunner.java:38`

**Edit-Layer (jce):** `EditTree.java:33` · `TypeParserService.java:54` (Modell→Instanz, SOFT/HARD)


---

## 14. Python-Builder-Bibliothek (`jce_model_import`) — Java deserialisiert, Python baut echte Objekte (Konzept 2026-12-10, **umgesetzt v1** auf `feature/python-api`: `python_api/resources/python/jce_model_import.py` + `tests/test_model_import.py`, 14 pytest, Round-trip gegen `jce_model_export`)

**Kernidee (abgestimmt):** jc/jce bleiben Master/Validator — Parse, Link-Auflösung (`_woodLink` über Provider/Bundles), Wood-IDs und Validierung laufen in der JVM. Die Python-Bibliothek bekommt das **validierte, typisierte JSON** (per REST §3 oder JPype §4.1) plus die Description-JSON und baut daraus **echte Python-Konstrukte** (pydantic `BaseModel`-Instanzen via `create_model`/`type()` + `model_validate`). Ergebnis ist kein JPype-Proxy, sondern ein natives Python-Objekt, das in Python weiterverarbeitet und zurückserialisiert werden kann.

**Schnitt:** Java = Deserialisierungsvorgang (Parse+Resolve+Validate); Python = Objektbau (Builder). Damit ist die Deserialisierung von Java *unabhängig* bis auf genau diesen Vorgang — die Laufzeit des Ergebnisses ist reines Python.

### 14.1 API-Skizze (symmetrisch zum bestehenden Export `jce_model_export.py` §12)

```python
import jce_model_import as imp

spec   = imp.load_description("pyconfig_description.json")   # Description-JSON -> ModelSpec
classes = imp.build_classes(spec)                                # typeName -> pydantic class (gecached)
obj    = imp.deserialize(payload_json, spec)                   # model_validate -> echtes Python-Objekt
json2  = imp.serialize(obj)                                      # Round-trip zurueck an jce zum Speichern
```

- Payload-Quelle v1: REST/JPype (Java hat geparst+validiert). Fallback ohne JVM (später): Description + rohes JSON direkt in Python — dann ohne Link-Auflösung, reine Whitelist.
- Class-Cache: Key = Modell-Name + Hash der Description (sonst erzeugt jeder Aufruf neue Klassen).

### 14.2 Abgrenzung zum bestehenden Export

| Richtung | Modul | Mechanismus |
|---|---|---|
| Python -> Description-JSON (Modell definieren) | `jce_model_export.py` (bestehend, §12) | pydantic `BaseModel` -> `export_description` |
| Description+JSON -> Python-Objekt (Deserialisieren) | `jce_model_import.py` (neu, dieser Abschnitt) | `load_description` + `build_classes` + `model_validate` |

### 14.3 Typ-Mapping und Dokumentation der Grenzen

- Mapping jc <-> Python wie im Export: `String`/`long`/`double`/`boolean`, FQCN <-> `module.Qualname`, `array`/`list` -> `list[X]`; `dict` degradiert (jc `JsonCollectionType` kennt kein Map — Prototyp-Limitation, im Export dokumentiert, hier gespiegelt).
- Meta-Keys (`_woodObjectId`, `_woodLink`, `_woodProviders`, `_woodDefinitions` …) bleiben beim Java-Parse gecaptured und werden beim Round-trip vom Java-Writer wieder geschrieben; Python sieht sie nicht als Felder (Meta-Guard, siehe jce `EditNode.hasMetaAncestor`/`JsonTerms.isWoodMetaTerm`).

### 14.4 Beispiel: bestehendes AppConfig-Modell (jc `de.jare.jsonconfig`) als Python-Klassen nachgebaut

Java-Vorlage: jc `src/de/jare/jsonconfig/item/` — `ConfigRoot{ String[] comments, ConfigLogging mainLogging, List<ConfigProfile> profiles }`, `ConfigLogging{ String level, String path }`, `ConfigProfile{ comments, profile, ConfigProfileType type, profileLogging, List<ConfigFeature> features }`, `ConfigFeature{ featureLogging, feature, comments, JsonInstance<String> settings, JsonInstance<String[]> labels, JsonInstance<Boolean> enablements }`, Enum `ConfigProfileType{ NONE, DEV, TEST, PREPROD, PROD }`.

Python-Äquivalent (Zielbild des Imports, identische Description-Namen):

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

Hinweis: `JsonInstance<String>` (Map-Werte in jc) mappt auf python `dict[str, X]` — im Export als Limitation dokumentiert, hier als `dict` modelliert.

### 14.5 Umsetzungsplan (Reihenfolge)

1. `jce_model_import.py`: `load_description` (Description-JSON parsen, validieren gegen Meta-Modell), `build_classes` (pydantic `create_model` pro describedType, Enum via `Literal`/Enum, Cache nach Description-Hash).
2. `deserialize(payload, spec)`: `model_validate` auf der Root-Klasse; Sammelfehler als `ValidationError` durchreichen.
3. `serialize(obj)`: `model_dump(mode="json")`; Feldreihenfolge + Meta-Keys bleiben Java-seitig erhalten.
4. Anbindung: v1 nur mit Java-Payload (REST §3 / JPype §4.1 — Java hat geparst/validiert); reiner Python-Pfad (ohne JVM) als v2, dann ohne Link-Auflösung.
5. Tests: `tests/test_model_import.py` — Round-trip Export->Import->Export (Description stabil), AppConfig-Beispiel oben gegen `sandbox`/Test-Fixture, Link-Felder als `dict` carried, Meta-Keys nicht als Felder.

### 14.6 Verifizierte Code-Anker für §14 (2026-12-10)

- Export (bestehend): jce `python_api/resources/python/jce_model_export.py` — `export_description :81`, `write_description :126`, `_field_type :49` (Mapping-Tabelle).
- Client-Brücken: `python_api/resources/python/jce_api.py` — `JceApi.connect :62` (JPype), `RestClient :152` (REST); `load_with_model :86` (serverseitiges Laden mit Descriptor).
- Java-Deserialisierung (Master): jc `item/builder/BuilderService.java:42` (Modell->Objekt), jc `model/JsonModel.java:606` `newJsonReflect`; jce `TypeParserService.java:54` (SOFT/HARD Parse), `JsonTreeConverter` `isMetadataKey`/`isWoodMetaTerm` (Meta-Keys), `EditNode.hasMetaAncestor` (Meta-Subtree exempt).
- Link/ID-Auflösung (bleibt Java): jce `EditBundle.resolveLink`, `EditLinkingSet` (`findLinkTarget`, `getUnmodifiableObjectIdMap`).
- Beispiel-Modell: jc `de/jare/jsonconfig/item/ConfigRoot|ConfigProfile|ConfigFeature|ConfigLogging|ConfigProfileType.java`, Definition `de/jare/jsonconfig/def/JsonConfigDefinition.java:113` (`configRoot = model.newJsonReflect(ConfigRoot.class)`).
- Konzept-Grundlage: §12 (Whitelist-Build), §13 (Anker), wjj `CONCEPT_ProjectImports.md` (Bundle/Project-Ebene für Szenario-Verlinkung).

### 14.7 Offene Punkte

- Soll `build_classes` pydantic `create_model` oder `dataclasses`/`attrs` als Default? (pydantic wegen `model_validate` + De-facto-Standard; attrs als schlanke Alternative.)
- Sollen Java-Annotated-Models (wie `JsonConfigDefinition`) zusätzlich per Reflection-Dump (Java -> Description) nach Python gespiegelt werden, oder genügt der Python-Defined-Export? (Empfehlung: beides, aber Python-Defined zuerst.)
- Sicherheitsmodell: reiner Python-Pfad (v2) nur für lokale, vertrauenswürdige Descriptions (kein Code-Exec — Description ist Daten, Klassen werden per `create_model` gebaut, nie `eval`).
