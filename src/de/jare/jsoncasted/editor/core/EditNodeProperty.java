/**
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.lang.JsonTerms;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents a JSON property node in the editable tree structure. Contains property-specific information such as
 * property name, primitive value, type, and field descriptor.
 *
 * @author Janusch Rentenatus
 */
public non-sealed class EditNodeProperty extends EditNodeAbstract implements EditNode {

    /**
     * Type key constant for property nodes.
     */
    public static final String FOREPROPERTY = "fore.property";

    /**
     * Type key constant for array property nodes.
     */
    public static final String FOREARRAY = "fore.array";

    private String propName;
    private String primValue;
    private JsonNodeType type;
    private volatile JsonFieldDescriptor jsonField;

    /**
     * Creates a new EditNodeProperty with the specified name and NULL type.
     *
     * @param propName the property name
     */
    public EditNodeProperty(String propName) {
        this(propName, JsonNodeType.NULL);
    }

    /**
     * Creates a new EditNodeProperty with the specified name and type.
     *
     * @param propName the property name
     * @param type the JSON node type
     */
    public EditNodeProperty(String propName, JsonNodeType type) {
        super();
        this.propName = propName;
        this.primValue = null;
        this.type = type;
    }

    /**
     * Creates a new EditNodeProperty with the specified ID, range values, and properties.
     *
     * @param editId the edit identifier
     * @param leftRange the left range value
     * @param rightRange the right range value
     * @param timesRange the times range value
     * @param propName the property name
     * @param type the JSON node type
     * @param primValue the primitive value
     */
    EditNodeProperty(long editId, long leftRange, long rightRange, long timesRange, String propName, JsonNodeType type, String primValue) {
        super(editId, leftRange, rightRange, timesRange);
        this.propName = propName;
        this.primValue = primValue;
        this.type = type;
    }

    // ========== Name / Label ==========
    @Override
    public String getName() {
        return propName;
    }

    /**
     * Sets the name of this property node.
     *
     * @param name the new name to set
     */
    @Override
    public void setName(String name) {
        String oldName = this.propName;
        // The @ prefix is reserved for annotations and never part of a plain
        // property name: renaming can never change the kind of a node.
        String newName = name != null && name.startsWith(AnnotationKeys.PREFIX)
                ? name.substring(AnnotationKeys.PREFIX.length()) : name;
        this.propName = newName;
        markMerkleDirty(); // the property name is the member key of the diff projection

        // Notify parser listener about name change — this triggers
        // asynchronous re-parsing via the parse queue.
        EditTree tree = getEditTree();
        if (tree != null) {
            tree.notifyNodeNameChanged(this, oldName, newName);
        }
    }

    // ========== JsonTreeNodeData methods ==========
    /**
     * Returns the property name.
     *
     * @return the property name
     */
    public String getPropName() {
        return propName;
    }

    /**
     * Sets the property name, sanitizing it by replacing '=' with space, trimming whitespace, and replacing spaces with
     * underscores.
     *
     * @param propName the property name to set
     */
    public void setPropName(String propName) {
        this.propName = propName.replace('=', ' ')
                .trim()
                .replace(' ', '_');
        markMerkleDirty();
    }

    @Override
    public String getValue() {
        return primValue;
    }

    @Override
    public void setValue(String value) {
        String oldValue = this.primValue;
        this.primValue = value;
        markMerkleDirty(); // the prim value is the VALUE property of the diff projection

        // Notify parser listener about value change
        EditTree tree = getEditTree();
        if (tree != null) {
            tree.notifyNodeValueChanged(this, oldValue, value);
        }
    }

    /**
     * Returns the JSON node type of this property.
     *
     * @return the JsonNodeType
     */
    public JsonNodeType getType() {
        return type;
    }

    /**
     * Sets the JSON node type of this property.
     *
     * @param type the JsonNodeType to set
     */
    public void setType(JsonNodeType type) {
        this.type = type;
        markMerkleDirty(); // the scalar type is the value tag of the diff projection

        // Notify parser listener about type change — this triggers
        // asynchronous re-parsing via the parse queue.
        EditTree tree = getEditTree();
        if (tree != null) {
            tree.notifyTypeDescriptorChanged(this);
        }
    }

    /**
     * Returns the JSON field descriptor for this property.
     *
     * @return the JsonFieldDescriptor
     */
    public JsonFieldDescriptor getJsonField() {
        return jsonField;
    }

    /**
     * The restriction of this array's element types from the {@code @allowedTypeKeys} annotation
     * (repositories-konzept.md). Two forms, field level wins:
     * <ul>
     * <li>field level {@code "@allowedTypeKeys:<thisField>"} anchored under this property node - explicit target,
     * applies to any array field;</li>
     * <li>object level {@code "@allowedTypeKeys"} on the parent object - applies to array fields whose element
     * type is the root {@link AnnotationKeys#ROOT_OBJECT_TYPE Object} interface (e.g. JsonRepo.contents, not
     * subRepos).</li>
     * </ul>
     * Both forms are interpreted only in hard parse mode: the field must be resolved ({@link #getJsonField()}
     * != null; in soft parse nothing is interpreted). Derived on read from the annotation nodes, never stored.
     *
     * @return the allowed type keys, or an empty list when the array is unrestricted or not interpretable
     */
    public List<String> getAllowedTypeKeys() {
        if (getType() != JsonNodeType.ARRAY) {
            return List.of();
        }
        final JsonFieldDescriptor field = getJsonField();
        if (field == null) {
            return List.of(); // soft parse: no interpretation without a resolved field
        }
        // field level form: @allowedTypeKeys:<this field> anchored under this property node wins
        for (EditNode child : getChildren()) {
            if (child instanceof EditNodeAnnotation ann
                    && AnnotationKeys.ALLOWED_TYPE_KEYS.equals(ann.getAnnotationName())
                    && getName().equals(ann.getTargetField())
                    && !ann.getValues().isEmpty()) {
                return ann.getValues();
            }
        }
        // object level form: applies to root-Object element type arrays only
        if (!(getParent() instanceof EditNodeObject owner)) {
            return List.of();
        }
        if (!AnnotationKeys.ROOT_OBJECT_TYPE.equals(field.getTypeName())) {
            return List.of();
        }
        return owner.getAnnotationValues(AnnotationKeys.ALLOWED_TYPE_KEYS);
    }

    /**
     * The whitelist of this array's sortable comparator names from the {@code @sortableList} annotation
     * (sstnode-konzept.md). Field level composite form only: {@code "@sortableList:<thisField>"} anchored under
     * this property node. The annotation carries names only - the DSL specs live on the field declaration
     * ({@link #getComparatorDefs()}). Interpreted only in hard parse mode: the field must be resolved
     * ({@link #getJsonField()} != null; in soft parse nothing is interpreted). Derived on read from the annotation
     * nodes, never stored.
     *
     * @return the whitelisted comparator names, or an empty list when the array is not sortable or not interpretable
     */
    public List<String> getSortableList() {
        if (getType() != JsonNodeType.ARRAY) {
            return List.of();
        }
        if (getJsonField() == null) {
            return List.of(); // soft parse: no interpretation without a resolved field
        }
        for (EditNode child : getChildren()) {
            if (child instanceof EditNodeAnnotation ann
                    && AnnotationKeys.SORTABLE_LIST.equals(ann.getAnnotationName())
                    && getName().equals(ann.getTargetField())
                    && !ann.getValues().isEmpty()) {
                return ann.getValues();
            }
        }
        return List.of();
    }

    /**
     * The comparator declarations of this field from the model (sstnode-konzept.md): plain data entries
     * (name + unparsed DSL spec + params) that the editor resolves a {@link #getSortableList()} name against and
     * builds on use via {@code DslComparatorDef.toComparator()}. Empty in soft parse.
     *
     * @return the declared comparators of the resolved field, or an empty list
     */
    public List<de.jare.jsoncasted.sst.dsl.DslComparatorDef> getComparatorDefs() {
        final JsonFieldDescriptor field = getJsonField();
        return field != null ? field.getComparators() : List.of();
    }

    /**
     * Sets the JSON field descriptor for this property.
     *
     * @param jsonField the JsonFieldDescriptor to set
     */
    public void setJsonField(JsonFieldDescriptor jsonField) {
        final JsonFieldDescriptor oldField = this.jsonField;
        this.jsonField = jsonField;
        // Field event: a newly resolved field hands the declared element
        // type to the property's object children immediately (state-aware,
        // see EditTree#propagateElementTypeToChildren).
        if (jsonField != oldField) {
            final EditTree tree = getEditTree();
            if (tree != null) {
                tree.propagateElementTypeToChildren(this);
            }
        }
    }

    @Override
    public boolean tryAssignType(JsonModelDescriptor descriptor) {
        if (descriptor == null) {
            setEditStatus(EditStatus.STATELESS);
            setEditMessage(null);
            return false;
        }

        // Pruefen: Hat Parent einen JsonTypeDescriptor?
        EditNode parent = getParent();
        if (!(parent instanceof EditNodeObject)) {
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Cannot resolve field: parent has no type");
            return false;
        }

        EditNodeObject parentObject = (EditNodeObject) parent;
        JsonTypeDescriptor parentType = parentObject.getJsonType();

        String fieldName = getName();
        if (fieldName == null || fieldName.isEmpty()) {
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Property has no name for field assignment");
            return false;
        }

        // Meta nodes (e.g. _woodDefinitions) are structural, not model content: keep them visible in the
        // tree but exempt them and their whole subtree from model checking - never a parse ERROR.
        if (JsonTerms.isWoodMetaTerm(fieldName) || EditNode.hasMetaAncestor(this)) {
            setEditStatus(EditStatus.STATELESS);
            setEditMessage("meta node, not model-checked");
            return true;
        }

        // Map entry: the parent type is a map (mappingAllFields set). Map
        // keys are dynamic and legitimate - there is no field to resolve.
        // The value semantics come from the mapping and are handed to the
        // children by the element type propagation.
        if (parentType != null && parentType.getMappingAllFields() != null) {
            markOkay(descriptor);
            final EditTree tree = getEditTree();
            if (tree != null) {
                tree.propagateElementTypeToChildren(this);
            }
            return true;
        }

        // 1. Schnelle Existenzpruefung ueber die gesamte Modell-Feldkarte.
        //    Jeder Eintrag fasst alle Felddefinitionen gleichen Namens zusammen,
        //    die Listengroesse ist also die Anzahl der Typen, die das Feld
        //    deklarieren (Mass fuer Mehrdeutigkeit).
        Map<String, List<JsonFieldDescriptor>> fieldMap = descriptor.getOrCreateFieldMap();
        List<JsonFieldDescriptor> knownFields = fieldMap.get(fieldName);
        if (knownFields == null || knownFields.isEmpty()) {
            setEditStatus(EditStatus.ERROR);
            setEditMessage("Field '" + fieldName + "' is unknown in model '" + descriptor.getModelName() + "'");
            return false;
        }

        // 2. Parent ohne Typ: eindeutige Felder befruchten den Knoten blind,
        //    mehrdeutige bleiben mit Kontext-Warnung liegen. Eine spaetere
        //    Typkorrektur des Parents re-parsed diesen Knoten und loest das
        //    Feld dann sauber gegen den Parent-Typ auf.
        if (parentType == null) {
            if (knownFields.size() == 1) {
                setJsonField(knownFields.get(0));
                setEditStatus(EditStatus.WARNING);
                setEditMessage("Parent has no type descriptor; field '" + fieldName
                        + "' was adopted as unique in the model");
                return true;
            }
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Parent has no type descriptor; field '" + fieldName
                    + "' is ambiguous (declared in " + knownFields.size() + " types)");
            return false;
        }

        // 3. Feld innerhalb des Parent-Typs aufloesen.
        JsonFieldDescriptor foundField = parentType.getField(fieldName);
        if (foundField != null) {
            if (validateFieldType(foundField, fieldName, parentType)) {
                setJsonField(foundField);
                markOkay(descriptor);
                return true;
            }
            return false;
        }

        // 4. Feld existiert im Modell, aber nicht im Parent-Typ: eindeutige
        //    Felder werden blind uebernommen (mit Hinweis auf den fehlenden
        //    Kontext), mehrdeutige werden als Fehler gegen den Parent gemeldet.
        //    Hinweis: Die Blind-Uebernahme prueft den Wert bewusst nicht
        //    (validateFieldType bleibt aus); die Validierung laeuft nach,
        //    sobald der Parent-Kontext eintrifft und der Korrekturkreis den
        //    Knoten neu parst.
        if (knownFields.size() == 1) {
            setJsonField(knownFields.get(0));
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Field '" + fieldName + "' is unique in the model and was adopted,"
                    + " but is not declared in type '" + parentType.getTypeName() + "'");
            return true;
        }
        List<String> declaringTypeNames = collectDeclaringTypeNames(descriptor, fieldName);
        setEditStatus(EditStatus.ERROR);
        setEditMessage("Field '" + fieldName + "' not found in type '" + parentType.getTypeName()
                + "' (declared in " + declaringTypeNames.size() + " type(s): "
                + String.join(", ", declaringTypeNames) + ")");
        return false;
    }

    /**
     * Validates whether the found field is compatible with this property type. Base implementation accepts any field.
     * Subclasses (e.g. EditNodePropertyArr) can override this to enforce type-specific constraints (e.g. array type).
     *
     * @param foundField the field descriptor found in the parent type
     * @param fieldName the field name being resolved
     * @param parentType the parent type descriptor
     * @return true if the field is valid for this property type
     */
    protected boolean validateFieldType(JsonFieldDescriptor foundField, String fieldName, JsonTypeDescriptor parentType) {
        return true;
    }

    /**
     * Collects the names of all types in the model that declare a field with the given name. Used to enrich error
     * messages with context about where a field is actually defined.
     *
     * @param descriptor the JsonModelDescriptor to search
     * @param fieldName the field name to look up
     * @return list of type names declaring the field (never null, may be empty)
     */
    protected List<String> collectDeclaringTypeNames(JsonModelDescriptor descriptor, String fieldName) {
        List<String> names = new ArrayList<>();
        if (descriptor == null || fieldName == null) {
            return names;
        }
        for (JsonTypeDescriptor type : descriptor.getTypes()) {
            if (type != null && type.getField(fieldName) != null) {
                names.add(type.getTypeName());
            }
        }
        return names;
    }

    // ========== Factory methods ==========
    @Override
    public String toString() {
        return maskEscapes(propName + rightString());
    }

    @Override
    public String rightString() {
        if (type == JsonNodeType.ARRAY) {
            return previewChildren();
        }
        String value = getValue();
        return value == null ? " =" : " = '" + value + "'";
    }

    public String previewChildren() {
        StringBuilder sb = new StringBuilder();
        int index = 0;
        for (EditNode child : getChildren()) {
            if (child == null) {
                return "";
            }
            String value = String.valueOf(child.getValue());
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            if (value.length() > 48) {
                sb.append(value.substring(0, 43)).append("(...)");
            } else {
                sb.append(value);
            }
            index++;
            if (index > 7 || sb.length() > 128) {
                break;
            }
        }
        if (index < getChildCount()) {
            sb.append(", ...");
        }
        return " \u00B7" + getChildCount() + ":  [" + (sb.append(']'));
    }

    // ========== Factory methods ==========
    @Override
    public EditNodeObject createChild(String aName) {
        return new EditNodeObject(aName);
    }

    @Override
    public EditNodePropertyArr createArrChild(String aName) {
        return new EditNodePropertyArr();
    }

    @Override
    public EditNodeProperty createNeighbor(String aName) {
        return new EditNodeProperty(aName);
    }

    // ========== Deep Copy ==========
    @Override
    public EditNodeAbstract deepCopy(boolean regenerateEditId) {
        EditNodeProperty copy = new EditNodeProperty(
                regenerateEditId ? IdGenerator.EDIT_ID_GENERATOR.nextId() : getEditId(),
                getLeftRange(), getRightRange(), getTimesRange(),
                propName, type, getValue());

        for (EditNodeAbstract child : getAbstractChildren()) {
            final EditNodeAbstract deepCopy = child.deepCopy(regenerateEditId);
            copy.addChildPhase1(deepCopy, copy.getChildCount());
            copy.addChildPhase2Fast(deepCopy);
        }
        copy.setObjektId(getObjektId());
        copy.setLinkTarget(getLinkTarget());
        copy.setJsonField(getJsonField()); // the field descriptor survives the copy
        copy.setMintedDisplay(getMintedDisplay());
        return copy;
    }

    // ========== Removal callback ==========
    @Override
    public void sayOnRemoved(EditNode parent) {
        // No rescue: in edit mode an annotation hangs at its structural
        // parent and leaves the tree with it - undo brings both back
        // together. The needs of the real JSON tree have no say here.
    }

    @Override
    public void onChildObjectDataRemoved(EditNodeObject child) {
        // When an object child is removed, store its primitive value
        setValue(child.getValue());
    }

    // ========== Type constraints ==========
    @Override
    public boolean canBeChildOf(EditNode parent) {
        return parent != null && parent.canBeParentOfPropertyData();
    }

    @Override
    public boolean canBeParentOfObjectData() {
        return true;
    }

    @Override
    public boolean canBeParentOfPropertyArrData() {
        return true;
    }

    @Override
    public boolean canBeParentOfAnnotation() {
        return true;
    }

    @Override
    public String getTypeKey() {
        return type == JsonNodeType.ARRAY ? FOREARRAY : FOREPROPERTY;
    }

    @Override
    public Map<String, JackAttribut> getAttributes() {
        Map<String, JackAttribut> attributes = new HashMap<>();
        attributes.put("name", new JackAttribut("name", getName()));
        attributes.put("primValue", new JackAttribut("primValue", getValue()));
        attributes.put("type", new JackAttribut("type", getType()));
        attributes.put("jsonField", new JackAttribut("jsonField", getJsonField()));
        return putEditAttributes(attributes);
    }

    @Override
    public void setAttributes(Map<String, JackAttribut> props) {
        if (props == null) {
            return;
        }
        JackAttribut nameAttr = props.get("name");
        if (nameAttr != null) {
            setName((String) nameAttr.getValue());
        }
        JackAttribut valueAttr = props.get("primValue");
        if (valueAttr != null) {
            setValue((String) valueAttr.getValue());
        }
        JackAttribut typeAttr = props.get("type");
        if (typeAttr != null) {
            setType((JsonNodeType) typeAttr.getValue());
        }
        JackAttribut fieldAttr = props.get("jsonField");
        if (fieldAttr != null) {
            setJsonField((JsonFieldDescriptor) fieldAttr.getValue());
        }
    }

}
