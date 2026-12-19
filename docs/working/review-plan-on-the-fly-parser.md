# Review Plan: feature/OnTheFlyParser

**Branch:** `feature/OnTheFlyParser`
**Created on:** 2026-09-13
**Scope:** all commits from `main` to `feature/OnTheFlyParser` (20 commits, 35 files, +6871 lines)

> **State on develop (`834f2d8`, 2026-12-06):** this plan documents the branch state of
> 2026-09-13. On `develop`, the following are already fixed:
> - **A1-A4**: shared fields in `EditNodeAbstract` are `volatile` (`EditNodeAbstract.java:57-65`).
> - **B3/F3 + AP-3**: `computeHash()` includes `jsonType`/`jsonField` via instanceof (`EditNodeAbstract.java:501-523`).
> - **B4/G1/G2 + AP-14**: `testParseStateTransitions` asserts strict `ParseState.DONE`; jce suite 261/261 green.
> - **B5/AP-6**: no more hardcoded "ConfigRoot" in the parser (only a historical javadoc note in `EditNodeObject.java:38`).
> - **A6/A7 + AP-5**: synchronous `assignTypes*` calls removed (`EditTree.java:1295` comment); only `MoveNodeCommand` still uses `assignTypesForNode`.
> - **C1/AP-7**: `EditNodePropertyArr.tryAssignType` delegates to `super` (`EditNodePropertyArr.java:34-36`), fieldMap is used.
> - **E1-E3 + AP-9**: no more `System.out`/`System.err` in `core/` and `JsonTreeConverter`.
> - **D1/AP-10 (partially)**: `validation/` has 5 test classes; `CoreEditValidatorContributor` registers 8 validators.
> - **D2**: `validateWithoutModel`/`validateSubtreeWithoutModel` removed; a null descriptor is caught in `validate()` (`EditValidationRunner.java:59-85`).
> - **AP-1, AP-2, AP-14**: done (volatile fields, queue race addressed, test strict DONE).
> - **Still open on develop**: C2, C3, D3-D10, AP-8, AP-11, AP-12, AP-13, AP-15 (partially), AP-16 (docs), parts of G3/G4.
> - Line numbers in the findings (A1-G4) refer to the branch state and have shifted on develop.

---

## 1. Overview of the branch

### 1.1 What was implemented

The branch implements two parallel solutions for type assignment between the
`EditTree`/`EditNode` hierarchy and `JsonModelDescriptor`:

| System | Purpose | Trigger | Test coverage |
|--------|---------|---------|---------------|
| **On-the-Fly Parser** (lightweight) | incremental, asynchronous type parsing during editing | automatic on node changes via listener + thread pool | `TypeParserServiceNGTest` (10 tests, 1 fail) |
| **Validators world** (heavyweight) | comprehensive model validation with diagnostics | explicit call (before save/export) | **no tests** |

### 1.2 Commits at a glance

| Phase | Commit | Description |
|-------|--------|-------------|
| Phase 1 | `03781ac` | on-the-fly parser infrastructure (ParseState, EditStatus, fields) |
| Phase 4 | `32f6523` | threading initialization with thread pool |
| Phase 5 | `14aa6a9` | listeners for automatic parse-queue updates |
| Phase 6 | `5ad0c37` | parseNode() core logic in TypeParserService |
| Phase 7 | `70855fd` | integration — auto start/stop with EditTree |
| Test | `7d9f5e0` | TypeParserServiceNGTest |
| Fix | `4b6570a` | RejectedExecutionException in queue processor |
| Test fix | `edee2ea`-`111c893` | various test adjustments for race conditions |
| Feature | `9ab3e52` | auto-assign ConfigRoot type to root node |
| Optimization | `6447dfb` | getTypesContainingField uses fieldMap |
| Optimization | `2ab1f33` | EditNodeProperty.tryAssignType uses fieldMap |

