# jsonCasted Edit - A Modular JSON Editing Framework

**jsonCasted Edit** encapsulates JSON editing in a UI-independent way. The same core logic powers both the **Wood Json Jack Editor** (Swing GUI) and any future frontend like an **MCP Server**.

---

## Support
If you like this project, consider [supporting the author](https://github.com/sponsors/Rentenatus).

---

## Architecture Overview

The system has **three cleanly separated layers**:

```
┌─────────────────────────────────────────────────────────────────┐
│                    APPLICATION LAYERS                           │
├─────────────────────────────────────────────────────────────────┤
│                                                                 │
│  FRONTEND LAYER (UI-Specific)                                   │
│  ┌─────────────────┐    ┌─────────────────┐                     │
│  │ Wood Json Jack  │    │   MCP Server    │                     │
│  │  (Swing GUI)    │    │ (Text/JSON API) │                     │
│  └────────┬────────┘    └────────┬────────┘                     │
│           │                      │                              │
│           └──────────┬───────────┘                              │
│                      │ both use:                                │
│                      v                                          │
│  EDITING CORE LAYER (UI-Agnostic)                               │
│  ┌─────────────────────────────────────────────────────┐        │
│  │  de.jare.jsoncasted.editor.*                        │        │
│  │  • EditTree (central tree container)                │        │
│  │  • EditNode hierarchy (EditNodeAbstract)            │        │
│  │  • EditCommand pattern (Add, Delete, Copy, Paste)   │        │
│  │  • ClipboardManager (multi-stash system)            │        │
│  │  • HistoryManager (command history)                 │        │
│  │  • Model descriptor integration (JsonModelDescriptor)│        │
│  │  • NO Swing/UI dependencies                         │        │
│  └─────────────────────────────────────────────────────┘        │
│                       │                                         │
│                       v                                         │
│  JSONCASTED CORE LIBRARY (UI-Agnostic Foundation)               │
│  ┌─────────────────────────────────────────┐                    │
│  │  JSON Processing, Type System,          │                    │
│  │  Reference Resolution (Wood mechanism)  │                    │
│  │  • JsonNode (OBJECT, ARRAY, STRING, ...)│                    │
│  │  • JsonModel (type registry)            │                    │
│  │  • JsonClass, JsonInter, JsonField      │                    │
│  │  • WoodProvider, WoodResolver           │                    │
│  │  • ParserService, ConvertService        │                    │
│  │  • JsonWriter, BuilderService           │                    │
│  │  • ZERO UI dependencies                 │                    │
│  └─────────────────────────────────────────┘                    │
└─────────────────────────────────────────────────────────────────┘

---

## Type Assignment & Validation

### On-the-Fly Type Assignment

Automatic, asynchronous type assignment between EditTree/EditNode hierarchy and JsonModelDescriptor:

- **TypeParserService**: Background parser with a fixed thread pool (2 threads) that processes a parse queue
- **ParseState Enum**: Tracks parsing state per node (`NONE`, `EDITED`, `PENDING`, `DONE`)
- **EditStatus Enum**: Type-safe status marking (`STATELESS`, `OKAY`, `WARNING`, `ERROR`)
- **Hash-based incremental re-parsing**: `computeHash()` includes name, value, child count, and type descriptors (jsonType/jsonField) to detect changes efficiently
- **TypeParserListener**: Interface for node change notifications (name, value, type, child add/remove) that trigger re-parsing
- **Thread-safety**: Shared fields (`parseState`, `lastParsedHash`, `jsonType`, `jsonField`, `editStatus`, `editMessage`, `editTree`) are `volatile`
- **Root type assignment**: Configurable via `EditTree.setRootType()` — no hardcoded type names
- **Triggers**: Node creation, moves, model changes, name/type changes (all asynchronous via parse queue)

### Heavy Validation Framework

Comprehensive validation with detailed diagnostics:
- **ValidationContext**: Path tracking and error collection with iterator-based path string generation
- **ValidatorRegistry**: Pluggable validator system
- **Severity Levels**: ERROR, WARNING, INFO
- **Explicit Invocation**: Called before save operations, exports, or on user request

---

## Projects

### jsonCasted - Core Library

The **UI-agnostic JSON processing engine** with:

| Feature | Implementation |
|---------|---------------|
| Type-safe casting | JsonModel + JsonClass type registry |
| Interface/abstract class support | JsonInter with whitelisted implementations |
| Polymorphic objects | `_class` field + inline `(Type){...}` notation |
| Cross-resource references | Wood mechanism (`_woodLink`, `_woodObjectId`, `_woodProviders`) |
| Security | Whitelist-based construction (no arbitrary instantiation) |
| Validation | Extensible validation framework with severity levels |
| Meta-modeling | Self-describing models that can be edited themselves |

#### Wood Reference System

Enables EMF-like resource management in pure JSON:

```json
{
  "_woodProviders": [{"synonym": "save", "filename": "data.json"}],
  "object": {"_woodObjectId": "123", "_class": "MyClass", "value": "test"},
  "reference": {"_woodLink": "save::123"}
}
```

- `_woodProviders`: Declares external JSON files
- `_woodObjectId`: Unique ID within a resource
- `_woodLink`: Reference format is `"synonym::id"`
- `this::id` or `self::id`: Self-reference within same file

**Resolution Process:**
1. Parse main JSON → JsonSystem with JsonResource
2. Extract `_woodProviders` → load external files
3. Build `LinkingSet` (objectIdMap + linkMap)
4. Iteratively resolve all `_woodLink` references
5. Return `WoodResolution` (resolved objects + unresolved keys + exceptions)

#### Model Pipeline

```
JSON Text → JsonNode (tree) → JsonNode + Type → JsonItem → Java Objects
     ↓            ↓                ↓              ↓
  Parse        Attach           Convert        Build
  Service      _class           Service        Service
```

Every stage is **explicit and introspectable**, enabling:
- Editor tools to visualize/manipulate at any level
- Self-describing models (export as description, edit the description)
- Validation at each stage
- Easy debugging


---

### Wood Json Jack - Swing Editor

The **graphical JSON editor** built on jsonCasted.

#### Features

- Tree-based editing with custom renderer/editor
- Property inspector for detailed editing
- Cross-resource reference support
- Polymorphic type support with `_class` selection
- Undo/Redo with unlimited history
- Multi-stash clipboard (preserves hierarchy and expansion state)
- Multiple tabs for different files
- Theming support (FlatLaf)
- Real-time validation feedback

---

## Editing Core - UI-Agnostic Logic

The **heart of the architecture** - all editing logic without any UI dependencies.

### EditNode Hierarchy

```
EditNode (sealed interface)
   ↑
EditNodeAbstract (abstract base class)
   ├── EditNodeObject (container: children, JsonTypeDescriptor)
   └── EditNodeProperty (leaf: name, value, type, JsonFieldDescriptor)
          └── EditNodePropertyArr (array property, JsonFieldDescriptor)
```

**EditNodeAbstract** manages:
- `editId`: Unique identifier for undo/redo tracking
- `leftRange`, `rightRange`: Interval labeling for efficient tree operations
- `timesRange`: Version tracking for conflict resolution
- `parent`: Parent node reference
- `children`: Child node list
- `cachedWeight`: Performance optimization for tree operations
- **EditStatus**: Type-safe status enumeration (`STATELESS`, `OKAY`, `WARNING`, `ERROR`) for validation state

**EditNodeObject** extends EditNodeAbstract with:
- `objektValue`: The object name/value
- `objektInfo`: Additional info string
- `objektId`: Unique object identifier
- `jsonType`: Reference to `JsonTypeDescriptor` from the model layer

**EditNodeProperty** extends EditNodeAbstract with:
- `propName`: Property name
- `primValue`: Primitive value
- `type`: `JsonNodeType` (NULL, STRING, NUMBER, BOOLEAN, ARRAY, OBJECT)
- `jsonField`: Reference to `JsonFieldDescriptor` from the model layer

**EditNodePropertyArr** extends EditNodeProperty for array-specific behavior.

**Key difference from JsonNode:** EditNode adds editing metadata (ID, ranges, hierarchy, model references) that enables undo/redo, clipboard, change tracking, and integration with the jsonCasted type system.

### EditTree - Central Tree Structure

The **EditTree** class is the central container for the editable JSON tree:
- Manages the root `EditNodeAbstract`
- Provides fast node lookup by ID, leftRange, and timesRange
- Maintains `EditTimes` for weight monitoring
- Supports cross-tree reference resolution via `EditLinkingSet`
- **Model Integration**: Contains `JsonModelDescriptor` reference for type system integration

```java
EditTree tree = new EditTree("root");
EditNodeAbstract root = tree.getRoot();
JsonModelDescriptor modelDescriptor = tree.getJsonModelDescriptor();
tree.setJsonModelDescriptor(modelDescriptor);
```

### Model Descriptor Integration

The editing core integrates with the jsonCasted model layer through descriptor references:

| EditNode Type | Descriptor Reference | Purpose |
|---------------|---------------------|---------|
| EditTree | `JsonModelDescriptor` | Complete model with all type definitions |
| EditNodeObject | `JsonTypeDescriptor` | Type information for objects |
| EditNodeProperty | `JsonFieldDescriptor` | Field definitions and constraints |
| EditNodePropertyArr | `JsonFieldDescriptor` | Array field definitions |

The **JsonModelDescriptor** contains:
- `JsonDefinitionsDescriptor definitionsRoot`: Hierarchical definition scopes
- `JsonTypeDescriptor` instances: Type registry with field definitions
- Support for repository descriptors (cross-model references)

### Command Pattern

All edits are commands.

**Available Commands:**
- `AddNodeCommand`: Add child to parent
- `DeleteNodeCommand`: Remove nodes
- `CopyToStashCommand`: Copy to clipboard stash
- `CutToStashCommand`: Cut to clipboard stash
- `PasteFromStashCommand`: Paste from stash

### Clipboard System

**Multi-stash system** with:
- Named stashes ("default", "backup", etc.)
- Hierarchical structure preservation
- Expansion state preservation (which nodes were expanded)
- Cross-file copy/paste support

### Undo/Redo Management

```java
// TreeEditorModel facade (see de.jare.jsoncasted.editor.TreeEditorAbstract)
editor.executeCommand(new AddNodeCommand(parent, child));
editor.undo();  // Undo last command
editor.redo();  // Redo last undone command
editor.addListener(historyListener);  // HistoryEvent notifications for UI updates
// low level: de.jare.jsoncasted.editor.events.HistoryManager
```

**Features:**
- Unlimited undo/redo (memory limited)
- Command grouping for atomic operations
- Listener notifications for UI updates
- Skip tracking for non-editing commands

---

## Design Principles

### 1. Separation of Concerns

Each layer has a single, well-defined responsibility:
- **jsonCasted Core**: JSON parsing, type system, reference resolution
- **Editing Core**: Node manipulation, commands, undo/redo, clipboard
- **Frontend**: User interaction, presentation

### 2. UI-Agnostic Core

- No Swing dependencies in jsonCasted or editing core
- Pure Java data structures (JsonNode, EditNode, EditCommand)
- Clear interfaces between layers
- Event-based communication

### 3. Explicit Over Implicit

- Multi-stage pipeline vs. magic deserialization
- Explicit `_class` field vs. automatic type detection
- Explicit `_woodLink` syntax vs. hidden references
- Explicit model definitions vs. implicit conventions

### 4. Self-Describing Models

Models can export themselves as descriptions, which can then be edited. The editing core maintains references to these descriptors:

```java
// Create model descriptor from jsonCasted core
JsonModelDescriptor descriptor = jsonModel.describe();

// Set descriptor on EditTree for type-aware editing
EditTree editTree = new EditTree("root");
editTree.setJsonModelDescriptor(descriptor);

// descriptor can be serialized, edited, version controlled
// EditNode instances reference specific type/field descriptors
```

**JsonDefinitionsDescriptor** provides hierarchical definition scopes:
- Nested definition trees
- Canonical type name registry
- Cross-repository type resolution
- Validation support for definition consistency

### 5. Safety First

- Whitelist-based construction (no arbitrary class instantiation)
- Validation at every stage (syntax, type, whitelist)
- No arbitrary code execution
- Immutable where appropriate (WoodProvider, JsonNode internals)

---

## Use Cases

| Use Case | jsonCasted Features | Editing Core Features |
|----------|---------------------|------------------------|
| Game Data Editing | Polymorphic types, Wood references | Undo/redo, clipboard, EditTree |
| Configuration Management | JsonModel, validation | Commands, history, descriptor integration |
| Plugin Systems | Whitelist construction | EditNode manipulation, type awareness |
| Modding Tools | Cross-resource references | Multi-stash clipboard, EditTree |
| AI-Generated JSON | Security, validation | Full editing pipeline, model descriptors |
| EMF Alternative | WoodProvider, WoodResolver | EditNode hierarchy, JsonModelDescriptor |
| Type-Aware Editing | JsonTypeDescriptor, JsonFieldDescriptor | EditNodeObject/Property descriptor references |

---


## REST Server and Python API (`server/`, `server/rest/`, `python_api/`)

The editing core is also reachable without Swing:

- **`server/`** — in-process API: `JsonEditDriver` (12 session operations: load, tree, node, search, validate, edit, undo/redo, diff, save, close) implemented by `JsonEditServer` with session map, `allowedRoots` path containment and size limits (`jsoncasted.maxFileBytes` etc.).
- **`server/rest/`** — HTTP front for external clients on top of the driver: JDK `HttpServer` (no extra dependencies), bound to `127.0.0.1` on an ephemeral port, bearer token + Host-header allowlist (DNS-rebinding guard), `JsonEditErrorType` → HTTP status mapping. Start with `java -cp … de.jare.jsoncasted.server.rest.RestServer <allowedRoot>`; see `docs/concepts/CONCEPT_REST_Python_API.md` §3 for the endpoint list and curl examples.
- **`python_api/`** — Python bridge in three modes: **JPype** (`jce_api.JceApi.connect(classpath=…)` — Python hosts the JVM, like `pip install bpy`), **REST client** (`jce_api.RestClient`, stdlib-only), and the **`_woodScript` hook**: a `_woodScript` entry in a JSON file runs a Python script as a persistent JSON-Lines subprocess on every committed command (debounced, never on the EDT, reentrancy/depth/origin guards). The Python package (`jce_api`, `jce_model_export`, `jce_model_import`) installs via `pip install -e .` from `src/de/jare/jsoncasted/python_api/resources/python/`; `jce_model_export`/`jce_model_import` convert pydantic models ↔ jc Description-JSON in both directions (Java stays master for parse/link-resolution/validation; Python builds real pydantic objects). Details: `docs/concepts/CONCEPT_REST_Python_API.md`.

---

## Status

**Active Development**

Both jsonCasted and Wood Json Jack are actively maintained. The architecture is stable and proven effective for complex JSON editing scenarios. The next focus is formalizing the editing core as a reusable module.

---

## License

Differentiated by package:

| Scope | License |
|---|---|
| All Java code of jsonCasted_edit — `editor.*`, `server/` (`JsonEditServer`, `JsonEditDriver`, …), `server/rest/` (`RestServer`, `RestRoutes`, …) — and the tests of these packages | **Eclipse Public License v2.0 (EPL-2.0)** — see the header of each file and <http://www.eclipse.org/legal/epl-v20.html> |
| `python_api/` Java glue (`ScriptHook`, `ScriptRunner`, `PythonScript`, `PythonProcessBridge`) and the Python package `jce_api` (`src/de/jare/jsoncasted/python_api/resources/python/`, declared as `license = { text = "MIT" }` in its `pyproject.toml`) | **MIT License** |

The MIT island exists deliberately: `python_api` is the embeddable bridge meant to be
consumed by the MIT-licensed **rewisp** MCP server, so it stays MIT to avoid license
friction. Everything else in this repository is EPL-2.0.

---

## Contributing

Contributions are welcome! Key areas:
- New frontends (MCP server, web UI, CLI)
- New type builders
- Validation rules
- Performance optimizations
- Documentation improvements

---

*Generated by Mistral Vibe. Co-Authored-By: Mistral Vibe <vibe@mistral.ai>*
