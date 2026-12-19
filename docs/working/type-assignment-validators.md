# Type Assignment — Validators World (Heavyweight)

## 🎯 Objective

Comprehensive validation framework for the consistency between the `EditTree`/`EditNode` hierarchy and `JsonModelDescriptor`/`JsonTypeDescriptor`/`JsonFieldDescriptor`.

**Purpose:**
- detailed checking of all model constraints
- generation of diagnostics for error analysis
- explicit calls before critical operations (save, export, etc.)
- extensible system for new validation rules

---

## 🏗️ Architecture

The validators world follows the **builder pattern / visitor pattern** from `jsonCasted` and consists of:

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
     │  │ EditTreeModelConsistencyValidator                    │ │
     │  │ EditNodeRequiredFieldsValidator                      │ │
     │  │ EditNodeTypeHierarchyValidator                      │ │
     │  └──────────────────────────────────────────────────────┘ │
     └────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                 ValidationContext                                │
│  • EditTree reference                                            │
│  • JsonModelDescriptor reference                                │
│  • List<EditNodeDiagnostic> (collection point for results)       │
│  • current path in the tree (for error localization)             │
│  • getPathString() with iterator-based path conversion   │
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

---

## 📋 Validator types

### 1. EditNodeObjectTypeValidator

**Purpose:** checks whether an `EditNodeObject` instance matches an existing `JsonTypeDescriptor` in the model.

**Validates:**
- `EditNodeObject.getName()` corresponds to a type in the `JsonModelDescriptor`
- the type can be found by exact name or perceptually (perceptual matching)

**Errors:**
- `editnode.object.type.missing`: type not found in the model
- `editnode.object.type.ambiguous`: several types match (perceptual matching)

**Severity:** ERROR (critical, without a type the object cannot be validated)

---

### 2. EditNodePropertyFieldValidator

**Purpose:** checks whether an `EditNodeProperty` belongs to a valid field of the parent type.

**Validates:**
- parent is an `EditNodeObject` with a valid `JsonTypeDescriptor`
- the field name exists in the type
- the field type (JsonNodeType) is compatible with the descriptor

**Errors:**
- `editnode.property.parent.missing`: parent has no type descriptor
- `editnode.property.field.missing`: field not found in the parent type
- `editnode.property.type.mismatch`: JsonNodeType does not match the field type

**Severity:** ERROR (a field without a valid definition is invalid)

---

### 3. EditTreeModelConsistencyValidator

**Purpose:** checks the global consistency between EditTree and JsonModelDescriptor.

**Validates:**
- all `EditNodeObject` types exist in the model
- all `EditNodeProperty` fields belong to existing parent types
- no cyclic references in the type hierarchy
- all referenced types are registered in the model

**Errors:**
- `editnode.tree.inconsistent`: general inconsistency between tree and model
- `editnode.tree.orphaned.types`: types in the tree that are not in the model

**Severity:** ERROR

---

### 4. EditNodeRequiredFieldsValidator

**Purpose:** checks whether all required fields of a type are present in the EditTree.

**Validates:**
- for each `EditNodeObject` with a `JsonTypeDescriptor`:
  - all fields with `isRequired() == true` are present as children
  - field names match
  - field types are compatible

**Errors:**
- `editnode.type.required.missing`: required field missing
- `editnode.type.required.incomplete`: not all required fields present

**Severity:** WARNING (may be valid, but incomplete)

---

### 5. EditNodeTypeHierarchyValidator

**Purpose:** checks inheritance hierarchies and type compatibility.

**Validates:**
- `EditNodeObject` with an `extends` attribute references existing parent types
- polymorphic nodes have valid type descriptors
- interface implementations are correct

**Errors:**
- `editnode.type.hierarchy.invalid`: parent type does not exist
- `editnode.type.hierarchy.cyclic`: cyclic inheritance detected

**Severity:** ERROR

---

## ⚙️ Invocation strategies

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

**Typical call sites:**
- before saving: `SaveCommand.execute()` → validate → abort on errors
- before export: `ExportCommand.execute()` → validate
- on model change: `EditTree.setJsonModelDescriptor()` → validate
- on user request: menu item "Validate"

---

### B. Integration into commands

Every command can run validation before execution:

```java

public class AddNodeCommand extends AbstractEditCommand {

    @Override
    public CommandResult execute() {

        // validation before adding
        ValidationResult validation = validateNode(parent, newNode);

        if (validation.hasErrors()) {

            return CommandResult.failure("Cannot add node: " + validation.getErrors().get(0).getMessage());
        }

        // add the node
        parent.addChild(newNode);

        return CommandResult.success();
    }

    private ValidationResult validateNode(EditNode parent, EditNode newNode) {

        EditValidationRunner runner = new EditValidationRunner();

        return runner.validateSingleNode(newNode, editTree.getJsonModelDescriptor());
    }
}
```

**Integrable into:**
- `AddNodeCommand`
- `PasteFromStashCommand`
- `MoveNodeCommand`
- `SetValueCommand`
- `SetJsonModelDescriptorCommand`

---

### C. Incremental validation

Validation of only a subtree or individual nodes:

```java

// validate a single node
ValidationResult result = runner.validateSingleNode(node, descriptor);

// validate a subtree
ValidationResult result = runner.validateSubtree(rootNode, descriptor);
```

**Advantages:**
- performance optimization on large trees
- targeted error checking after local changes

---

## 📝 Diagnostics system

### EditNodeDiagnostic