### 1.3 Changed files (core)

```
src/de/jare/jsoncasted/editor/core/
├── EditNode.java                  (+38)   interface: tryAssignType default, deprecated constants
├── EditNodeAbstract.java          (+135)  parseState, lastParsedHash, computeHash, editTree ref
├── EditNodeObject.java            (+47)   tryAssignType, setName trigger
├── EditNodeProperty.java          (+119)  tryAssignType with fieldMap, setName/Type trigger
├── EditNodePropertyArr.java       (+56)   tryAssignType (array variant, without fieldMap)
├── EditStatus.java                (+209)  enum: STATELESS/OKAY/WARNING/ERROR
├── ParseState.java                (+236)  enum: NONE/EDITED/PENDING/DONE
├── EditTree.java                  (+387)  parseQueue, pendingNodes, parserService, assignTypes*
├── TypeParserListener.java        (+82)   interface for change notifications
├── TypeParserService.java         (+575)  core logic: thread pool, parseNode, tryInferParentTypes
└── validation/                    (+1393) 12 classes: validation framework (without tests)
```

---

## 2. Quality problems found (categorized)

### Category A: thread safety (critical)

| ID | File | Problem | Severity |
|----|------|---------|----------|
| A1 | `EditNodeAbstract.java:54-55` | `parseState` and `lastParsedHash` are plain fields, not `volatile`. Read/written by the UI thread and the parser thread. The concept requires `volatile` or `AtomicReference`. | High |
| A2 | `EditNodeObject.java:191` | `setJsonType()` is a plain assignment without `volatile`/`synchronized`. Parser thread and UI thread can write at the same time. The concept requires `synchronized` or `volatile`. | High |
| A3 | `EditNodeProperty.java:186` | `setJsonField()` likewise: plain assignment, not thread-safe. | High |
| A4 | `EditNodeProperty.java:194` / `EditNodeObject.java:145` | `setEditStatus`/`setEditMessage` also plain fields without synchronization. | Medium |
| A5 | `EditTree.java:962-971` | `addToParseQueue`: race between `pendingNodes.add()` and `parseQueue.add()` + `setParseState(PENDING)`. If the parser thread calls `removeFromPending` between these steps, a node can be lost. | High |
| A6 | `EditTree.java:771-784` | `setJsonModelDescriptor` calls `assignTypesFromModel()` synchronously (DFS on the UI thread) AND then starts the asynchronous parser. Double execution of the type assignment. | Medium |
| A7 | `EditNodeProperty.java:102-105` | `setName()` calls `tree.assignTypesForNode(this)` synchronously AND `notifyNodeNameChanged` (asynchronous via queue). Double execution. | Medium |

### Category B: logic errors & race conditions (critical)

| ID | File | Problem | Severity |
|----|------|---------|----------|
| B1 | `EditTree.java:814-825` | `markAllNodesAsEdited` marks all nodes as EDITED, but only `addToParseQueue(getRoot())` adds the root to the queue. Children are never queued individually. The parser only processes the root; children stay in state EDITED. | High |
| B2 | `TypeParserService.java:333-335` | `tryInferParentTypes` sets the parent type and re-queues the parent, but **not** the children. Children with an unchanged hash are skipped on the next parse (the hash only checks name/value/childCount, not parentType). The children's fields are not re-resolved. | High |
| B3 | `EditNodeAbstract.java:194-210` | `computeHash()` does NOT include `getJsonType()`/`getJsonField()` (required by the concept). When the parent type changes, the child's hash does not change → parse is skipped. | High |
| B4 | `TypeParserServiceNGTest.java:316` | `testParseStateTransitions` fails: "State should be DONE but found [EDITED]". The node stays stuck in EDITED because it is already in `pendingNodes` and `addToParseQueue` does not re-queue it. | High |
| B5 | `TypeParserService.java:313-324` | hardcoded type name `"ConfigRoot"` in the parser. Only works for `JsonConfigDefinition`, breaks with other models. | Medium |

