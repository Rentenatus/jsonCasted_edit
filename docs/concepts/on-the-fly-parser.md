# On-the-Fly Type Parser for EditTree

**Goal**: incremental, error-tolerant type parsing for EditTree while editing.

**Author**: concept for the implementation
**Status**: implemented on `develop` — core logic in `TypeParserService` (jce `editor/core`), soft/hard parse, EditStatus WARNING/ERROR instead of abort; the concept served as the implementation plan (phases 1-6)
**Audience**: developers implementing the parser

---

## Table of contents

1. [Introduction](#1-introduction)
2. [Phase 1: Preparation – infrastructure](#2-phase-1-preparation--infrastructure)
3. [Phase 2: ParseState – state model](#3-phase-2-parsestate--state-model)
4. [Phase 3: lastParsedHash – optimization](#4-phase-3-lastparsedhash--optimization)
5. [Phase 4: Threading – parser thread and queue](#5-phase-4-threading--parser-thread-and-queue)
6. [Phase 5: Listener – detecting changes](#6-phase-5-listener--detecting-changes)
7. [Phase 6: TypeParserService – core logic](#7-phase-6-typeparserservice--core-logic)
8. [Phase 7: Integration – everything together](#8-phase-7-integration--everything-together)
9. [Phase 8: UI integration – feedback for the user](#9-phase-8-ui-integration--feedback-for-the-user)
10. [Phase 9: Testing – validation](#10-phase-9-testing--validation)
11. [Appendix: code snippets (examples)](#anhang-code-snippets-beispiele)

---

## 1. Introduction

### 1.1 Problem statement

Currently, typing in the EditTree is only triggered manually or by explicit calls of `assignTypesFromModel()` or `assignTypesForNode()`. For **on-the-fly parsing** during editing, what is missing:

- A **state model** that maps the parse progress of a node.

- A **mechanism** to detect changes and automatically reparse.

- A **thread-safe architecture** that does not block the UI.

- An **optimization** to avoid unnecessary reparsing.

### 1.2 Goals

| **Goal** | **Description** |
|----------|------------------|
| **Incremental parsing** | parsing of subtrees, not only the whole tree. |
| **Error tolerance** | parsing does not abort on errors but sets `EditStatus` (WARNING/ERROR). |
| **Automatic type derivation** | if a field name is unique in the model, the parent type is derived. |
| **Reactive updates** | changes (rename, type change, deletion) trigger reparsing. |
| **On-the-fly** | parsing happens during editing, not as a batch operation. |
| **Thread safety** | the UI stays responsive, parsing runs in the background. |

### 1.3 Non-goals

- **No batch parsing**: the focus is on incremental parsing.

- **No persistence of the ParseState**: `ParseState` is not saved in files (only relevant at runtime).

- **No versioning of the model**: always the current `JsonModelDescriptor` is used.

---

## 2. Phase 1: Preparation – infrastructure

### 1.1 What must be prepared?

Before starting the implementation, the following points must be clarified and prepared:

#### 1.1.1 Check dependencies

- **EditTree**: must hold `JsonModelDescriptor` (already present).

- **EditNodeAbstract**: base class for all nodes (already present).

- **JsonModelDescriptor**: must provide methods for type and field lookup (already present).

#### 1.1.2 New fields and classes

| **Class** | **New field/method** | **Purpose** |
|-----------|----------------------|-------------|
| `EditNodeAbstract` | `ParseState parseState` | state of parsing (NONE, EDITED, PENDING, DONE) |
| `EditNodeAbstract` | `long lastParsedHash` | hash for optimization (avoids unnecessary reparsing) |
| `EditNodeAbstract` | `void computeHash()` | computes the current hash of the node |
| `EditTree` | `TypeParserService parserService` | reference to the parser |
| `EditTree` | `ConcurrentLinkedQueue<EditNodeAbstract> parseQueue` | queue for nodes to parse |
| `EditTree` | `Set<EditNodeAbstract> pendingNodes` | deduplication for the queue |
| `TypeParserService` | (new class) | central parsing logic |

#### 1.1.3 Preparatory tasks

- [x] **Search the codebase**: check whether existing classes (`EditTree`, `EditNodeAbstract`) are suitable for the extensions.

- [x] **Check thread safety**: ensure that `EditTree` and `EditNode` methods are or can be made thread-safe. (Implemented in AP-1: volatile fields)

- [x] **Adjust the build system**: if new dependencies (e.g. `ConcurrentLinkedQueue`) are needed, ensure they are available. (No new dependencies needed)

### 1.2 Solution proposal: preparation

1. **Create a new enum class `ParseState`** (see phase 2).
2. **Extend `EditNodeAbstract`**: add fields `parseState` and `lastParsedHash`.
3. **Extend `EditTree`**: add queue and set for parsing.
4. **Create `TypeParserService` as a new class** (empty shell for phase 6).

### 1.3 Example: preparation

```java
// EditNodeAbstract.java - extensions
public abstract class EditNodeAbstract implements EditNode {

    private ParseState parseState = ParseState.NONE;  // new field
    private long lastParsedHash;                       // new field

    public ParseState getParseState() { return parseState; }
    public void setParseState(ParseState state) { this.parseState = state; }

    public long getLastParsedHash() { return lastParsedHash; }
    public void setLastParsedHash(long hash) { this.lastParsedHash = hash; }

    public long computeHash() { ... }  // see phase 3
}
```

```java
// EditTree.java - extensions
public class EditTree {

    private final ConcurrentLinkedQueue<EditNodeAbstract> parseQueue = new ConcurrentLinkedQueue<>();

    private final Set<EditNodeAbstract> pendingNodes = ConcurrentHashMap.newKeySet();

    private TypeParserService parserService;

    public void addToParseQueue(EditNodeAbstract node) {

        if (pendingNodes.add(node)) {  // deduplication
            parseQueue.add(node);

        }
    }
}
```

---

## 3. Phase 2: ParseState – state model

### 2.1 Problem

Currently there is no clear state model for the **parse progress** of a node. `EditStatus` is used for validation, but not for the parse process.

### 2.2 Requirements for ParseState

| **Requirement** | **Description** |
|-----------------|-----------------|
| **Separation from validation** | `ParseState` and `EditStatus` must be independent of each other. |
| **Clear states** | every state must have a clear meaning. |
| **UI feedback** | the UI must be able to display the state (e.g. symbol for "being processed"). |

### 2.3 Solution proposal: ParseState enum

```java
/**
 * Describes the parse state of a node.
 *
 * DIFFERS FROM EditStatus (validation)!
 */

public enum ParseState {
    /**
     * The node was never parsed (e.g. after loading).
     */
    NONE,

    /**
     * The node was edited (e.g. renamed, value changed).
     * Must be reparsed.
     */
    EDITED,

    /**
     * The node is in the queue and waiting to be parsed.
     */
    PENDING,

    /**
     * The node was parsed successfully.
     */
    DONE
}
```

#### 2.3.1 State transitions

```mermaid
graph LR
    NONE -->|edit| EDITED
    EDITED -->|enqueue| PENDING
    PENDING -->|parser starts| DONE
    DONE -->|edit| EDITED
    DONE -->|model changes| EDITED
    PENDING -->|parser aborts| EDITED
```

| **From** | **To** | **Trigger** |
|----------|--------|-------------|
| NONE | EDITED | node is edited (e.g. `setName()`) |
| EDITED | PENDING | node is put into the queue |
| PENDING | DONE | parser has successfully parsed the node |
| DONE | EDITED | node is edited again |
| PENDING | EDITED | parser aborts (e.g. due to an error) |

### 2.4 Example: using ParseState

```java
// EditNodeObject.setName()
@Override
public void setName(String name) {

    this.objektValue = name;
    setParseState(ParseState.EDITED);  // mark as edited

    // trigger reparsing
    EditTree tree = getEditTree();

    if (tree != null) {

        tree.addToParseQueue(this);

    }
}
```

```java
// TypeParserService.parseNode()

public void parseNode(EditNodeAbstract node) {

    node.setParseState(ParseState.PENDING);  // in queue

    // do the parsing...
    boolean success = node.tryAssignType(tree.getJsonModelDescriptor());

    node.setParseState(ParseState.DONE);  // done
}
```

### 2.5 Tasks for this phase

- [x] create the `ParseState` enum (as above).
- [x] extend `EditNodeAbstract` with the `parseState` field.
- [x] call `setParseState()` in all relevant methods (e.g. `setName()`, `setValue()`). (Via TypeParserListener, not directly in the setters)
- [x] search the existing code: where must `ParseState` transitions be triggered?

---

## 4. Phase 3: lastParsedHash – optimization

### 3.1 Problem

Without optimization, every edited node is **immediately reparsed**, even if nothing relevant changed (e.g. only a space in the name).

### 3.2 Requirements

| **Requirement** | **Description** |
|-----------------|-----------------|
| **Fast computation** | the hash must be computable quickly. |
| **Sufficient accuracy** | the hash must change when the node changes in a way relevant for parsing. |
| **Low memory footprint** | the hash should not consume too much memory. |

### 3.3 Solution proposal: flat hash

A **flat hash** (not recursive) is sufficient to detect whether a node changed in a way relevant for parsing.

#### 3.3.1 Hash computation

```java
/**
 * Computes a hash for the node (flat, not recursive).
 * Used to check whether the node changed since the last parse.
 */

public long computeHash() {

    // type-specific descriptor via instanceof dispatch (EditNodeAbstract
    // does not declare getJsonType()/getJsonField() directly)
    Object typeDescriptor = null;

    if (this instanceof EditNodeObject) {

        typeDescriptor = ((EditNodeObject) this).getJsonType();

    } else if (this instanceof EditNodeProperty) {

        typeDescriptor = ((EditNodeProperty) this).getJsonField();

    }
    return Objects.hash(
        getName(),           // name of the node
        getValue(),          // value (if present)
        getChildCount(),     // number of children (not recursive!)
        typeDescriptor       // jsonType or jsonField (if present)
    );
}
```

#### 3.3.2 When is the hash computed?

| **Method** | **Action** |
|------------|------------|
| `setName()` | reset `lastParsedHash` (or recompute) |
| `setValue()` | reset `lastParsedHash` |
| `addChild()` | reset `lastParsedHash` |
| `removeChild()` | reset `lastParsedHash` |
| `setJsonType()` | reset `lastParsedHash` |
| `setJsonField()` | reset `lastParsedHash` |

#### 3.3.3 Using the hash

The parser can use the hash to check whether a node changed since the last parse:

```java

public void parseNode(EditNodeAbstract node) {

    long currentHash = node.computeHash();
    long lastHash = node.getLastParsedHash();

    if (currentHash == lastHash) {

        // no changes since the last parse → skip
        node.setParseState(ParseState.DONE);
        return;

    }

    // do the parsing...
    node.tryAssignType(tree.getJsonModelDescriptor());
    node.setLastParsedHash(currentHash);  // update the hash
    node.setParseState(ParseState.DONE);
}
```

### 3.4 Pros and cons

| **Aspect** | **Pros** | **Cons** |
|------------|----------|----------|
| **Performance** | flat hash is fast to compute (O(1)). | not 100% accurate (e.g. on changes in deep subtrees). |
| **Memory** | `long` uses only 8 bytes per node. | - |
| **Accuracy** | sufficient for most cases. | with complex changes the hash could stay the same although the node changed relevantly. |

### 3.5 Tasks for this phase

- [x] implement `computeHash()` in `EditNodeAbstract`. (incl. jsonType/jsonField, AP-3)
- [x] add `lastParsedHash` in `EditNodeAbstract`.
- [x] reset `lastParsedHash` in all relevant setter methods. (via markAllNodesAsEdited)
- [x] adjust the parser to use the hash for optimization.

---

## 5. Phase 4: Threading – parser thread and queue

### 4.1 Problem

Parsing can be time-consuming (e.g. with large trees or complex models). If parsing runs on the UI thread, it blocks the UI.

### 4.2 Requirements

| **Requirement** | **Description** |
|-----------------|-----------------|
| **UI stays responsive** | parsing must not block the UI thread. |
| **Thread safety** | access to `EditTree` and `EditNode` must be thread-safe. |
| **Efficient processing** | the parser should process nodes efficiently and without duplicates. |

### 4.3 Solution proposal: thread pool + queue

#### 4.3.1 Architecture

```
┌───────────────────────────────────────────────────────┐
│                   EditTree                                 │
│  ┌───────────────────────────────────────────────────┐  │
│  │               parseQueue                               │  │
│  │  (ConcurrentLinkedQueue<EditNodeAbstract>)           │  │
│  └───────────────────────────────────────────────────┘  │
│  ┌───────────────────────────────────────────────────┐  │
│  │               pendingNodes                              │  │
│  │  (Set<EditNodeAbstract> for deduplication)           │  │
│  └───────────────────────────────────────────────────┘  │
└───────────────────────────────────────────────────────┘
                              │
                              ▼
┌───────────────────────────────────────────────────────┐
│                 TypeParserService                         │
│  ┌───────────────────────────────────────────────────┐  │
│  │               ExecutorService (thread pool)           │  │
│  │  - 1-2 threads                                         │  │
│  │  - processes parseQueue                             │  │
│  └───────────────────────────────────────────────────┘  │
└───────────────────────────────────────────────────────┘
```

#### 4.3.2 Implementation

1. **Thread pool in `TypeParserService`**:

```java

public class TypeParserService {

    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    private final Map<EditTree, Future<?>> activeTasks = new WeakHashMap<>();

    public void start(EditTree tree) {

        Future<?> future = executor.submit(() -> processQueue(tree));

        activeTasks.put(tree, future);

    }

    private void processQueue(EditTree tree) {

        while (!Thread.currentThread().isInterrupted()) {

            EditNodeAbstract node = tree.getParseQueue().poll();

            if (node == null) {

                try {

                    Thread.sleep(100);  // wait when the queue is empty
                } catch (InterruptedException e) {

                    Thread.currentThread().interrupt();

                    break;

                }
                continue;

            }
            parseNode(node, tree);

            tree.getPendingNodes().remove(node);  // remove from the set
        }

    }

    public void shutdown() {

        executor.shutdown();

    }
```

2. **Thread safety in `EditTree` and `EditNode`** (implemented in AP-1):

- **`EditTree`**:
  - `parseQueue` and `pendingNodes` are thread-safe (`ConcurrentLinkedQueue`, `ConcurrentHashMap.newKeySet()`).
  - `JsonModelDescriptor` should be **immutable** or guarded via `ReadWriteLock`.

- **`EditNode`**:
  - `parseState`, `lastParsedHash`, `editStatus`, `editMessage`, `editTree` are declared `volatile` (AP-1).
  - `setJsonType()` and `setJsonField()` use `volatile` fields (AP-1).

#### 4.3.3 Example: thread safety

```java
// EditNodeAbstract.java
public void setParseState(ParseState state) {

    this.parseState = state;  // volatile or AtomicReference for thread safety
}

public void setJsonType(JsonTypeDescriptor type) {

    synchronized (this) {  // thread safety
        this.jsonType = type;
    }
}
```

### 4.4 Pros and cons

| **Aspect** | **Pros** | **Cons** |
|------------|----------|----------|
| **Performance** | UI stays responsive, parsing runs in the background. | thread overhead (1-2 threads). |
| **Thread safety** | `ConcurrentLinkedQueue` and `ConcurrentHashMap` are thread-safe. | complexity with shared state (e.g. `EditTree`). |
| **Scalability** | the thread pool can scale to several EditTrees. | with many EditTrees the thread pool could be too small. |

### 4.5 Tasks for this phase

- [x] implement `TypeParserService` with `ExecutorService`.
- [x] extend `EditTree` with `parseQueue` and `pendingNodes`.
- [x] ensure thread safety for `EditNode` methods (`setJsonType`, `setJsonField`). (AP-1: volatile)
- [x] integrate and start/stop `TypeParserService` in `EditTree`.

---

## 6. Phase 5: Listener – detecting changes

### 5.1 Problem

The parser must **automatically** detect when a node changes in order to trigger reparsing.

### 5.2 Requirements

| **Requirement** | **Description** |
|-----------------|-----------------|
| **Automatic detection** | the parser should detect changes without a manual call. |
| **Efficiency** | not every tiny change should trigger a reparse. |
| **Deduplication** | the same node should not enter the queue multiple times. |

### 5.3 Solution proposal: listener on EditTree

#### 5.3.1 Changes that trigger reparsing

| **Change** | **Affected node** | **Action** |
|------------|-------------------|------------|
| node added | parent | parent and new child into the queue |
| node removed | parent | parent into the queue |
| node renamed | node itself | node into the queue |
| node value changed | node itself | node into the queue |
| node moved | node and parent | node and parent into the queue |
| type set manually | node itself | node and all children into the queue |
| type deleted | node itself | node and all children into the queue |

#### 5.3.2 Implementation

1. **Listener interface**:

```java

public interface TypeParserListener {

    void onNodeAdded(EditNodeAbstract parent, EditNodeAbstract child);

    void onNodeRemoved(EditNodeAbstract parent, EditNodeAbstract child);

    void onNodeRenamed(EditNodeAbstract node, String oldName);

    void onNodeValueChanged(EditNodeAbstract node);

    void onNodeMoved(EditNodeAbstract node, EditNodeAbstract oldParent);

    void onTypeChanged(EditNodeAbstract node);

}
```

2. **Register the listener in `EditTree`**:

```java

public class EditTree {

    private final List<TypeParserListener> listeners = new ArrayList<>();

    public void addTypeParserListener(TypeParserListener listener) {

        listeners.add(listener);

    }

    public void removeTypeParserListener(TypeParserListener listener) {

        listeners.remove(listener);

    }

    private void fireNodeRenamed(EditNodeAbstract node, String oldName) {

        for (TypeParserListener listener : listeners) {

            listener.onNodeRenamed(node, oldName);

        }
    }
}
```

3. **Call the listener in `EditNode` methods**:

```java

// EditNodeAbstract.java
@Override
public void setName(String name) {

    String oldName = this.name;

    this.name = name;

    setParseState(ParseState.EDITED);

    EditTree tree = getEditTree();

    if (tree != null) {

        tree.fireNodeRenamed(this, oldName);

        tree.addToParseQueue(this);

    }
}
```

4. **Implement the listener in `TypeParserService`**:

```java

public class TypeParserService implements TypeParserListener {

    @Override
    public void onNodeRenamed(EditNodeAbstract node, String oldName) {

        EditTree tree = node.getEditTree();

        tree.addToParseQueue(node);

    }

    @Override
    public void onTypeChanged(EditNodeAbstract node) {

        EditTree tree = node.getEditTree();

        tree.addToParseQueue(node);

        // all children must be reparsed too
        for (int i = 0; i < node.getChildCount(); i++) {

            tree.addToParseQueue((EditNodeAbstract) node.getChildAt(i));

        }
    }
}
```

### 5.4 Pros and cons

| **Aspect** | **Pros** | **Cons** |
|------------|----------|----------|
| **Automation** | reparsing is triggered automatically. | listeners must be called in all relevant methods. |
| **Efficiency** | only affected nodes go into the queue. | overhead from listener calls. |
| **Deduplication** | `pendingNodes` prevents duplicates. | - |

### 5.5 Tasks for this phase

- [x] create the `TypeParserListener` interface.
- [x] extend `EditTree` with listener registration.
- [x] add listener calls in `EditNode` methods (`setName`, `setValue`, etc.).
- [x] implement `TypeParserService` as a `TypeParserListener`.

---

## 7. Phase 6: TypeParserService – core logic

### 6.1 Problem

The core parsing logic must be bundled in one central class (`TypeParserService`).

### 6.2 Requirements

| **Requirement** | **Description** |
|-----------------|-----------------|
| **Incremental parsing** | parsing of subtrees, not only the whole tree. |
| **Error tolerance** | parsing does not abort on errors. |
| **Automatic type derivation** | if a field name is unique in the model, the parent type is derived. |

### 6.3 Solution proposal: TypeParserService

#### 6.3.1 Main methods

```java

public class TypeParserService {

    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    /**
     * Starts the parser for an EditTree.
     */
    public void startForTree(EditTree tree) {

        executor.submit(() -> processQueue(tree));

    }

    /**
     * Processes the parse queue of an EditTree.
     */
    private void processQueue(EditTree tree) {

        while (!Thread.currentThread().isInterrupted()) {

            EditNodeAbstract node = tree.getParseQueue().poll();

            if (node == null) {

                try {

                    Thread.sleep(100);
                } catch (InterruptedException e) {

                    Thread.currentThread().interrupt();

                    break;

                }
                continue;

            }
            parseNode(node, tree);

            tree.getPendingNodes().remove(node);

        }
    }

    /**
     * Parses a single node.
     */
    private void parseNode(EditNodeAbstract node, EditTree tree) {

        JsonModelDescriptor model = tree.getJsonModelDescriptor();

        if (model == null) {

            node.setParseState(ParseState.DONE);

            node.setEditStatus(EditStatus.WARNING);

            node.setEditMessage("No model descriptor available");

            return;

        }

        // check the hash
        long currentHash = node.computeHash();

        if (currentHash == node.getLastParsedHash()) {

            node.setParseState(ParseState.DONE);

            return;  // no changes

        }

        // do the parsing
        node.setParseState(ParseState.PENDING);

        boolean success = node.tryAssignType(model);

        // update hash and state
        node.setLastParsedHash(currentHash);

        node.setParseState(ParseState.DONE);

        // if the node is an EditNodeObject, check whether the parent type can be derived
        if (node instanceof EditNodeObject) {

            tryInferParentTypes((EditNodeObject) node, tree);

        }
    }

    /**
     * Tries to derive the type of the parent if it has none.
     */
    private void tryInferParentTypes(EditNodeObject node, EditTree tree) {

        EditNode parent = node.getParent();

        if (!(parent instanceof EditNodeObject)) {

            return;

        }
        EditNodeObject parentObject = (EditNodeObject) parent;

        if (parentObject.getJsonType() != null) {

            return;  // parent already has a type

        }

        JsonModelDescriptor model = tree.getJsonModelDescriptor();

        if (model == null) {

            return;

        }

        // search for types that have a field with the node's name
        // (getTypesContainingField is a private method in TypeParserService,
        // not in JsonModelDescriptor)
        List<JsonTypeDescriptor> typesWithField = getTypesContainingField(model, node.getName());

        if (typesWithField.size() == 1) {

            parentObject.setJsonType(typesWithField.get(0));

            parentObject.setParseState(ParseState.EDITED);

            tree.addToParseQueue(parentObject);  // reparse the parent

        } else if (typesWithField.size() > 1) {

            parentObject.setEditStatus(EditStatus.WARNING);

            parentObject.setEditMessage("Field '" + node.getName() + "' is ambiguous");

        }
    }
}
```

#### 6.3.2 Type derivation for EditNodeObject

```java

// EditNodeObject.java
@Override
public boolean tryAssignType(JsonModelDescriptor descriptor) {

    if (descriptor == null) {

        setEditStatus(EditStatus.STATELESS);

        setEditMessage(null);

        return false;

    }

    String name = getName();

    if (name == null || name.isEmpty()) {

        setEditStatus(EditStatus.WARNING);

        setEditMessage("Object node has no name for type assignment");

        return false;

    }

    // look up the type in the model
    JsonTypeDescriptor foundType = descriptor.getType(name);

    if (foundType == null) {

        foundType = descriptor.getTypePerceptive(name);

    }

    if (foundType != null) {

        setJsonType(foundType);

        setEditStatus(EditStatus.OKAY);

        setEditMessage(null);

        return true;

    } else {

        setEditStatus(EditStatus.WARNING);

        setEditMessage("Type '" + name + "' not found in model");

        return false;

    }
}
```

#### 6.3.3 Type derivation for EditNodeProperty

```java

// EditNodeProperty.java
@Override
public boolean tryAssignType(JsonModelDescriptor descriptor) {

    if (descriptor == null) {

        setEditStatus(EditStatus.STATELESS);

        setEditMessage(null);

        return false;

    }

    EditNode parent = getParent();

    if (!(parent instanceof EditNodeObject)) {

        setEditStatus(EditStatus.WARNING);

        setEditMessage("Cannot resolve field: parent has no type");

        return false;

    }

    EditNodeObject parentObject = (EditNodeObject) parent;

    JsonTypeDescriptor parentType = parentObject.getJsonType();

    if (parentType == null) {

        setEditStatus(EditStatus.WARNING);

        setEditMessage("Cannot resolve field: parent has no type descriptor");

        return false;

    }

    String fieldName = getName();

    if (fieldName == null || fieldName.isEmpty()) {

        setEditStatus(EditStatus.WARNING);

        setEditMessage("Property has no name for field assignment");

        return false;

    }

    // resolve the field within the parent type.
    // Note: getFieldPerceptive(fieldName) was proposed in the concept,
    // but is not implemented. The implementation only uses getField().
    JsonFieldDescriptor foundField = parentType.getField(fieldName);

    if (foundField != null) {

        setJsonField(foundField);

        setEditStatus(EditStatus.OKAY);

        setEditMessage(null);

        return true;

    } else {

        setEditStatus(EditStatus.ERROR);

        setEditMessage("Field '" + fieldName + "' not found in type '" + parentType.getTypeName() + "'");

        return false;

    }
}
```

### 6.4 Tasks for this phase

- [x] implement `TypeParserService` with `ExecutorService` and `processQueue`.
- [x] implement the `parseNode` method (with hash check).
- [x] implement the `tryInferParentTypes` method for automatic type derivation.
- [x] adjust `tryAssignType` in `EditNodeObject` and `EditNodeProperty` (if needed).

---

## 8. Phase 7: Integration – everything together

### 7.1 Problem

All components must work together:

- `ParseState` in `EditNode`
- `lastParsedHash` in `EditNode`
- `parseQueue` in `EditTree`
- `TypeParserService` as the central parsing logic
- listeners for changes

### 7.2 Solution proposal: step-by-step integration

#### 7.2.1 Step 1: initialize EditTree

```java

// EditTree.java
public EditTree(EditNodeAbstract root, EditTimes weightMonitor) {

    super(root);

    this.weightMonitor = weightMonitor;

    this.parserService = new TypeParserService();

    this.parserService.addTypeParserListener(this);  // EditTree as listener
}

public void startParsing() {

    parserService.startForTree(this);

}

public void stopParsing() {

    parserService.shutdown();

}
```

#### 7.2.2 Step 2: EditTree as listener

```java

// EditTree.java
public class EditTree implements TypeParserListener {

    @Override
    public void onNodeRenamed(EditNodeAbstract node, String oldName) {

        addToParseQueue(node);

    }

    @Override
    public void onTypeChanged(EditNodeAbstract node) {

        addToParseQueue(node);

        // children must be reparsed too
        for (int i = 0; i < node.getChildCount(); i++) {

            EditNode child = node.getChildAt(i);

            if (child instanceof EditNodeAbstract) {

                addToParseQueue((EditNodeAbstract) child);

            }
        }
    }

    // implement further listener methods...
}
```

#### 7.2.3 Step 3: connect EditTree with the model

```java

// EditTree.java
public void setJsonModelDescriptor(JsonModelDescriptor descriptor) {

    this.jsonModelDescriptor = descriptor;

    // trigger a full reparse
    for (int i = 0; i < getRoot().getChildCount(); i++) {

        EditNode child = getRoot().getChildAt(i);

        if (child instanceof EditNodeAbstract) {

            addToParseQueue((EditNodeAbstract) child);

        }
    }
}
```

### 7.3 Tasks for this phase

- [x] integrate `TypeParserService` in `EditTree`.
- [x] implement `EditTree` as a `TypeParserListener`. (TypeParserService registers itself)
- [x] adjust `setJsonModelDescriptor` to trigger reparsing. (AP-5: async only, no synchronous double execution)
- [x] add `startParsing()` and `stopParsing()` in `EditTree`. (startParserService/stopParserService)

---

## 9. Phase 8: UI integration – feedback for the user

### 8.1 Problem

The user must get **feedback** about whether and how the parse process runs.

### 8.2 Requirements

| **Requirement** | **Description** |
|-----------------|-----------------|
| **Show ParseState** | the user should see whether a node is/was parsed. |
| **Show EditStatus** | the user should see validation errors. |
| **Show lastParsedHash** | (optional) the user should see whether a node is up to date. |

### 8.3 Solution proposal: UI integration

#### 8.3.1 ParseState → symbol

| **ParseState** | **Symbol** | **Description** |
|----------------|------------|------------------|
| NONE | ❓ | never parsed |
| EDITED | ⚠️ | edited, must be reparsed |
| PENDING | ⏳ | being parsed |
| DONE | ✅ | parsed successfully |

#### 8.3.2 EditStatus → color

| **EditStatus** | **Color** | **Description** |
|----------------|-----------|------------------|
| OKAY | green | no errors |
| WARNING | yellow | warning (e.g. type not found) |
| ERROR | red | error (e.g. field not found) |
| STATELESS | gray | no state |

#### 8.3.3 Example: UI renderer

```java

public class EditNodeRenderer {

    public String getSymbol(EditNode node) {

        ParseState parseState = node.getParseState();

        switch (parseState) {

            case NONE:     return "❓";

            case EDITED:   return "⚠️";

            case PENDING:  return "⏳";

            case DONE:     return "✅";

            default:        return "";
        }
    }

    public Color getColor(EditNode node) {

        EditStatus editStatus = node.getEditStatus();

        switch (editStatus) {

            case OKAY:      return Color.GREEN;

            case WARNING:   return Color.YELLOW;

            case ERROR:     return Color.RED;

            case STATELESS: return Color.GRAY;

            default:        return Color.BLACK;
        }
    }

    public String getTooltip(EditNode node) {

        StringBuilder tooltip = new StringBuilder();

        tooltip.append("Parse: ").append(node.getParseState());

        if (node.getEditMessage() != null) {

            tooltip.append(" | ").append(node.getEditMessage());
        }
        return tooltip.toString();
    }
}
```

#### 8.3.4 UI events

If the UI should be **reactive** (e.g. on changes of `ParseState` or `EditStatus`), a **listener on `EditNode` changes** can be registered:

```java

public interface EditNodeUIListener {

    void onParseStateChanged(EditNode node, ParseState oldState, ParseState newState);

    void onEditStatusChanged(EditNode node, EditStatus oldStatus, EditStatus newStatus);
}
```

### 8.4 Tasks for this phase

- [ ] implement a UI renderer for `ParseState` and `EditStatus`.
- [ ] display symbols and colors in the UI.
- [ ] add tooltips for `ParseState` and `EditMessage`.
- [ ] (optional) implement a listener for UI updates.

---

## 10. Phase 9: Testing – validation

### 9.1 Test strategy

| **Test type** | **Purpose** | **Examples** |
|---------------|-------------|--------------|
| **Unit tests** | test individual methods | `computeHash()`, `parseNode()` |
| **Integration tests** | test the interaction of the components | `TypeParserService` + `EditTree` |
| **Thread-safety tests** | check thread safety | several threads accessing `EditTree` |
| **UI tests** | test the UI integration | `ParseState` and `EditStatus` in the UI |

### 9.2 Test cases

#### 9.2.1 Unit tests

```java

@Test
public void testComputeHash() {

    EditNodeObject node = new EditNodeObject("test");

    long hash1 = node.computeHash();

    node.setName("test2");

    long hash2 = node.computeHash();

    assertNotEquals(hash1, hash2);
}

@Test
public void testParseStateTransitions() {

    EditNodeObject node = new EditNodeObject("test");

    assertEquals(ParseState.NONE, node.getParseState());

    node.setName("newName");

    assertEquals(ParseState.EDITED, node.getParseState());
}
```

#### 9.2.2 Integration tests

```java

@Test
public void testParsingWithModel() {

    EditTree tree = new EditTree(new EditNodeObject("root"), new EditTimes());

    JsonModelDescriptor model = new JsonModelDescriptor();

    model.addType(new JsonTypeDescriptor("Person"));

    tree.setJsonModelDescriptor(model);

    EditNodeObject person = new EditNodeObject("Person");

    tree.getRoot().addChild(person);

    tree.addToParseQueue(person);

    // wait until the parser is done
    await().atMost(1, SECONDS).until(() -> person.getParseState() == ParseState.DONE);

    assertEquals(EditStatus.OKAY, person.getEditStatus());
}
```

#### 9.2.3 Thread-safety tests

```java

@Test
public void testThreadSafety() {

    EditTree tree = new EditTree(new EditNodeObject("root"), new EditTimes());

    JsonModelDescriptor model = new JsonModelDescriptor();

    tree.setJsonModelDescriptor(model);

    // several threads add nodes at the same time
    Runnable task = () -> {

        for (int i = 0; i < 100; i++) {

            EditNodeObject node = new EditNodeObject("Node" + i);

            tree.getRoot().addChild(node);

        }
    };

    Thread t1 = new Thread(task);

    Thread t2 = new Thread(task);

    t1.start();

    t2.start();

    t1.join();

    t2.join();

    // check that all nodes were added
    assertEquals(200, tree.getRoot().getChildCount());
}
```

### 9.3 Tasks for this phase

- [ ] write unit tests for `ParseState`, `lastParsedHash`, `computeHash()`.
- [ ] write integration tests for `TypeParserService` + `EditTree`.
- [ ] write thread-safety tests.
- [ ] write UI tests (if the UI is implemented).

---

## Appendix: code snippets (examples)

### 1. Complete example: EditNodeAbstract

```java

public abstract class EditNodeAbstract implements EditNode {

    private ParseState parseState = ParseState.NONE;

    private long lastParsedHash;

    public ParseState getParseState() { return parseState; }

    public void setParseState(ParseState state) { this.parseState = state; }

    public long getLastParsedHash() { return lastParsedHash; }

    public void setLastParsedHash(long hash) { this.lastParsedHash = hash; }

    public long computeHash() {

        return Objects.hash(
            getName(),
            getValue(),
            getClass(),
            getChildCount(),
            getJsonType(),
            getJsonField()
        );
    }

    @Override
    public void setName(String name) {

        this.name = name;
        setParseState(ParseState.EDITED);

        EditTree tree = getEditTree();

        if (tree != null) {

            tree.addToParseQueue(this);

        }
    }
}
```

### 2. Complete example: EditTree

```java

public class EditTree implements TypeParserListener {

    private final ConcurrentLinkedQueue<EditNodeAbstract> parseQueue = new ConcurrentLinkedQueue<>();

    private final Set<EditNodeAbstract> pendingNodes = ConcurrentHashMap.newKeySet();

    private TypeParserService parserService;

    private JsonModelDescriptor jsonModelDescriptor;

    public EditTree(EditNodeAbstract root, EditTimes weightMonitor) {

        super(root);

        this.weightMonitor = weightMonitor;

        this.parserService = new TypeParserService();

        this.parserService.addTypeParserListener(this);

    }

    public void startParsing() {

        parserService.startForTree(this);

    }

    public void stopParsing() {

        parserService.shutdown();

    }

    public void addToParseQueue(EditNodeAbstract node) {

        if (pendingNodes.add(node)) {

            parseQueue.add(node);

        }
    }

    public ConcurrentLinkedQueue<EditNodeAbstract> getParseQueue() {

        return parseQueue;

    }

    public Set<EditNodeAbstract> getPendingNodes() {

        return pendingNodes;

    }

    public void setJsonModelDescriptor(JsonModelDescriptor descriptor) {

        this.jsonModelDescriptor = descriptor;

        // trigger a full reparse
        for (int i = 0; i < getRoot().getChildCount(); i++) {

            EditNode child = getRoot().getChildAt(i);

            if (child instanceof EditNodeAbstract) {

                addToParseQueue((EditNodeAbstract) child);

            }
        }
    }

    public JsonModelDescriptor getJsonModelDescriptor() {

        return jsonModelDescriptor;

    }

    // TypeParserListener methods
    @Override
    public void onNodeRenamed(EditNodeAbstract node, String oldName) {

        addToParseQueue(node);

    }

    @Override
    public void onTypeChanged(EditNodeAbstract node) {

        addToParseQueue(node);

        for (int i = 0; i < node.getChildCount(); i++) {

            EditNode child = node.getChildAt(i);

            if (child instanceof EditNodeAbstract) {

                addToParseQueue((EditNodeAbstract) child);

            }
        }
    }

    // further listener methods...
}
```

---

## Summary

| **Phase** | **Goal** | **Tasks** |
|-----------|----------|-----------|
| 1 | preparation | check infrastructure, create new fields/classes |
| 2 | ParseState | create and integrate the `ParseState` enum |
| 3 | lastParsedHash | implement hash computation and storage |
| 4 | threading | implement `TypeParserService` with thread pool and queue |
| 5 | listener | create `TypeParserListener` and integrate it in `EditTree`/`EditNode` |
| 6 | TypeParserService | implement the core parsing logic |
| 7 | integration | bring all components together |
| 8 | UI integration | implement feedback for the user |
| 9 | testing | write unit, integration and thread-safety tests |

---

**Note**: this document is meant as a **guide for developers**. Each phase can be implemented and tested independently. The order of the phases should be kept, however, because later phases depend on earlier ones.

## References (research, 2025–2026) — incremental / fault-tolerant parsing

- tree-sitter (incremental, error-tolerant parsing): https://github.com/tree-sitter/tree-sitter
- Roslyn red-green incremental reparsing: https://ori-lang.com/docs/compiler-design/04-parser/incremental-parsing/
- Gafter, Toy Incremental Parser: https://github.com/gafter/Toy-Incremental-Parser
