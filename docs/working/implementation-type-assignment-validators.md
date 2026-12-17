# Implementation of the Heavyweight Validators World

## Overview

This implementation adds a comprehensive validation framework for the consistency between the EditTree/EditNode hierarchy and JsonModelDescriptor. In contrast to the lightweight on-the-fly solution, this validators world is called explicitly and offers detailed diagnostics.

## Implemented components

### 1. Base classes

#### Severity.java
- **Enum** with three levels: `ERROR`, `WARNING`, `INFO`
- serves to categorize diagnostics by severity

#### EditNodeDiagnostic.java
- **Main class** for individual diagnostic entries
- contains: `severity`, `code`, `message`, `sourceNode`, `modelContext`, `relatedData`
- **Factory methods**: `error()`, `warning()`, `info()` for easy creation
- **Helper methods**: `isError()`, `isWarning()`, `isInfo()`

#### ValidationResult.java
- **Collection class** for all diagnostics of a validation run
- **Main methods**:
  - `add()`, `addAll()` – add diagnostics
  - `hasErrors()`, `hasWarnings()`, `isValid()` – status queries
  - `getErrors()`, `getWarnings()`, `getInfos()` – filtered lists
  - `getByNode()`, `getBySeverity()` – filtered by criteria
  - `getDiagnosticsByNode()` – grouped by nodes for the UI
  - `getTotalCount()`, `getErrorCount()`, `getWarningCount()` – statistics

#### ValidationContext.java
- **Context object** for validation operations
- contains: `rootNode`, `modelDescriptor`, `result`, `path` (stack for tree traversal)
- **Path management**: `pushPath()`, `popPath()`, `peekPath()`, `clearPath()`, `getPath()`
- **Convenience methods**: `addError()`, `addWarning()`, `addInfo()` for easy diagnostic creation
- **Path string generation**: `getPathString()` uses an iterator-based while loop to convert the path into string form (e.g. "root -> person -> name")

### 2. Validator interfaces

#### EditNodeValidator.java
- **Interface** for validators that check individual nodes
- **Method**: `validate(EditNodeAbstract node, ValidationContext context)`
- **Default methods**: `getId()`, `getDescription()`

#### EditTreeValidator.java
- **Interface** for validators that check the whole tree
- **Method**: `validate(EditTree tree, ValidationContext context)`
- **Default methods**: `getId()`, `getDescription()`

### 3. Registry & contributor

#### ValidatorRegistry.java
- **Collection point** for all validators
- **Methods**:
  - `addNodeValidator()`, `addTreeValidator()` – register validators
  - `removeNodeValidator()`, `removeTreeValidator()` – remove validators
  - `getNodeValidators()`, `getTreeValidators()` – access registered validators
  - `hasNodeValidators()`, `hasTreeValidators()` – existence check
  - `clear()` – remove all validators

#### ValidatorContributor.java
- **Interface** for the contributor pattern
- **Method**: `contribute(ValidatorRegistry registry)`
- enables modular extensions of the validation framework

#### CoreEditValidatorContributor.java
- **Standard contributor**, automatically registered with `EditValidationRunner`
- registers all core validators:
  - node validators: `EditNodeObjectTypeValidator`, `EditNodePropertyFieldValidator`
  - tree validators: `EditTreeModelConsistencyValidator`, `EditNodeRequiredFieldsValidator`, `EditNodeTypeHierarchyValidator`

### 4. Main class: EditValidationRunner.java
- **Main entry point** for validation operations
- **Constructor**: automatically registers `CoreEditValidatorContributor`
- **Main methods**:
  - `validate(EditTree, JsonModelDescriptor)` – validates the whole tree; `descriptor` may be `null` – then only the tree validators run (they null-guard themselves), node validation is skipped (needs the model)
  - `validateSingleNode(EditNodeAbstract, JsonModelDescriptor)` – validates a single node
  - `validateSubtree(EditNodeAbstract, JsonModelDescriptor)` – validates a subtree
  - `addContributor()`, `removeContributor()`, `clearContributors()` – contributor management
- **Internal methods**:
  - `buildRegistry()` – builds the registry from the contributors
  - `validateNodesRecursive()` – recursive node validation
  - `validateWithoutModel()` – restricted validation without a model

### 5. Concrete validators

#### Node validators

