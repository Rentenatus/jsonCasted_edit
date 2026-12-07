# Konzept: REST- und Python-API für jsonCasted_edit (jce) — `server/rest`, `python_api`, `_woodScript`-Hook

**Status:** Konzept (approved direction), noch nicht umgesetzt
**Basis:** `de.jare.jsoncasted.server.JsonEditServer` (bestehendes In-Process-API), Recherche 2026-12-07 (4 Agenten: Code-Architektur, REST-Optionen, Python-Bridge, Hook-Design) + Blender-`bpy`-Muster als Geschmacksmuster
**Querverweise:** [CONCEPT_OnTheFlyParser.md](CONCEPT_OnTheFlyParser.md) (jce), jc `docs/JSON_CASTED.md`, wjj `docs/koncepts/CONCEPT_ModelView.md` (Meta-Key-Muster `_woodModel`), wjj `docs/koncepts/CONCEPT_ObjectPane_WoodLinks.md` §11.5 (Overlay/Hook-Muster)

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