### Category C: code duplication & inconsistency

| ID | File | Problem | Severity |
|----|------|---------|----------|
| C1 | `EditNodeProperty.java` vs `EditNodePropertyArr.java` | `tryAssignType` is nearly identical in both classes (~50 lines). `EditNodeProperty` uses fieldMap, `EditNodePropertyArr` does not. Inconsistent optimization. | Medium |
| C2 | `EditNodeProperty.java` vs `EditNodePropertyArr.java` vs `EditNodeObject.java` | three `tryAssignType` implementations with parallel structure (null checks, setEditStatus, setEditMessage). Could be extracted into a shared helper method. | Low |
| C3 | `EditStatus.java` vs `ParseState.java` | both enums are structurally identical (generated code). `get(String)` and `getByName(String)` overlap (getByName is a superset). Redundant API. | Low |

### Category D: validators framework (heavyweight)

| ID | File | Problem | Severity |
|----|------|---------|----------|
| D1 | all 12 validator classes | **no tests** for the whole validation framework (~1393 lines). | High |
| D2 | `EditValidationRunner.java:117-140` | `validateWithoutModel` / `validateSubtreeWithoutModel` are stubs returning empty results. The javadoc claims "limited validation". | Medium |
| D3 | `EditTreeModelConsistencyValidator.java:51,63-69` | dead variable `orphanedTypeNames` (never filled), empty loop over `getTypesKeys()`. | Medium |
| D4 | `EditTreeModelConsistencyValidator.java:78,85` | duplicate diagnostics for the same condition: `editnode.tree.orphaned.types` AND `editnode.tree.inconsistent` on the same node. | Low |
| D5 | `EditNodeTypeHierarchyValidator.java:43` | parameter `visitedTypes` is passed through the recursion but never read/written. Dead parameter. | Low |
| D6 | `EditNodeTypeHierarchyValidator.java:138,145,152` | `finally { visited.remove(typeName) }` is redundant because recursive calls work with copies of `visited`. Dead logic. | Low |
| D7 | all tree validators | no cycle guard for recursive node traversal. Cyclic node graph → `StackOverflowError`. | Medium |
| D8 | `ValidationContext.java` | `getPathString()` returns the path in reverse order (children before parents), contradicting the javadoc ("root to current node"). | Medium |
| D9 | `ValidationResult.java` | `getDiagnosticsByNode` returns a mutable `HashMap` (other getters return immutable lists). Inconsistent immutability contract. | Low |
| D10 | `ValidationResult.java` | `getInfoCount()` is missing (asymmetry to `getErrorCount`/`getWarningCount`). | Low |

### Category E: debug code & cleanup

| ID | File | Problem | Severity |
|----|------|---------|----------|
| E1 | `JsonTreeConverter.java:181` | `System.out.println("1 +++++++++++++++ " + jsonNode)` in production code. Debug output per JSON node. | Medium |
| E2 | `TypeParserService.java:239,257` | `System.err.println` for error logging. Should use proper logging. | Low |
| E3 | `TypeParserService.java:323` | `System.out.println("Assigned root type (ConfigRoot) to root node")` in production code. | Low |
| E4 | `EditNodePropertyFieldValidator.java:111-116` | type-compatibility check is commented out ("Future: check if propertyType matches"). | Low |

### Category F: documentation vs. implementation