##### EditNodeObjectTypeValidator.java
- **Purpose**: checks whether EditNodeObject instances match existing types in the model
- **Validates**:
  - the node name corresponds to a type in JsonModelDescriptor
  - the type can be found by exact name or perceptually
- **Errors**:
  - `editnode.object.name.missing` – node has no name
  - `editnode.object.type.missing` – type not found in the model (ERROR)
  - `editnode.object.type.ambiguous` – several types match perceptually (WARNING)

##### EditNodePropertyFieldValidator.java
- **Purpose**: checks whether EditNodeProperty instances belong to valid fields of the parent type
- **Validates**:
  - parent is an EditNodeObject with a valid JsonTypeDescriptor
  - the field name exists in the type
  - for EditNodePropertyArr: the field must support array type
- **Errors**:
  - `editnode.property.parent.missing` – parent has no type descriptor (ERROR)
  - `editnode.property.parent.invalid` – parent is not an EditNodeObject (ERROR)
  - `editnode.property.name.missing` – property has no name (ERROR)
  - `editnode.property.field.missing` – field not found in the parent type (ERROR)
  - `editnode.property.type.mismatch` – field is not an array type but the node is an EditNodePropertyArr (ERROR)

#### Tree validators

##### EditTreeModelConsistencyValidator.java
- **Purpose**: checks the global consistency between EditTree and JsonModelDescriptor
- **Validates**:
  - all EditNodeObject types exist in the model
  - all EditNodeProperty fields belong to existing parent types
  - structural consistency (e.g. property nodes with a valid parent)
- **Errors**:
  - `editnode.tree.inconsistent` – general inconsistency (ERROR)
  - `editnode.tree.orphaned.types` – types in the tree that are not in the model (ERROR)
  - `editnode.property.parent.invalid` – property node has an invalid parent (ERROR)

##### EditNodeRequiredFieldsValidator.java
- **Purpose**: checks whether all required fields of a type are present in the EditTree
- **Validates**:
  - for each EditNodeObject with a JsonTypeDescriptor:
    - all fields with `isRequired() == true` are present as children
    - field names match
- **Errors**:
  - `editnode.type.required.missing` – required field missing (WARNING)
- **Severity**: WARNING (may be valid, but incomplete)

##### EditNodeTypeHierarchyValidator.java
- **Purpose**: checks inheritance hierarchies and type compatibility
- **Validates**:
  - parent types exist (when specified)
  - no cyclic inheritance
  - interface implementations are correct
- **Errors**:
  - `editnode.type.hierarchy.invalid` – parent type does not exist (ERROR)
  - `editnode.type.hierarchy.cyclic` – cyclic inheritance detected (ERROR)
  - `editnode.type.implementor.missing` – implementor type not in the model (WARNING)

## Invocation strategies

### A. Explicit call

```java

// manual validation of the whole tree
EditValidationRunner runner = new EditValidationRunner();

ValidationResult result = runner.validate(editTree, jsonModelDescriptor);

if (result.hasErrors()) {

    // show errors
    for (EditNodeDiagnostic diagnostic : result.getErrors()) {

        EditNode node = diagnostic.getSourceNode();

        String message = diagnostic.getMessage();

        // UI: mark the node, show the error
    }
}
```

### B. Integration into commands

Every command can run validation before execution:

```java

public class SaveCommand extends AbstractEditCommand {

    @Override
    public CommandResult execute() {

        EditValidationRunner runner = new EditValidationRunner();

        ValidationResult validation = runner.validate(editTree, editTree.getJsonModelDescriptor());

        if (validation.hasErrors()) {

            return CommandResult.failure("Cannot save: validation failed");
        }

        // do the save
        return CommandResult.success();
    }
}
```

### C. Incremental validation

```java

// validate a single node
ValidationResult result = runner.validateSingleNode(node, descriptor);

// validate a subtree
ValidationResult result = runner.validateSubtree(rootNode, descriptor);
```

## Implementation phases

### ✅ Phase 1: core validators
- [x] `EditNodeObjectTypeValidator`
- [x] `EditNodePropertyFieldValidator`
- [x] `EditTreeModelConsistencyValidator`

### ✅ Phase 2: extended validators
- [x] `EditNodeRequiredFieldsValidator`
- [x] `EditNodeTypeHierarchyValidator`

### ❌ Phase 3: integration
- [ ] integration into `SaveCommand`
- [ ] integration into `PasteFromStashCommand`
- [ ] menu item "Validate" in the UI