```java

public class EditNodeDiagnostic {

    private final Severity severity;      // ERROR, WARNING, INFO
    private final String code;            // unique error code, e.g. "editnode.type.missing"
    private final String message;         // human-readable message
    private final EditNode sourceNode;    // the affected node
    private final JsonModelDescriptor modelContext;  // model context (optional)
    private final Object relatedData;     // additional data (e.g. expected type)

    // helper methods
    public boolean isError() { return severity == Severity.ERROR; }
    public boolean isWarning() { return severity == Severity.WARNING; }
}
```

**Severity levels:**
| Level | Use | Example |
|-------|-------|---------|
| ERROR | critical problems, block operations | type not found, field missing |
| WARNING | potential problems, no block | required field missing |
| INFO | informative notes | type matched perceptually |

---

### ValidationResult

```java

public class ValidationResult {

    private final List<EditNodeDiagnostic> diagnostics = new ArrayList<>();

    public void add(EditNodeDiagnostic diagnostic) {

        diagnostics.add(diagnostic);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.isError());
    }

    public boolean hasWarnings() {
        return diagnostics.stream().anyMatch(d -> d.isWarning());
    }

    public boolean isValid() {
        return !hasErrors();
    }

    public List<EditNodeDiagnostic> getErrors() { ... }
    public List<EditNodeDiagnostic> getWarnings() { ... }
    public List<EditNodeDiagnostic> getByNode(EditNode node) { ... }
    public List<EditNodeDiagnostic> getBySeverity(Severity severity) { ... }

    // for the UI: grouping by node
    public Map<EditNode, List<EditNodeDiagnostic>> getDiagnosticsByNode() { ... }
}
```

---

## 🎛️ ValidatorRegistry & contributor pattern

### ValidatorRegistry

Collection point for all validators, similar to `jsonCasted`:

```java

public class ValidatorRegistry {

    private final List<EditNodeValidator> nodeValidators = new ArrayList<>();

    private final List<EditTreeValidator> treeValidators = new ArrayList<>();

    public ValidatorRegistry addNodeValidator(EditNodeValidator validator) {

        nodeValidators.add(validator);

        return this;
    }

    public ValidatorRegistry addTreeValidator(EditTreeValidator validator) {

        treeValidators.add(validator);

        return this;
    }

    public List<EditNodeValidator> getNodeValidators() { ... }
    public List<EditTreeValidator> getTreeValidators() { ... }
}
```

### ValidatorContributor

Allows modular extensions:

```java

public interface ValidatorContributor {

    void contribute(ValidatorRegistry registry);
}

// example: core validators
public class CoreEditValidatorContributor implements ValidatorContributor {

    @Override
    public void contribute(ValidatorRegistry registry) {

        registry.addNodeValidator(new EditNodeObjectTypeValidator());
        registry.addNodeValidator(new EditNodePropertyFieldValidator());
        registry.addTreeValidator(new EditTreeModelConsistencyValidator());
        registry.addTreeValidator(new EditNodeRequiredFieldsValidator());
        registry.addTreeValidator(new EditNodeTypeHierarchyValidator());
    }
}

// call in the ValidationRunner
public class EditValidationRunner {

    private final List<ValidatorContributor> contributors = new ArrayList<>();

    public EditValidationRunner() {

        contributors.add(new CoreEditValidatorContributor());
    }

    public EditValidationRunner addContributor(ValidatorContributor contributor) {

        contributors.add(contributor);

        return this;
    }

    public ValidationResult validate(EditTree tree, JsonModelDescriptor descriptor) {

        ValidatorRegistry registry = new ValidatorRegistry();

        for (ValidatorContributor contributor : contributors) {

            contributor.contribute(registry);
        }

        ValidationContext context = new ValidationContext(tree, descriptor, new ValidationResult());

        // validate the nodes
        validateNodesRecursive(tree.getRoot(), registry, context);

        // validate the tree
        for (EditTreeValidator validator : registry.getTreeValidators()) {

            validator.validate(tree, context);
        }

        return context.getResult();
    }
}
```

---

## ✅ Advantages

| Advantage | Description |
|-----------|-------------|
| **Comprehensive** | all constraints are checked |
| **Detailed** | precise error reports with context |
| **Extensible** | new validators can be added easily |
| **Modular** | the contributor pattern enables pluggable validation |
| **UI-friendly** | diagnostics enable detailed error display |

---

## ❌ Disadvantages / limitations

| Disadvantage | Description |
|--------------|-------------|
| **Performance** | higher overhead, not suitable for real time |
| **Complexity** | costly implementation and maintenance |
| **Manual call** | must be triggered explicitly |
| **Memory-intensive** | diagnostic objects consume memory |

---

## 🔄 Cooperation with the on-the-fly solution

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

---

## 📝 Implementation recommendations

### Phase 1: core validators
- `EditNodeObjectTypeValidator`
- `EditNodePropertyFieldValidator`
- `EditTreeModelConsistencyValidator`

### Phase 2: extended validators
- `EditNodeRequiredFieldsValidator`
- `EditNodeTypeHierarchyValidator`

### Phase 3: integration
- integration into `SaveCommand`
- integration into `PasteFromStashCommand`
- menu item "Validate" in the UI

### Phase 4: UI integration
- mark errors in the tree
- show diagnostics as tooltips
- aggregate reports as a dialog

---

## 🎯 Summary

The validators world offers:

- **comprehensive validation** of all model constraints
- **detailed error reports** for diagnosis and UI
- **extensible framework** for new rules
- **explicit control** over validation timing

**Suitable for:** critical operations, batch processing, comprehensive model checks, error diagnosis.

**Not suitable for:** real-time feedback during editing (use the on-the-fly solution for that).
