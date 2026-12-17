# Implementation of the Lightweight On-the-Fly Type Assignment

## Overview

This implementation adds an automatic type assignment between the EditTree/EditNode hierarchy and JsonModelDescriptor. The assignment happens on-the-fly at various trigger points.

## Important update: EditStatus enum

**New in this version:** the edit status structure was migrated from string constants to a type-safe enum (`EditStatus.java`), analogous to `EdCursor.java`. This offers:

- **type safety** instead of string comparisons
- **better IDE support** with autocomplete and type checking
- **extended utility methods** like `isError()`, `isWarning()`, etc.
- **backward compatibility** through `@Deprecated` string constants in `EditNode.java`

## Implemented components

### 1. EditNode interface (`EditNode.java`)

- **Added**: import for `JsonModelDescriptor`
- **Added**: `tryAssignType(JsonModelDescriptor descriptor)` method with a default implementation
  - sets the `EditStatus.OKAY` status and clears error messages
  - can be overridden by subclasses
- **Changed**: `getEditStatus()` return type from `Object` to `EditStatus`
- **Changed**: `getEditMessage()` return type from `Object` to `String`
- **Deprecated**: string constants `EDIT_STATELESS`, `EDIT_OKAY`, `EDIT_WARNING`, `EDIT_ERROR` marked `@Deprecated`

### 2. EditNodeAbstract (`EditNodeAbstract.java`)

- **Added**: `editTree` field (weak reference to the EditTree)
- **Added**: `getEditTree()` and `setEditTree(EditTree)` methods
- **Modified**: `addChildPhase1()` - sets the tree reference for new children
- **Modified**: `removeChild()` - sets the tree reference to null for removed children

### 3. EditNodeObject (`EditNodeObject.java`)

- **Added**: import for `JsonModelDescriptor`
- **Implemented**: `tryAssignType(JsonModelDescriptor descriptor)`
  - searches for a `JsonTypeDescriptor` via `descriptor.getType(name)` or `getTypePerceptive(name)`
  - on success: sets `jsonType`, status `EditStatus.OKAY`
  - on failure: status `EditStatus.WARNING` with an error message
- **Modified**: `setName()` - triggers `assignTypesForNode(this)` if a tree is available

### 4. EditNodeProperty (`EditNodeProperty.java`)

- **Added**: imports for `JsonModelDescriptor` and `JsonTypeDescriptor`
- **Implemented**: `tryAssignType(JsonModelDescriptor descriptor)`
  - checks whether the parent is an `EditNodeObject` with a `jsonType`
  - searches for a `JsonFieldDescriptor` via `parentType.getField(fieldName)`
  - on success: sets `jsonField`, status `EditStatus.OKAY`
  - on failure: status `EditStatus.ERROR` with an error message
- **Modified**: `setName()` - triggers `assignTypesForNode(this)` if a tree is available
- **Modified**: `setType()` - triggers `assignTypesForNode(this)` if a tree is available

### 5. EditNodePropertyArr (`EditNodePropertyArr.java`)

- **Added**: imports for `JsonModelDescriptor` and `JsonTypeDescriptor`
- **Implemented**: `tryAssignType(JsonModelDescriptor descriptor)`
  - similar to EditNodeProperty, but with an additional check for array types
  - checks: `foundField.isAsArray() || foundField.isAsListOrArray()`
  - on success: sets `jsonField`, status `EditStatus.OKAY`
  - on a non-array field: status `EditStatus.ERROR` with a specific error message

### 6. EditTree (`EditTree.java`)

- **Added**: `assignTypesFromModel()` - walks the whole tree (DFS) and calls `tryAssignType()`
- **Added**: `assignTypesRecursive()` - recursive helper method for type assignment
- **Added**: `assignTypesForNode(EditNodeAbstract node)` - assigns types for a node and its children
- **Modified**: `setJsonModelDescriptor()` - calls `assignTypesFromModel()` after setting
- **Modified**: `EditTree(EditNodeAbstract, EditTimes)` - sets the tree reference for the root node
- **Modified**: `addNode()` - calls `tryAssignType()` for new nodes
- **Modified**: `addNewChild()` - calls `tryAssignType()` for new nodes
- **Modified**: `addChild()` - calls `tryAssignType()` for new nodes

### 7. MoveNodeCommand (`MoveNodeCommand.java`)