| ID | File | Problem | Severity |
|----|------|---------|----------|
| F1 | `on-the-fly-parser.md:751` | the concept shows `getFieldPerceptive(fieldName)` in `EditNodeProperty.tryAssignType`. The method does not exist in `JsonTypeDescriptor`. The implementation only uses `getField()`. | Low |
| F2 | `on-the-fly-parser.md:663` | the concept shows `model.getTypesContainingField(node.getName())` as a method on `JsonModelDescriptor`. The implementation has this method in `TypeParserService` as a private method. | Low |
| F3 | `on-the-fly-parser.md:264-265` | the concept requires `getJsonType()` and `getJsonField()` in `computeHash()`. The implementation does not include them. | High (see B3) |
| F4 | `EditNode.java:198-203` | the `tryAssignType` default javadoc is in German, the rest is English. Inconsistent. | Low |
| F5 | `EditNode.java:202-207` | the `tryAssignType` default always returns `true`/OKAY. If a subclass forgets to override, type assignment is silently reported as successful. | Medium |

### Category G: test quality

| ID | File | Problem | Severity |
|----|------|---------|----------|
| G1 | `TypeParserServiceNGTest.java` | 1 of 10 tests fails (`testParseStateTransitions`). The test was adjusted several times (4 commits) instead of fixing the race condition. | High |
| G2 | `TypeParserServiceNGTest.java:147-148` | the test accepts `DONE || EDITED` as a valid final state. Hides the real problem. | Medium |
| G3 | test suite | tests have high timeouts (5-10 seconds) and are non-deterministic (async parser). Flake risk. | Medium |
| G4 | test suite | no tests for `EditNodeObject.tryAssignType`, `EditNodePropertyArr.tryAssignType`, `EditStatus`, `ParseState`, `EditNodeAbstract.computeHash`. | High |

---

## 3. Work packages (step by step)

Each work package can be done independently unless dependencies are explicitly named.
The order follows priority (critical bugs first).

---

### AP-1: establish thread safety of the node fields
**Priority:** critical
**Dependency:** none
**Affected files:**
- `EditNodeAbstract.java` (parseState, lastParsedHash, editStatus, editMessage)
- `EditNodeObject.java` (jsonType)
- `EditNodeProperty.java` (jsonField)

**Tasks:**
1. declare `parseState` as `volatile` or use `AtomicReference<ParseState>`.
2. declare `lastParsedHash` as `volatile` (or `AtomicLong`).
3. declare `editStatus` and `editMessage` as `volatile`.
4. declare `jsonType` in `EditNodeObject` as `volatile` or use a `synchronized` block.
5. declare `jsonField` in `EditNodeProperty` as `volatile` or use a `synchronized` block.
6. declare `getEditTree()`/`setEditTree()` as `volatile`.
7. compile, run the existing tests, make sure there is no regression.

**Acceptance criterion:**
- all fields shared between the UI thread and the parser thread are `volatile` or synchronized.
- tests compile and run (at least the 9 previously green ones).

---

### AP-2: fix the race condition in addToParseQueue / removeFromPending
**Priority:** critical
**Dependency:** AP-1 (volatile parseState)
**Affected files:**
- `EditTree.java` (addToParseQueue, removeFromPending)

**Tasks:**
1. implement `addToParseQueue` and `removeFromPending` as `synchronized` or with an atomic compare-and-set, so a node cannot be lost.
2. alternative: `addToParseQueue` always re-queues a node (even if already pending) by removing it first and then adding it again. Or: reset the flag instead of skipping.
3. write a test that deterministically checks the following sequence:
   - node A in the queue
   - parser polls A (removed from the queue, but removeFromPending not yet called)
   - UI thread calls addToParseQueue(A) → must re-queue A (or ensure A gets parsed)
   - parser finishes A, calls removeFromPending
   - A must be parsed with the current hash

**Acceptance criterion:**
- `testParseStateTransitions` runs deterministically green (10/10).
- the new race-condition test runs green.

---

### AP-3: extend computeHash() with jsonType/jsonField
**Priority:** critical
**Dependency:** AP-1 (volatile fields)
**Affected files:**
- `EditNodeAbstract.java` (computeHash)