### ❌ Phase 4: UI integration
- [ ] mark errors in the tree
- [ ] show diagnostics as tooltips
- [ ] aggregate reports as a dialog

## Architecture overview

```
┌─────────────────────────────────────────────────────────────┐
│                     EditValidationRunner                         │
│  (main entry point for validation)                        │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   ValidatorRegistry                              │
│  (collects all validators)                                     │
└─────────────────────────────────────────────────────────────┘
                              │
              ┌───────────────────┼───────────────────┐
              ▼                   ▼                   ▼
     ┌────────────────┐  ┌────────────────┐  ┌────────────────┐
     │ ModelValidator  │  │ TypeValidator   │  │ FieldValidator  │
     │ (JsonModel)     │  │ (JsonType)      │  │ (JsonField)     │
     └────────────────┘  └────────────────┘  └────────────────┘
                              │
              ┌───────────────────┼───────────────────┐
              ▼                   ▼                   ▼
     ┌────────────────────────────────────────────────────────────┐
     │                 EditNodeValidator (NEW)                      │
     │  (validates EditNode objects against model descriptors)       │
     │  ┌──────────────────────────────────────────────────────┐ │
     │  │ EditNodeObjectTypeValidator                          │ │
     │  │ EditNodePropertyFieldValidator                       │ │
     │  └──────────────────────────────────────────────────────┘ │
     └────────────────────────────────────────────────────────────┘
                              │
┌────────────────────────────────────────────────────────────────┐
│                 EditTreeValidator (NEW)                           │
│  (validates the whole tree)                                    │
│  ┌────────────────────────────────────────────────────────────┐│
│  │ EditTreeModelConsistencyValidator                         ││
│  │ EditNodeRequiredFieldsValidator                           ││
│  │ EditNodeTypeHierarchyValidator                           ││
│  └────────────────────────────────────────────────────────────┘│
└────────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                 ValidationContext                                │
│  • EditTree reference                                            │
│  • JsonModelDescriptor reference                                │
│  • List<EditNodeDiagnostic> (collection point for results)       │
│  • current path in the tree (for error localization)             │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   ValidationResult                               │
│  • List<EditNodeDiagnostic>                                     │
│  • hasErrors(), hasWarnings(), isValid()                         │
│  • getDiagnosticsByNode(), getDiagnosticsBySeverity()          │
└─────────────────────────────────────────────────────────────┘
```

## Advantages

| Advantage | Description |
|-----------|-------------|
| **Comprehensive** | all constraints are checked |
| **Detailed** | precise error reports with context |
| **Extensible** | new validators can be added easily |
| **Modular** | the contributor pattern enables pluggable validation |
| **UI-friendly** | diagnostics enable detailed error display |

## Disadvantages / limitations

| Disadvantage | Description |
|--------------|-------------|
| **Performance** | higher overhead, not suitable for real time |
| **Complexity** | costly implementation and maintenance |
| **Manual call** | must be triggered explicitly |
| **Memory-intensive** | diagnostic objects consume memory |

## Cooperation with the on-the-fly solution

| Scenario | On-the-fly | Validators world |
|----------|------------|------------------|
| **Node creation** | ✅ automatic type assignment | ❌ |
| **Model change** | ✅ fast assignment | ✅ full validation |
| **Before saving** | ❌ | ✅ complete check |
| **Interactive editing** | ✅ status updates | ❌ |
| **Batch operations** | ❌ | ✅ aggregate validation |
| **Error diagnosis** | ❌ (status only) | ✅ detailed diagnostics |

**Recommended combination:**
1. **On-the-fly** for interactive editing (fast feedback)
2. **Validators world** for critical operations (save, export, model change)

## Next steps

### Phase 3: integration
- [ ] integration into `SaveCommand`
- [ ] integration into `PasteFromStashCommand`
- [ ] integration into `MoveNodeCommand`
- [ ] integration into `SetJsonModelDescriptorCommand`
- [ ] menu item "Validate" in the UI

### Phase 4: UI integration
- [ ] mark errors in the tree (colors based on severity)
- [ ] show diagnostics as tooltips
- [ ] aggregate reports as a dialog
- [ ] error filtering and search

### Extended
- [ ] specific validators for domain logic
- [ ] custom ValidatorContributor for projects
- [ ] performance optimizations for large trees
- [ ] asynchronous validation for UI responsiveness