- **Modified**: `doExecute()` - calls `assignTypesForNode()` for all moved nodes
- **Modified**: `doUndo()` - calls `assignTypesForNode()` for all moved nodes

### 8. PasteFromStashCommand

- **No changes needed**: type assignment happens automatically via `addNode()` in `AbstractEditCommand.doAdd()`

## Trigger points

Type assignment is triggered automatically on the following events:

| Situation | Trigger | Method |
|-----------|---------|--------|
| New node is created | `EditTree.addNode()`, `EditTree.addNewChild()`, `EditTree.addChild()` | `tryAssignType()` on the new node |
| Node is moved | `MoveNodeCommand.execute()`, `MoveNodeCommand.doUndo()` | `assignTypesForNode()` on the moved node |
| Model descriptor is set | `EditTree.setJsonModelDescriptor()` | `assignTypesFromModel()` on the root |
| Node attribute changes | `EditNode.setName()`, `EditNodeProperty.setType()` | `assignTypesForNode()` on the affected node |
| Tree is imported | `PasteFromStashCommand` via `addNode()` | `tryAssignType()` on the new nodes |

## Status marking

### EditStatus enum (new)

**Path:** `de.jare.jsoncasted.editor.core.EditStatus`

Enum implemented analogously to `EdCursor.java` with:

- **Enum constants:** `STATELESS`, `OKAY`, `WARNING`, `ERROR`
- **Integer constants:** `STATELESS_VALUE=0`, `OKAY_VALUE=1`, `WARNING_VALUE=2`, `ERROR_VALUE=3`
- **Utility methods:** `get(String literal)`, `getByName(String name)`, `get(int value)`, `VALUES`
- **Instance methods:** `getValue()`, `getName()`, `getLiteral()`, `toString()`
- **Helper methods:** `isError()`, `isWarning()`, `isOkay()`, `isStateless()`

The status constants are used:

- `EditStatus.STATELESS` – neutral state (no model set)
- `EditStatus.OKAY` – ✅ type/field successfully assigned
- `EditStatus.WARNING` – ⚠️ type/field not found, but not critical
- `EditStatus.ERROR` – ❌ critical problem (e.g. field does not exist in the parent type)

### Migration from string constants

**Deprecated:** the old string constants `EDIT_STATELESS`, `EDIT_OKAY`, `EDIT_WARNING`, `EDIT_ERROR` in `EditNode.java` are marked `@Deprecated` and point to the new `EditStatus` enum. Existing code keeps working but should be migrated.

## Specific logic per node type

### EditNodeObject
1. gets the node name via `getName()`
2. searches the type via `descriptor.getType(name)` or `descriptor.getTypePerceptive(name)`
3. on success: `setJsonType(foundType)`, status `EditStatus.OKAY`
4. on failure: status `EditStatus.WARNING`, message: `"Type '{name}' not found in model"`

### EditNodeProperty
1. checks whether the parent is an `EditNodeObject`
2. checks whether the parent has a `jsonType`
3. gets the parent type and the field name
4. searches the field via `parentType.getField(fieldName)`
5. on success: `setJsonField(foundField)`, status `EditStatus.OKAY`
6. on failure: status `EditStatus.ERROR`, message: `"Field '{name}' not found in type '{typeName}'"`

### EditNodePropertyArr
1. same logic as EditNodeProperty
2. additional check: `foundField.isAsArray() || foundField.isAsListOrArray()`
3. on a non-array field: status `EditStatus.ERROR`, message: `"Field '{name}' in type '{typeName}' is not an array type"`

## Advantages

- **Automatic**: no manual call needed, triggered on changes
- **Fast**: minimal overhead, simple lookups
- **User-friendly**: immediate visual feedback about the status
- **Simple**: no complex validation logic, only direct assignment
- **Incremental**: individual nodes can be re-checked on demand

## Limitations

- **Simple logic**: only direct type/field lookups, no complex constraints
- **No hierarchy check**: no validation of inheritance hierarchies
- **No required fields**: does not check whether all mandatory fields of a type are present
- **No cross-references**: no validation of wood links or references
- **No aggregated reports**: no central error reporting, only per-node status

## Next steps

- integration into the UI for displaying the status colors/styles
- unit tests for the type assignment
- integration tests for the trigger points