**Tasks:**
1. extend `computeHash()` with `getJsonType()` (for EditNodeObject) and `getJsonField()` (for EditNodeProperty), as described in the concept (phase 3).
2. for this, `EditNodeAbstract` must either: (a) declare `getJsonType()`/`getJsonField()` as abstract methods (with a null default), or (b) do an instanceof check in `computeHash()`.
3. variant (b) is simpler: in `computeHash()` check whether `this instanceof EditNodeObject` → include `getJsonType()`; if `this instanceof EditNodeProperty` → include `getJsonField()`.
4. write a test: parent type is set → child hash changes → child is reparsed.

**Acceptance criterion:**
- `computeHash()` includes jsonType/jsonField.
- a new test verifies that a parent-type change triggers child reparsing.

---

### AP-4: ensure child reparsing on parent-type change
**Priority:** critical
**Dependency:** AP-3 (computeHash)
**Affected files:**
- `TypeParserService.java` (tryInferParentTypes, parseNode)

**Tasks:**
1. in `tryInferParentTypes`: if the parent type was successfully derived, add all children of the parent to the parse queue (not only the parent itself).
2. in `parseNode`: if an EditNodeObject was parsed successfully and the type changed, re-queue all children.
3. `markAllNodesAsEdited`: instead of only `addToParseQueue(getRoot())`, add all nodes to the queue (BFS/DFS). Or: queue only the root, but the parser must process the children explicitly.
4. alternative for (3): `triggerFullReparse` queues all nodes, not only the root.

**Acceptance criterion:**
- after `setJsonModelDescriptor`, all nodes are in state DONE after parsing.
- `testParseStateInitialization` checks that all (not only the root) are DONE.

---

### AP-5: remove the synchronous/asynchronous double execution
**Priority:** high
**Dependency:** AP-1, AP-2
**Affected files:**
- `EditTree.java` (setJsonModelDescriptor, assignTypesFromModel)
- `EditNodeProperty.java` (setName, setType)
- `EditNodeObject.java` (setName)

**Tasks:**
1. `setJsonModelDescriptor`: remove the synchronous `assignTypesFromModel()` call. Only start the asynchronous parser and add the root to the queue.
2. `setName()` in EditNodeProperty/EditNodeObject: remove the synchronous `assignTypesForNode(this)` call. Only `notifyNodeNameChanged` (→ asynchronous via queue).
3. `setType()` in EditNodeProperty: remove the synchronous `assignTypesForNode(this)`. Async only.
4. check whether `assignTypesFromModel` and `assignTypesForNode` are used elsewhere. If not, remove them or mark them deprecated.
5. attention: `assignTypesForNode` may be used by `MoveNodeCommand`. Check and, if necessary, keep it or switch it to async as well.

**Acceptance criterion:**
- `tryAssignType` is only called by the parser thread (no longer by the UI thread).
- the UI thread only adds nodes to the queue.
- all tests green.

---

### AP-6: remove the hardcoded "ConfigRoot"
**Priority:** high
**Dependency:** none
**Affected files:**
- `TypeParserService.java:313-324`

**Tasks:**
1. instead of `model.getType("ConfigRoot")` find a generic solution:
   - option A: derive the root type from the model (e.g. `model.getType(rootNode.getName())` with a fallback).
   - option B: extend `JsonModelDescriptor` with `getRootTypeName()` (change in the jsonCasted library).
   - option C: configurable root type name on `TypeParserService` or `EditTree`.
2. remove the `System.out.println` in line 323.
3. add a test that verifies the root-type assignment with a different model name.

**Acceptance criterion:**
- no more hardcoded type names in `TypeParserService`.
- the root-type assignment works for arbitrary models.

---

### AP-7: adapt EditNodePropertyArr.tryAssignType to the fieldMap
**Priority:** medium
**Dependency:** none
**Affected files:**
- `EditNodePropertyArr.java`

**Tasks:**
1. add the same fieldMap optimizations to `tryAssignType` in `EditNodePropertyArr` as in `EditNodeProperty` (existence check, ambiguity check, context-rich error messages).
2. or: extract a shared helper method (`resolveFieldInParent`) and use it from both classes.
3. compile, run the tests.

