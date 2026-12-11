# Plan: Realisierung von REST + Python API + `_woodScript`-Hook (laut Konzept)

**Basis:** [CONCEPT_REST_Python_API.md](../konzepts/CONCEPT_REST_Python_API.md) (jce develop, `c9b1214`), verifizierte Anker in Konzept §13
**Branches:** `feature/rest-server`, `feature/python-api`, `feature/woodscript-hook` — **alle in develop gemergt** (rest `798c82a`, hook, python-api `1b3f264`)
**Regeln:** schrittweise coden → testen → committen; vor jedem Commit `git diff` prüfen; Edits wo sinnvoll via rewisp (REWRITE/TX); kein Push ohne Go; Doku auf develop, Features auf eigenen Branches.

---

## Phase 0 — Vorbereitung (develop)

- [x] Konzept reviewen/freigeben (erledigt — Konzept freigegeben, Branches gemergt)
- [x] jc-Abhängigkeit für `_woodScript`: `TERM_WOOD_SCRIPT` in jc `lang/JsonTerms.java:69` (neben `TERM_WOOD_MODEL`)

## Phase 1 — `feature/rest-server` (Konzept §3)

1. `de.jare.jsoncasted.server.rest.RestServer` — `com.sun.net.httpserver.HttpServer`, Bindung `127.0.0.1`, ephemeraler Port (`new InetSocketAddress("127.0.0.1", 0)`), Executor `newVirtualThreadPerTaskExecutor()`
2. `RestAuth` — Bearer-Token (pro Start generiert, via Env/Arg), Host-Header-Allowlist (DNS-Rebinding), `allowedRoots`-Containment aus `JsonEditServer` durchreichen
3. `RestRoutes` — 1:1 `JsonEditDriver` (Anker `JsonEditDriver.java:18`): `/sessions` POST/GET/DELETE, `/tree`, `/node/{id}`, `/search`, `/validate`, `/edit`, `/undo`, `/redo`, `/diff`, `/save`
4. `RestErrorMapper` — `JsonEditErrorType` → HTTP-Status + JSON-Body (`JsonEditServer.java:40`, Fehlermodell)
5. Tests: Handler-Unit-Tests ohne Port (Mock-Exchange), dann Integration mit ephemeralem Port; JSON über eigenen `JsonParser` (kein neues Dep)
6. Doku im Konzept §3 abhaken; Branch → PR/merge auf develop nach Review

## Phase 2 — `feature/woodscript-hook` (Konzept §5)

1. jc: `JsonTerms.TERM_WOOD_SCRIPT = "_woodScript"`
2. jce: `JsonTreeConverter.isMetadataKey` (`JsonTreeConverter.java:458/463`) um `_woodScript` erweitern; `EditTreeWriter.writeWoodModel`-Pendant (`EditTreeWriter.java:91`) für `_woodScript`; `EditTree` Feld+Getter/Setter neben `setJsonModelDescriptor` (`EditTree.java:1278`)
3. `python_api.ScriptHook implements HistoryListener` — Anker `HistoryManager.fireHistoryEvent` (`:106/129/152/175/209`); Guards: Reentrancy-Flag + Depth-Limit (3) + origin=SCRIPT; Coalescing per Pfad + `javax.swing.Timer` trailing 300 ms + Max-Wait 2 s; Ausführung nie auf EDT (ExecutorService)
4. `python_api.PythonProcessBridge` — ProcessBuilder, JSON-Lines stdin/stdout, Worker-Pool 2–4, Heartbeat, Timeout (`timeoutMs`), Crash→Restart; one-shot `ScriptRunner` (analog `blender -b -P`)
5. `python_api.PythonScript` record (file, version, enabled, on[], debounceMs, timeoutMs) — aus `_woodScript` im Root
6. Skript-Edits nur als Commands mit origin=SCRIPT, gebündelt als eine Undo-Transaktion
7. Tests: Hook feuert bei CMD_EXECUTED, Debounce coalesct, Depth-Limit greift, Subprozess-Crash killt Editor nicht; Suite grün

## Phase 3 — `feature/python-api` (Konzept §4 + §12)

1. `python_api/resources/python/jce_api.py` — JPype-Client-Wrapper (`jpype.startJVM(classpath=…)`, `JsonEditServer`-Facade: load/tree/setValue/undo/save); Versionspinning dokumentieren (JPype-Wheel ↔ jce)
2. REST-Client-Beispiel für Python (`requests`) gegen Phase 1
3. §12 (Python-Whitelist-Build): pydantic→Description-Exporter als Python-Prototyp (Anker: `JsonModel.newJsonReflect` `JsonModel.java:606`, `BuilderService.java:42`, `DslComparatorDef.java:32`, `SstNode.java:31`); JSON Schema als bidirektionales Zwischenformat; Python-Calculator-Registry als Subprozess-Hook (Phase 2 wiederverwenden)
4. Optional embedded GraalPy nur für trusted Inline-Checks
5. Tests + Doku; Branch → develop

## Phase 4 — Integration & Doku

- [x] jce Doku (`docs/`) um REST/Python-API-Abschnitt ergänzen; Querverweis wjj (Oberfläche) ↔ jce (Server) (erledigt — README-Abschnitt REST/Python-API + Konzept §3-5)
- [x] optionale LSP-Schnittstelle vormerken (Konzept §11.4, Impact mittel — später) (vorgemerkt — Konzept §11.4)
- [x] file:line in Diagnostics vormerken (Lücke aus §11.3) (vorgemerkt — Konzept §11.3)

## Abnahmekriterien

- REST: alle 12 Driver-Ops über localhost erreichbar, Token+Host-Check aktiv, Doku-Beispiele (curl) laufen
- Hook: `_woodScript` in einer JSON-Datei → Skript läuft debounced nach Edit, Ergebnis im Editor-Status, kein EDT-Freeze, kein Endlos-Loop (Depth-Limit greift im Test)
- python_api: `jce_api` per JPype aus externem Python nutzbar (Beispiel aus Konzept §4.1 läuft)
- alle Suiten grün (jce + jc + wjj), `git diff` vor jedem Commit geprüft
