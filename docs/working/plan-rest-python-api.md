# Plan: Implementation of REST + Python API + `_woodScript` hook (per concept)

**Basis:** [rest-python-api.md](../concepts/rest-python-api.md) (jce develop, `c9b1214`), verified anchors in concept §13
**Branches:** `feature/rest-server`, `feature/python-api`, `feature/woodscript-hook` — **all merged into develop** (rest `798c82a`, hook, python-api `1b3f264`)
**Rules:** code step by step → test → commit; check `git diff` before every commit; edits via rewisp where sensible (REWRITE/TX); no push without go-ahead; docs on develop, features on their own branches.

---

## Phase 0 — preparation (develop)

- [x] review/approve the concept (done — concept approved, branches merged)
- [x] jc dependency for `_woodScript`: `TERM_WOOD_SCRIPT` in jc `lang/JsonTerms.java:69` (next to `TERM_WOOD_MODEL`)

## Phase 1 — `feature/rest-server` (concept §3)

1. `de.jare.jsoncasted.server.rest.RestServer` — `com.sun.net.httpserver.HttpServer`, binding `127.0.0.1`, ephemeral port (`new InetSocketAddress("127.0.0.1", 0)`), executor `newVirtualThreadPerTaskExecutor()`
2. `RestAuth` — bearer token (generated per start, via env/arg), host-header allowlist (DNS rebinding), pass through the `allowedRoots` containment from `JsonEditServer`
3. `RestRoutes` — 1:1 `JsonEditDriver` (anchor `JsonEditDriver.java:18`): `/sessions` POST/GET/DELETE, `/tree`, `/node/{id}`, `/search`, `/validate`, `/edit`, `/undo`, `/redo`, `/diff`, `/save`
4. `RestErrorMapper` — `JsonEditErrorType` → HTTP status + JSON body (`JsonEditServer.java:40`, error model)
5. Tests: handler unit tests without a port (mock exchange), then integration with an ephemeral port; JSON via the own `JsonParser` (no new dep)
6. tick off the docs in concept §3; branch → PR/merge to develop after review

## Phase 2 — `feature/woodscript-hook` (concept §5)

1. jc: `JsonTerms.TERM_WOOD_SCRIPT = "_woodScript"`
2. jce: extend `JsonTreeConverter.isMetadataKey` (`JsonTreeConverter.java:458/463`) with `_woodScript`; `EditTreeWriter.writeWoodModel` analogon (`EditTreeWriter.java:91`) for `_woodScript`; `EditTree` field+getter/setter next to `setJsonModelDescriptor` (`EditTree.java:1278`)
3. `python_api.ScriptHook implements HistoryListener` — anchor `HistoryManager.fireHistoryEvent` (`:106/129/152/175/209`); guards: reentrancy flag + depth limit (3) + origin=SCRIPT; coalescing per path + `javax.swing.Timer` trailing 300 ms + max-wait 2 s; execution never on the EDT (ExecutorService)
4. `python_api.PythonProcessBridge` — ProcessBuilder, JSON-Lines stdin/stdout, worker pool 2–4, heartbeat, timeout (`timeoutMs`), crash→restart; one-shot `ScriptRunner` (analog `blender -b -P`)
5. `python_api.PythonScript` record (file, version, enabled, on[], debounceMs, timeoutMs) — from `_woodScript` in the root
6. Script edits only as commands with origin=SCRIPT, bundled as one undo transaction
7. Tests: hook fires on CMD_EXECUTED, debounce coalesces, depth limit applies, subprocess crash does not kill the editor; suite green

## Phase 3 — `feature/python-api` (concept §4 + §12)

1. `python_api/resources/python/jce_api.py` — JPype client wrapper (`jpype.startJVM(classpath=…)`, `JsonEditServer` facade: load/tree/setValue/undo/save); document version pinning (JPype wheel ↔ jce)
2. REST client example for Python (`requests`) against phase 1
3. §12 (Python whitelist build): pydantic→description exporter as a Python prototype (anchors: `JsonModel.newJsonReflect` `JsonModel.java:606`, `BuilderService.java:42`, `DslComparatorDef.java:32`, `SstNode.java:31`); JSON Schema as a bidirectional intermediate format; Python calculator registry as a subprocess hook (reuse phase 2)
4. Optional embedded GraalPy only for trusted inline checks
5. Tests + docs; branch → develop

## Phase 4 — integration & docs

- [x] extend the jce docs (`docs/`) with a REST/Python-API section; cross-reference wjj (surface) ↔ jce (server) (done — README section REST/Python-API + concept §3-5)
- [x] note the optional LSP interface (concept §11.4, impact medium — later) (noted — concept §11.4)
- [x] note file:line in diagnostics (gap from §11.3) (noted — concept §11.3)

## Acceptance criteria

- REST: all 12 driver ops reachable via localhost, token+host check active, doc examples (curl) run
- Hook: `_woodScript` in a JSON file → script runs debounced after edits, result in the editor status, no EDT freeze, no endless loop (depth limit applies in the test)
- python_api: `jce_api` usable via JPype from external Python (the example from concept §4.1 runs)
- all suites green (jce + jc + wjj), `git diff` checked before every commit