**Acceptance criterion:**
- `EditNodePropertyArr` and `EditNodeProperty` have consistent error messages.
- code duplication reduced.

---

### AP-8: extract the shared tryAssignType logic
**Priority:** low
**Dependency:** AP-7
**Affected files:**
- `EditNodeProperty.java`
- `EditNodePropertyArr.java`
- new helper class or method in `EditNodeAbstract` if needed

**Tasks:**
1. move the shared null checks and status settings into a helper method.
2. leave only the type-specific logic (array check for PropertyArr) in the subclass.
3. use the template-method pattern or a helper method.

**Acceptance criterion:**
- reduced code duplication.
- all tests green.

---

### AP-9: remove debug output
**Priority:** medium
**Dependency:** none
**Affected files:**
- `JsonTreeConverter.java:181`
- `TypeParserService.java:239,257,323`

**Tasks:**
1. remove the `System.out.println` in `JsonTreeConverter.java:181` (or put it behind a debug flag).
2. replace the `System.err.println` in `TypeParserService.java` with proper logging (`java.util.logging.Logger`) or remove it.
3. remove the `System.out.println("Assigned root type...")` in line 323.
4. check whether a logging framework is already used in the project (grep for `Logger` in jsonCasted). If yes, use it.

**Acceptance criterion:**
- no more `System.out`/`System.err` in production code (or only behind a debug flag).

---

### AP-10: validators framework: create tests
**Priority:** high
**Dependency:** none (independent of the parser)
**Affected files:**
- new file: `test/.../validation/EditValidationRunnerNGTest.java`
- new file: `test/.../validation/EditNodeObjectTypeValidatorNGTest.java`
- new file: `test/.../validation/EditNodePropertyFieldValidatorNGTest.java`
- new file: `test/.../validation/EditTreeModelConsistencyValidatorNGTest.java`
- new file: `test/.../validation/EditNodeRequiredFieldsValidatorNGTest.java`
- new file: `test/.../validation/EditNodeTypeHierarchyValidatorNGTest.java`

**Tasks:**
1. create a test setup: a small mock model with 2-3 types and fields.
2. per validator: test for the positive case (valid node) and the negative case (invalid node).
3. `EditValidationRunner` test: validate() with a valid and an invalid tree.
4. `ValidationResult` test: add, hasErrors, getDiagnosticsByNode, getBySeverity.
5. `ValidationContext` test: pushPath/popPath/getPathString (check the order).
6. test for a cyclic hierarchy (should yield ERROR, not StackOverflow).

**Acceptance criterion:**
- at least 80% code coverage for the validators package.
- all tests deterministically green.

---

### AP-11: validators: remove dead code
**Priority:** low
**Dependency:** AP-10 (tests as a safety net)
**Affected files:**
- `EditTreeModelConsistencyValidator.java`
- `EditNodeTypeHierarchyValidator.java`
- `EditValidationRunner.java`

**Tasks:**
1. remove the `orphanedTypeNames` variable in `EditTreeModelConsistencyValidator`.
2. remove the empty loop over `getTypesKeys()`.
3. merge the duplicate diagnostic (`editnode.tree.inconsistent` after `editnode.tree.orphaned.types`) into one.
4. remove the `visitedTypes` parameter in `EditNodeTypeHierarchyValidator.validateObjectHierarchy`.
5. remove the redundant `finally { visited.remove() }`.
6. `validateWithoutModel`/`validateSubtreeWithoutModel`: either implement them or mark them `UnsupportedOperationException` and adjust the javadoc.
7. add `getInfoCount()` to `ValidationResult` (if desired) or remove `hasInfo`.

**Acceptance criterion:**
- no dead variables/parameters.
- javadoc matches the implementation.

---

