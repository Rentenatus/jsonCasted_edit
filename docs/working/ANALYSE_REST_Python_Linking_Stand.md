# Analyse: Ist-Stand REST / Python-API / Linking (verifiziert gegen Code, 2026-12-11)

**Anlass:** Konzept `docs/concepts/CONCEPT_REST_Python_API.md` trägt noch Status „nicht umgesetzt" — das ist **veraltet**. Diese Analyse verifiziert jeden Anker gegen jc/jce/wjj develop und listet, was tatsächlich schon existiert.

**Suites (alle grün, frischer Lauf):** jc 257/257 · jce 287/287 · wjj 296/296

---

## 1. Verifizierte Code-Anker (Konzept §13/§14 vs. Ist)

### jc (`git_jsonCasted` develop)

| Konzept-Anker | Ist | Status |
|---|---|---|
| `JsonTerms.java:62` TERM_WOOD_MODEL | `lang/JsonTerms.java:62` ✓ (Pfad präzisiert: `lang/`) | ✓ |
| — | `TERM_WOOD_SCRIPT = "_woodScript"` **existiert bereits** `lang/JsonTerms.java:69`; `isWoodMetaTerm` `:89-96` deckt alle Meta-Keys ab | ✓ Phase 0 erledigt |
| `TERM_WOOD_LINK` / `TERM_WOOD_OBJECT_ID` | `lang/JsonTerms.java:39` / `:32` ✓ | ✓ |
| `JsonModel.java:606` newJsonReflect | ✓ (weitere Overloads :619-:708) | ✓ |
| `BuilderService.java:42` | `item/builder/BuilderService.java:42` ✓ | ✓ |
| `DslComparatorDef.java:32` / `parseLevel` | `sst/dsl/DslComparatorDef.java:32` ✓ | ✓ |
| `SstNode.java:31` | `sst/SstNode.java` ✓ | ✓ |
| `model/JsonModelDescriptor.java:47` | liegt unter `model/descriptor/JsonModelDescriptor.java` (Pfad-Drift) | ✓ |
| `ValidationRunner.java:70` addContributor | `validation/model/ValidationRunner.java:56` (Zeilen-Drift) | ✓ |
| jsonconfig-Beispiel | `de/jare/jsonconfig/item/ConfigRoot\|ConfigProfile\|ConfigFeature\|ConfigLogging\|ConfigProfileType.java` + `def/JsonConfigDefinition.java:113` ✓ | ✓ |

### jce (`git_jsonCasted_edit` develop)

| Konzept-Anker | Ist | Status |
|---|---|---|
| `JsonEditDriver.java:18` (12 Ops) | `server/JsonEditDriver.java:18` ✓ | ✓ |
| `JsonEditServer.java:40/:263` | `server/JsonEditServer.java:40` implements, `validate` `:263` ✓ | ✓ |
| `checkContainment :433` | `JsonEditServer.java:395` (Drift) | ✓ |
| `JsonTreeConverter.isMetadataKey :458/463` | `:629` — **inkl. `TERM_WOOD_SCRIPT` `:635`** ✓ | ✓ |
| `EditTreeWriter.writeWoodModel :91` | `:81` Aufruf / `:96` Methode; `_woodScript`-Writer `:628-630` ✓ | ✓ |
| `EditTree.setJsonModelDescriptor :1278` | ✓ | ✓ |
| `HistoryManager.fireHistoryEvent :106...` | liegt unter `editor/events/HistoryManager.java` (Pfad-Drift) | ✓ |
| `EditValidationRunner.addContributor :42` | `editor/core/validation/EditValidationRunner.java` (Pfad-Drift) | ✓ |
| `TypeParserService.java:54` | ✓ | ✓ |
| `EditBundle.resolveLink` | `editor/core/EditBundle.java:368` ✓ | ✓ |

**Fazit Anker:** alle existieren; nur Paket-Pfade/Zeilennummern sind gedriftet (Code ist gewachsen). Konzept sollte bei Gelegenheit nachgezogen werden.

---

## 2. Was bereits umgesetzt ist (PLAN Phasen 1–3)

- **Phase 1 REST komplett** — Commit `798c82a`: `server/rest/` = `RestServer` (161 Z), `RestRoutes` (311), `RestAuth` (114), `RestErrorMapper` (63), `RestJson` (341), `RestResponse` (20); jdk.httpserver, 0 neue Deps. Tests `RestRoutesTestNG` + `RestServerIntegrationTestNG` in `test_assets/jce_testng.xml:66-67`. Lizenz-Header EPL-2.0 in `20a3fb9` (Java-Teil komplett EPL; `python_api` bewusst MIT).
- **Phase 2 Hook komplett** — `python_api/`: `ScriptHook` (188), `PythonProcessBridge` (189), `PythonScript` (137), `ScriptRunner` (24); `_woodScript` in `isMetadataKey` + `EditTreeWriter`; `ScriptHookNGTest` in Suite `:68`; Python-E2E `tests/test_hook_e2e.py`, `test_woodscript_protocol.py`.
- **Phase 3 Python-Client/Export komplett** — `resources/python/`: `jce_api.py` (JPype + REST-Client), `jce_model_export.py` (pydantic → Description), `woodscript_example.py`, 7 pytest-Dateien, **42 pytest-Tests, Coverage jce_api 99 % / jce_model_export 100 %** (`54723ba`); `.pytest_cache/lastfailed` leer = letzter Lauf grün. Installation für Dritte: pyproject + `install.sh/.bat`, `run_rest_server.sh/.bat` (`767a7fc`).

## 3. Linking-Stand (Edit-Schicht)

- `EditBundle.resolveLink(String)` `EditBundle.java:368` — cross-bundle `bundleName::id`/`item::id`-Links.
- `EditLinkingSet` (`editor/core/EditLinkingSet.java`): `findObjectById :152`, `findLinkTarget :164`, `registerObject :175`, `registerLink :190`, `registerLinkReference :239`, `getReferencesTo :284`, `hasReferencesTo :298`, `getUnconnectedLinks :73`.
- `EditNodeObject` trägt `|linkTarget`-Attribut (`:467`, gelesen `:500-502`) — Link-Stubs im Tree (wjj `6f6f726`, Linkfarbe türkis).
- wjj: Bundle-Import-Wiring Phase 3/4 auf `feature/project-imports` (in develop gemergt `e359453`).

## 4. Offene Lücken (was von Plan/Konzept noch fehlt)

1. **§14 `jce_model_import.py`** — existiert NICHT (nur `jce_model_export.py`). Fehlt: `load_description`, `build_classes` (pydantic `create_model`, Cache nach Description-Hash), `deserialize` (`model_validate`), `serialize` (`model_dump`), `tests/test_model_import.py` (Round-trip Export→Import→Export, AppConfig-Beispiel, Meta-Keys nicht als Felder).
2. Konzept-Statuszeile + Anker-Pfade aktualisieren (s. §1).
3. Linking-Erweiterung: Test-Lücke bewusst offen (User will später testen).

## 5. Nächster Umsetzungsschritt

§14 in `feature/python-api`: `jce_model_import.py` + pytest-Round-trip gegen `jce_model_export.py` + AppConfig-Fixture; danach Konzept-Doku nachziehen.
