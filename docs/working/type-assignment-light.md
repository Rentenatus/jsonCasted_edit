# Type Assignment — Lightweight Solution (On-the-Fly)

## 🎯 Objective

Lightweight, automatic assignment of `JsonTypeDescriptor`/`JsonFieldDescriptor` to `EditNode` instances during editing, with immediate status marking on mismatch.

**Purpose:**
- automatic type assignment without a manual call
- fast feedback to the user about inconsistent nodes
- minimal performance overhead

---

## 🔄 Trigger points

Type assignment is triggered automatically on the following events:

| Situation | Trigger | Method |
|-----------|---------|--------|
| New node is created | `EditTree.addNode()`, `EditNodeAbstract.deepCopy()` | after creation |
| Node is moved | `MoveNodeCommand.execute()` | after the move |
| Model descriptor is set | `EditTree.setJsonModelDescriptor()` | after setting |
| Node attribute changes | `EditNode.setName()`, `EditNodeProperty.setType()` | after the change |
| Tree creation/import | `EditTree()` (constructor with JSON), `PasteFromStashCommand` | after initialization |

---

## 🏗️ Implementation strategy

### EditStatus enum (new)

**Path:** `de.jare.jsoncasted.editor.core.EditStatus`

Enum implemented analogously to `EdCursor.java` for type safety:

- **Enum constants:** `STATELESS`, `OKAY`, `WARNING`, `ERROR`
- **Integer constants:** `STATELESS_VALUE=0`, `OKAY_VALUE=1`, `WARNING_VALUE=2`, `ERROR_VALUE=3`
- **Utility methods:** `get(String literal)`, `getByName(String name)`, `get(int value)`, `VALUES`
- **Helper methods:** `isError()`, `isWarning()`, `isOkay()`, `isStateless()`

**Migration:** the old string constants `EDIT_*` in `EditNode.java` are marked `@Deprecated`.

---

### A. EditTree level — central iteration

**Method:** `EditTree.assignTypesFromModel()`

**Responsibility:**
- iteration through the whole tree (BFS or DFS)
- calling `tryAssignType()` on every node
- called on model change: `EditTree.setJsonModelDescriptor(JsonModelDescriptor)` → automatic call of `assignTypesFromModel()`

**Iteration algorithm:**
```
start at root
├── for each child: tryAssignType()
├── recursive or iterative (stack-based for DFS)
└── set status/JsonType on every node
```

**Choice of iteration:**
- **BFS (breadth-first):** good for flat trees, uniform processing
- **DFS (depth-first):** good for deep hierarchies, stack-based or recursive

---

### B. Node level — dedicated logic per node type

Every `EditNode` implements (or inherits) the method:

**Method:** `tryAssignType(JsonModelDescriptor modelDescriptor)`

**Return:** `boolean` (true = type assigned, false = problem found)

#### Implementation per node type:

**1. EditNodeObject**
```
Logic:
1. get: node.getName() → search name
2. search: modelDescriptor.getType(name) or modelDescriptor.getTypePerceptive(name)
3. if found:
   - node.setJsonType(foundType)
   - node.setEditStatus(EditStatus.OKAY)
   - node.setEditMessage(null)
   - return true
4. if not found:
   - node.setEditStatus(EditStatus.WARNING)
   - node.setEditMessage("Type '" + name + "' not found in model")
   - return false
```

**2. EditNodeProperty**
```
Logic:
1. check: does the parent have a JsonTypeDescriptor? (node.getParent() instanceof EditNodeObject)
2. if the parent is not an EditNodeObject or has no JsonType:
   - node.setEditStatus(EditStatus.WARNING)
   - node.setEditMessage("Cannot resolve field: parent has no type")
   - return false
3. if the parent has a JsonType:
   - get: parentType = parent.getJsonType()
   - get: fieldName = node.getName()
   - search: parentType.getField(fieldName)
   - if found:
     - node.setJsonField(foundField)
     - node.setEditStatus(EditStatus.OKAY)
     - node.setEditMessage(null)
     - return true
   - if not found:
     - node.setEditStatus(EditStatus.ERROR)  // stricter error class
     - node.setEditMessage("Field '" + fieldName + "' not found in type '" + parentType.getTypeName() + "'")
     - return false
```

**3. EditNodePropertyArr**
```
Logic: like EditNodeProperty, but:
- additionally check: node.getType() == JsonNodeType.ARRAY
- the field must support array type (JsonFieldDescriptor.isArray())
```

---

### C. Status marking

**Status constants (EditStatus enum):**

- `EditStatus.STATELESS` – neutral state
- `EditStatus.OKAY` – ✅ type/field successfully assigned
- `EditStatus.WARNING` – ⚠️ type/field not found, but not critical
- `EditStatus.ERROR` – ❌ critical problem (e.g. field does not exist in the parent type)

**Note:** the old string constants `EDIT_*` in `EditNode.java` are marked `@Deprecated` and should be replaced by `EditStatus`.

**Error messages:**
- short, concise messages for the UI display
- example: `"Type 'Person' not found"`, `"Field 'age' missing in 'Person'"`

---

## ✅ Advantages

| Advantage | Description |
|-----------|-------------|
| **Automatic** | no manual call needed, triggered on changes |
| **Fast** | minimal overhead, simple lookups |
| **User-friendly** | immediate visual feedback about the status |
| **Simple** | no complex validation logic, only direct assignment |
| **Incremental** | individual nodes can be re-checked on demand |

---

## ❌ Limitations / disadvantages

| Limitation | Description |
|------------|-------------|
| **Simple logic** | only direct type/field lookups, no complex constraints |
| **No hierarchy check** | no validation of inheritance hierarchies |
| **No required fields** | does not check whether all mandatory fields of a type are present |
| **No cross-references** | no validation of wood links or references |
| **No aggregated reports** | no central error reporting, only per-node status |

---

## 🎯 Integration

### In EditTree
```java

public void setJsonModelDescriptor(JsonModelDescriptor descriptor) {

    this.jsonModelDescriptor = descriptor;

    assignTypesFromModel(); // automatic assignment on model change
}

public void assignTypesFromModel() {

    if (jsonModelDescriptor != null) {

        assignTypesRecursive(getRoot(), jsonModelDescriptor);

    }
}

private void assignTypesRecursive(EditNodeAbstract node, JsonModelDescriptor descriptor) {

    node.tryAssignType(descriptor);

    for (EditNode child : node.getChildren()) {

        assignTypesRecursive((EditNodeAbstract) child, descriptor);

    }
}
```

### In EditNode (interface)
```java

/**
 * Tries to assign the matching type/field from the model.
 *
 * Sets the descriptor on success, the edit status on failure.
 *
 * @param descriptor the current JsonModelDescriptor
 * @return true if the assignment succeeded, false otherwise
 */
default boolean tryAssignType(JsonModelDescriptor descriptor) {

    // default implementation: OKAY, can be overridden by subclasses
    this.setEditStatus(EditStatus.OKAY);

    this.setEditMessage(null);

    return true;
}
```

---

## 📝 Summary

The lightweight solution offers:

- **automatic type assignment** on changes
- **immediate status feedback** for the user
- **minimal overhead** for interactive editing
- **simple extensibility** per node type

**Suitable for:** interactive editing, fast feedback cycles, simple consistency checks.

**Not suitable for:** complex validation rules, comprehensive model checks, batch operations.