### AP-12: validators: cycle guard for recursive traversal
**Priority:** medium
**Dependency:** AP-10
**Affected files:**
- `EditTreeModelConsistencyValidator.java`
- `EditNodeRequiredFieldsValidator.java`
- `EditNodeTypeHierarchyValidator.java`
- `EditValidationRunner.java` (validateNodesRecursive)

**Tasks:**
1. use a `Set<EditNodeAbstract>` visited set in recursive traversals.
2. on a cycle: a diagnostic with severity WARNING ("Cyclic node reference detected") instead of a StackOverflow.
3. create a test with a cyclic EditTree (if constructible).

**Acceptance criterion:**
- a cyclic node graph leads to a diagnostic, not a StackOverflow.
- the test verifies this.

---

### AP-13: fix the ValidationContext.getPathString order
**Priority:** low
**Dependency:** AP-10
**Affected files:**
- `ValidationContext.java`

**Tasks:**
1. adjust `getPathString()` so the path is output from the root to the current node (not the other way round).
2. either use `ArrayDeque` as a stack differently (addLast/removeLast) or reverse the iterator.
3. create a test for it (included in AP-10 or separate).

**Acceptance criterion:**
- `getPathString()` returns "root -> child -> grandchild", not "grandchild -> child -> root".

---

### AP-14: make the test testParseStateTransitions deterministic
**Priority:** high
**Dependency:** AP-2 (race condition fixed)
**Affected files:**
- `TypeParserServiceNGTest.java`

**Tasks:**
1. after AP-2 the test should be green. If not: adjust the test logic.
2. `waitForNodeParsing` with a higher timeout or better: a parser service with synchronous execution in the test (test-specific parser without a thread pool).
3. change the assertion from `DONE || EDITED` back to strict `DONE`.
4. replace flaky tests with deterministic waiting logic (e.g. CountDownLatch or CompletableFuture).

**Acceptance criterion:**
- `testParseStateTransitions` runs deterministically green 10x in a row.
- the assertion is strict `DONE`.

---

### AP-15: extend test coverage for the core classes
**Priority:** high
**Dependency:** AP-1 to AP-5 (only sensible after the fixes)
**Affected files:**
- new tests for:
  - `EditNodeObject.tryAssignType` (type found / not found / perceptual)
  - `EditNodeProperty.tryAssignType` (field found / not found / ambiguous / unknown)
  - `EditNodePropertyArr.tryAssignType` (array field / not an array field)
  - `EditNodeAbstract.computeHash` (value changes → hash changes)
  - `EditStatus` / `ParseState` (enum conversion, get/getByName)
  - `EditTree.addToParseQueue` / `removeFromPending` (deduplication)

**Tasks:**
1. per method: test for the happy path and the error path.
2. for tryAssignType: test with a null descriptor, null name, empty name.
3. for computeHash: test that a change of name/value/childCount changes the hash.

**Acceptance criterion:**
- code coverage for the `core` package >= 70%.
- all tests deterministic.

---

### AP-16: update the documentation
**Priority:** low
**Dependency:** after all code changes
**Affected files:**
- `on-the-fly-parser.md`
- `implementation-type-assignment-light.md`
- `implementation-type-assignment-validators.md`
- `README.md`

**Tasks:**
1. adapt the concept document to the actual implementation:
   - remove the `getFieldPerceptive` reference (does not exist).
   - `model.getTypesContainingField()` → `TypeParserService.getTypesContainingField()`.
   - update the `computeHash` components.
   - update the thread-safety markings.
2. translate the `EditNodeProperty.tryAssignType` javadoc to English (consistency).
3. extend `README.md` with an async-parser and validators section if needed.
4. tick off the TODO list in `on-the-fly-parser.md` for what is done.

**Acceptance criterion:**
- the concept document does not contradict the implementation.
- all javadocs are in one language (English preferred).

---

## 4. Priority matrix

