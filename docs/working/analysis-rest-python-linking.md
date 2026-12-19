# Analysis: current state of REST / Python API / linking (verified against code, 2026-12-11)

**Occasion:** the concept `docs/concepts/rest-python-api.md` still carries the status "not implemented" — that is **outdated**. This analysis verifies every anchor against jc/jce/wjj develop and lists what actually exists.

**Suites (all green, fresh run):** jc 257/257 · jce 287/287 · wjj 296/296

---

## 1. Verified code anchors (concept §13/§14 vs. actual)

### jc (`git_jsonCasted` develop)

| Concept anchor | Actual | Status |
|---|---|---|
| `JsonTerms.java:62` TERM_WOOD_MODEL | `lang/JsonTerms.java:62` ✓ (path refined: `lang/`) | ✓ |
| — | `TERM_WOOD_SCRIPT = "_woodScript"` **already exists** `lang/JsonTerms.java:69`; `isWoodMetaTerm` `:89-96` covers all meta keys | ✓ phase 0 done |
| `TERM_WOOD_LINK` / `TERM_WOOD_OBJECT_ID` | `lang/JsonTerms.java:39` / `:32` ✓ | ✓ |
| `JsonModel.java:606` newJsonReflect | ✓ (further overloads :619-:708) | ✓ |
| `BuilderService.java:42` | `item/builder/BuilderService.java:42` ✓ | ✓ |
| `DslComparatorDef.java:32` / `parseLevel` | `sst/dsl/DslComparatorDef.java:32` ✓ | ✓ |
| `SstNode.java:31` | `sst/SstNode.java` ✓ | ✓ |
| `model/JsonModelDescriptor.java:47` | lives under `model/descriptor/JsonModelDescriptor.java` (path drift) | ✓ |
| `ValidationRunner.java:70` addContributor | `validation/model/ValidationRunner.java:56` (line drift) | ✓ |
| jsonconfig example | `de/jare/jsonconfig/item/ConfigRoot\|ConfigProfile\|ConfigFeature\|ConfigLogging\|ConfigProfileType.java` + `def/JsonConfigDefinition.java:113` ✓ | ✓ |

### jce (`git_jsonCasted_edit` develop)

| Concept anchor | Actual | Status |
|---|---|---|
| `JsonEditDriver.java:18` (12 ops) | `server/JsonEditDriver.java:18` ✓ | ✓ |
| `JsonEditServer.java:40/:263` | `server/JsonEditServer.java:40` implements, `validate` `:263` ✓ | ✓ |
| `checkContainment :433` | `JsonEditServer.java:395` (drift) | ✓ |
| `JsonTreeConverter.isMetadataKey :458/463` | `:629` — **incl. `TERM_WOOD_SCRIPT` `:635`** ✓ | ✓ |
| `EditTreeWriter.writeWoodModel :91` | `:81` call / `:96` method; `_woodScript` writer `:628-630` ✓ | ✓ |
| `EditTree.setJsonModelDescriptor :1278` | ✓ | ✓ |
| `HistoryManager.fireHistoryEvent :106...` | lives under `editor/events/HistoryManager.java` (path drift) | ✓ |
| `EditValidationRunner.addContributor :42` | `editor/core/validation/EditValidationRunner.java` (path drift) | ✓ |
| `TypeParserService.java:54` | ✓ | ✓ |
| `EditBundle.resolveLink` | `editor/core/EditBundle.java:368` ✓ | ✓ |

**Conclusion anchors:** all exist; only package paths/line numbers have drifted (the code has grown). The concept should be updated at some point.

---

## 2. What is already implemented (plan phases 1–3)

- **Phase 1 REST complete** — commit `798c82a`: `server/rest/` = `RestServer` (161 lines), `RestRoutes` (311), `RestAuth` (114), `RestErrorMapper` (63), `RestJson` (341), `RestResponse` (20); jdk.httpserver, 0 new deps. Tests `RestRoutesTestNG` + `RestServerIntegrationTestNG` in `test_assets/jce_testng.xml:66-67`. License header EPL-2.0 in `20a3fb9` (Java part fully EPL; `python_api` deliberately MIT).
- **Phase 2 hook complete** — `python_api/`: `ScriptHook` (188), `PythonProcessBridge` (189), `PythonScript` (137), `ScriptRunner` (24); `_woodScript` in `isMetadataKey` + `EditTreeWriter`; `ScriptHookNGTest` in suite `:68`; Python E2E `tests/test_hook_e2e.py`, `test_woodscript_protocol.py`.
- **Phase 3 Python client/export complete** — `resources/python/`: `jce_api.py` (JPype + REST client), `jce_model_export.py` (pydantic → description), `woodscript_example.py`, 7 pytest files, **42 pytest tests, coverage jce_api 99 % / jce_model_export 100 %** (`54723ba`); `.pytest_cache/lastfailed` empty = last run green. Installation for third parties: pyproject + `install.sh/.bat`, `run_rest_server.sh/.bat` (`767a7fc`).

## 3. Linking state (edit layer)

- `EditBundle.resolveLink(String)` `EditBundle.java:368` — cross-bundle `bundleName::id`/`item::id` links.
- `EditLinkingSet` (`editor/core/EditLinkingSet.java`): `findObjectById :152`, `findLinkTarget :164`, `registerObject :175`, `registerLink :190`, `registerLinkReference :239`, `getReferencesTo :284`, `hasReferencesTo :298`, `getUnconnectedLinks :73`.
- `EditNodeObject` carries the `|linkTarget` attribute (`:467`, read `:500-502`) — link stubs in the tree (wjj `6f6f726`, link color turquoise).
- wjj: bundle import wiring phases 3/4 on `feature/project-imports` (merged into develop `e359453`).

## 4. Open gaps (what is still missing from plan/concept)

1. **§14 `jce_model_import.py`** — does NOT exist (only `jce_model_export.py`). Missing: `load_description`, `build_classes` (pydantic `create_model`, cache by description hash), `deserialize` (`model_validate`), `serialize` (`model_dump`), `tests/test_model_import.py` (round-trip export→import→export, AppConfig example, meta keys not as fields).
2. Update the concept status line + anchor paths (see §1).
3. Linking extension: test gap deliberately open (user wants to test later).

## 5. Next implementation step

§14 in `feature/python-api`: `jce_model_import.py` + pytest round-trip against `jce_model_export.py` + AppConfig fixture; then update the concept docs.