| Work package | Priority | Effort (est.) | Dependency |
|--------------|----------|---------------|------------|
| AP-1: thread safety | critical | medium (4h) | none |
| AP-2: race condition addToParseQueue | critical | large (6h) | AP-1 |
| AP-3: extend computeHash | critical | small (2h) | AP-1 |
| AP-4: child reparsing | critical | medium (4h) | AP-3 |
| AP-5: sync/async duplication | high | medium (3h) | AP-1, AP-2 |
| AP-6: ConfigRoot hardcoded | high | small (2h) | none |
| AP-7: PropertyArr fieldMap | medium | small (1h) | none |
| AP-8: tryAssignType DRY | low | medium (3h) | AP-7 |
| AP-9: debug output | medium | small (1h) | none |
| AP-10: validator tests | high | large (8h) | none |
| AP-11: validators dead code | low | small (1h) | AP-10 |
| AP-12: validators cycle guard | medium | small (2h) | AP-10 |
| AP-13: getPathString | low | small (1h) | AP-10 |
| AP-14: deterministic test | high | medium (3h) | AP-2 |
| AP-15: core test coverage | high | large (6h) | AP-1 to AP-5 |
| AP-16: update docs | low | medium (3h) | all |

**Total estimate:** ~50 hours

---

## 5. Recommended order

```
Phase 1 (critical):     AP-1 → AP-2 → AP-3 → AP-4
Phase 2 (high):         AP-6, AP-5, AP-14 (parallel)
Phase 3 (high):         AP-10, AP-15 (parallel)
Phase 4 (medium):       AP-7, AP-9, AP-12
Phase 5 (low):          AP-8, AP-11, AP-13, AP-16
```

---

## 6. Open questions

1. **Should the validators world be kept?** It is fully implemented but without tests and without integration into commands. If it is not used, it should be removed or marked experimental.
2. **Should `assignTypesFromModel()` / `assignTypesForNode()` be removed?** After the async parser implementation these synchronous methods are potentially superfluous (except for `MoveNodeCommand`). Clarify whether MoveNodeCommand should work synchronously or asynchronously.
3. **Is `getFieldPerceptive` planned on `JsonTypeDescriptor`?** The concept references it, but it does not exist. Should it be added in jsonCasted?
4. **Should `JsonModelDescriptor` offer a `getRootTypeName()`?** That would replace the hardcoded "ConfigRoot".
5. **Test infrastructure:** is there a way to run the parser synchronously in tests (without a thread pool)? That would eliminate flaky tests.

---

## 7. Answers / reconciliation (state on develop `834f2d8`, 2026-12-06)

1. **Validators world:** kept. On develop: 17 classes in `core/validation/`,
   `CoreEditValidatorContributor` registers 8 validators (`CoreEditValidatorContributor.java:30-40`),
   5 test classes under `test/.../validation/`.
2. **`assignTypesFromModel()` / `assignTypesForNode()`:** removed on develop resp. only still used by
   `MoveNodeCommand.doExecute/doUndo` (`MoveNodeCommand.java:393,430`). The synchronous
   double execution (A6/A7) is eliminated; type assignment runs asynchronously via `ParseMode`
   (SOFT/HARD/WITHOUT_SEMANTICS) + `markAllNodesAsEdited`/`queueAllNodesForParsing`.
3. **`getFieldPerceptive`:** not added in jsonCasted — still does not exist;
   `EditNodeObject.tryAssignType` uses `getType` + `getTypePerceptive`.
4. **`getRootTypeName()` on `JsonModelDescriptor`:** open.
5. **Test infrastructure:** yes — `test/de/jare/jsoncasted/editor/EditTreeTestSupport.java`
   (`waitForParser`, `childProperty`), used by `AllowedTypeKeysNGTest`, `SortableListNGTest`,
   `SortNodesCommandNGTest`, `MetaModelAdoptionNGTest`.
