/*
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents a JSON object node in the editable tree structure. Contains object-specific properties such as object ID,
 * info, and type descriptor.
 *
 * @author Janusch Rentenatus
 */
public final class EditNodeObject extends EditNodeAbstract implements EditNode {

    /**
     * Type key constant for object nodes.
     */
    public static final String FOREOBJECT = "fore.object";

    private String objektValue;
    private String objektInfo;
    private volatile JsonTypeDescriptor jsonType;

    /**
     * Cast name extracted from the {@code TERM_CLASS} (_class) entry during JSON-to-EditNode conversion. Serves as the
     * primary lookup key for type resolution in {@link #tryAssignType(JsonModelDescriptor)} so that the correct
     * substructure can be parsed even when the node name differs from the type name (e.g. node "config1" vs. type
     * "ConfigRoot").
     * <p>
     * May also be set by the parser's parent-type inference or root-type handling to cache an inferred type name for
     * subsequent re-parses. Remains {@code null} when no {@code TERM_CLASS} was present and no inference has assigned a
     * type.
     * </p>
     */
    private volatile String castName;

    /**
     * Provenance of the cast for the diff projection (see docs/konzepte/TREE_DIFF.md (jsonCasted) in jsonCasted): {@code true} when type
     * resolution assigned it — parse feedback, not content, the diff projection ignores it; {@code false} when it
     * is content (the file's {@code _class} entry or an explicit user decision).
     */
    private volatile boolean castInferred;

    /**
     * Provenance of the cast: {@code true} when the cast was inherited from the element type of the containing
     * property's field descriptor (a pre-assignment by the element type propagation) instead of being an explicit
     * decision (user input, {@code _class} in the JSON or the parser's own type resolution). An inherited cast stays
     * redirectable: a later field event may overwrite it, and the field set inference may still refine an inherited
     * interface cast to a concrete implementor.
     */
    private volatile boolean castInherited;

    /**
     * Creates a new EditNodeObject with the specified value.
     *
     * @param objektValue the value/name for this object node
     */
    public EditNodeObject(String objektValue) {
        super();
        this.objektValue = objektValue;
        this.objektInfo = "";
    }

    /**
     * Creates a new EditNodeObject with the specified value and info.
     *
     * @param objektValue the value/name for this object node
     * @param objektInfo the info string for this object node
     */
    public EditNodeObject(String objektValue, String objektInfo) {
        super();
        this.objektValue = objektValue;
        this.objektInfo = objektInfo;
    }

    /**
     * Creates a new EditNodeObject with the specified ID and range values.
     *
     * @param editId the edit identifier
     * @param leftRange the left range value
     * @param rightRange the right range value
     * @param timesRange the times range value
     * @param objektInfo the info string for this object node
     */
    private EditNodeObject(long editId, long leftRange, long rightRange, long timesRange, String objektInfo) {
        super(editId, leftRange, rightRange, timesRange);
        this.objektValue = objektInfo;
    }

    // ========== Name / Label ==========
    @Override
    public String getName() {
        return objektValue;
    }

    /**
     * Sets the name of this object node.
     *
     * @param name the new name to set
     */
    @Override
    public void setName(String name) {
        String oldName = this.objektValue;
        this.objektValue = name;
        markMerkleDirty(); // the object value is the NAME property of the diff projection

        // Notify parser listener about name change — this triggers
        // asynchronous re-parsing via the parse queue.
        EditTree tree = getEditTree();
        if (tree != null) {
            tree.notifyNodeNameChanged(this, oldName, name);
        }
    }

    /**
     * Returns the value of this node.
     *
     * @return the objektValue
     */
    @Override
    public String getValue() {
        return objektValue;
    }

    /**
     * Sets the value of this object node and notifies the parser listener about the change -
     * symmetric to {@link EditNodeProperty#setValue(String)}. Structural objects carry a null
     * value; primitive row objects (a scalar array row, for example) hold their text here.
     *
     * @param value the new value
     */
    @Override
    public void setValue(String value) {
        String oldValue = this.objektValue;
        this.objektValue = value;
        markMerkleDirty();

        // Notify parser listener about value change
        EditTree tree = getEditTree();
        if (tree != null) {
            tree.notifyNodeValueChanged(this, oldValue, value);
        }
    }

    // ========== JsonTreeNodeData methods ==========
    /**
     * Returns the info string for this object node.
     *
     * @return the objektInfo
     */
    public String getObjektInfo() {
        return objektInfo;
    }

    /**
     * Sets the info string for this object node.
     *
     * @param objektInfo the info string to set
     */
    public void setObjektInfo(String objektInfo) {
        this.objektInfo = objektInfo;
    }

    /**
     * Returns the cast name for this node. This is the {@code TERM_CLASS} content extracted during JSON conversion, or
     * a type name set by the parser's inference logic. Used as the primary lookup key in
     * {@link #tryAssignType(JsonModelDescriptor)}.
     *
     * @return the cast name, or {@code null} if none was set
     */
    public String getCastName() {
        return castName;
    }

    /**
     * Sets the cast name. When set, {@link #tryAssignType} uses {@code descriptor.getType(castName)} as the primary
     * lookup before falling back to the node name.
     *
     * @param castName the cast name to set, or {@code null} to clear
     */
    public void setCastName(String castName) {
        final String oldCast = this.castName;
        this.castName = castName;
        this.castInferred = false; // the file's _class entry or a user decision is content
        markMerkleDirty(); // the cast is the CLASS property of the diff projection
        // An explicit cast (user input, _class, inference result) is a
        // decision of its own and is no longer redirectable by the element
        // type propagation.
        this.castInherited = false;

        // Notify parser listener about a cast change - the cast name is the
        // primary parsing input for object nodes, so a changed cast must
        // trigger asynchronous re-parsing via the parse queue.
        EditTree tree = getEditTree();
        if (tree != null && !java.util.Objects.equals(oldCast, castName)) {
            tree.notifyTypeDescriptorChanged(this);
        }
    }

    /**
     * Sets the cast name as a result of type resolution (parse feedback, not content): the diff projection ignores
     * an inferred cast. A cast that was already content and is confirmed unchanged keeps its content provenance,
     * so the projection never reports a phantom removal. A content cast redirected by the resolution becomes
     * inferred — the parser, not the user, made that change.
     *
     * @param castName the resolved cast name to set, or {@code null} to clear.
     */
    public void setCastNameInferred(String castName) {
        final String oldCast = this.castName;
        final boolean wasContent = oldCast != null && !castInferred;
        this.castName = castName;
        this.castInherited = false;
        if (!wasContent || !java.util.Objects.equals(oldCast, castName)) {
            this.castInferred = true;
        }
        markMerkleDirty();

        // Notify parser listener about a cast change - symmetric to setCastName(String).
        EditTree tree = getEditTree();
        if (tree != null && !java.util.Objects.equals(oldCast, castName)) {
            tree.notifyTypeDescriptorChanged(this);
        }
    }

    /**
     * Tells whether the current cast was assigned by type resolution — parse feedback, not content for the diff
     * projection.
     *
     * @return true when the cast is inference-derived
     */
    @Override
    public boolean isCastInferred() {
        return castInferred;
    }

    /**
     * Returns whether the current cast was inherited from the containing property's field descriptor instead of being
     * decided explicitly.
     *
     * @return true if the cast is an inherited pre-assignment
     */
    public boolean isCastInherited() {
        return castInherited;
    }

    /**
     * Checks whether this node carries an explicit cast decision of its own: a cast that is set, differs from the
     * anonymous placeholder name and was not inherited from the containing field. Explicit decisions are never
     * overwritten by the element type propagation; a mismatch against the field's element type is reported by the
     * parser instead.
     *
     * @return true if the cast is an explicit decision
     */
    public boolean hasExplicitCastDecision() {
        return castName != null && !castName.isEmpty()
                && !castName.equals(getName()) && !castInherited;
    }

    /**
     * Adopts the element type inherited from the containing property's field descriptor. An inherited cast carries no
     * decision of its own: the parser confirms it in a later pass, a field change may redirect it and the field set
     * inference may refine an inherited interface cast. The parser is not notified here - the propagation caller queues
     * the node for the confirming pass itself.
     *
     * @param elementType the element type descriptor to adopt, not null
     */
    void setInheritedCast(JsonTypeDescriptor elementType) {
        if (elementType == null) {
            return;
        }
        this.castInherited = true;
        this.castName = elementType.getTypeName();
        this.castInferred = true; // element type propagation is parse feedback, not content
        this.jsonType = elementType;
        markMerkleDirty();
    }

    @Override
    public boolean tryAssignType(JsonModelDescriptor descriptor) {
        if (descriptor == null) {
            setEditStatus(EditStatus.STATELESS);
            setEditMessage(null);
            return false;
        }

        // Primary search key: castName (from TERM_CLASS). 
        // Fallback to the node name if no castName is available.
        String cast = getCastName();
        String lookupKey = (cast != null && !cast.isEmpty()) ? cast : getName();
        if (lookupKey == null || lookupKey.isEmpty()) {
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Object node has no cast name or name for type assignment");
            return false;
        }

        // Inside a meta subtree (e.g. below _woodDefinitions): structural content, exempt from model
        // checking - no warning/error, the node stays visible.
        if (EditNode.hasMetaAncestor(this)) {
            setEditStatus(EditStatus.STATELESS);
            setEditMessage("meta node subtree, not model-checked");
            return true;
        }

        JsonTypeDescriptor foundType = descriptor.getType(lookupKey);

        if (foundType == null) { // Fallback: try a more perceptive search (e.g., case-insensitive, partial match)
            foundType = descriptor.getTypePerceptive(lookupKey);
        }

        if (foundType != null) {
            setJsonType(foundType);
            if (castInherited && foundType.getTypeName().equals(cast)) {
                // Inherited pre-assignment confirmed: keep the inherited
                // provenance so a later field event can redirect the cast.
                castName = foundType.getTypeName();
                castInferred = true; // still parse feedback, not content
            } else {
                setCastNameInferred(foundType.getTypeName());
            }
            markOkay(descriptor);
            return true;
        } else {
            setEditStatus(EditStatus.WARNING);
            setEditMessage("Type '" + lookupKey + "' not found in model");
            return false;
        }
    }

    /**
     * Returns the JSON type descriptor for this node.
     *
     * @return the jsonType descriptor
     */
    public JsonTypeDescriptor getJsonType() {
        return jsonType;
    }

    /**
     * Sets the JSON type descriptor for this node.
     *
     * @param jsonType the JSON type descriptor to set
     */
    public void setJsonType(JsonTypeDescriptor jsonType) {
        this.jsonType = jsonType;
    }

    @Override
    public String toString() {
        String value = getValue();
        return maskEscapes(value == null ? "" : value + " : " + rightString());
    }

    @Override
    public String rightString() {
        return (objektInfo == null || objektInfo.isEmpty()) ? "" : ": " + objektInfo;
    }

    // ========== Factory methods ==========
    @Override
    public EditNodeProperty createChild(String aName) {
        return new EditNodeProperty(aName);
    }

    @Override
    public EditNodeProperty createArrChild(String aName) {
        return new EditNodeProperty(aName, JsonNodeType.ARRAY);
    }

    @Override
    public EditNodeObject createNeighbor(String aName) {
        return new EditNodeObject(aName);
    }

    // ========== Deep Copy ==========
    @Override
    public EditNodeAbstract deepCopy(boolean regenerateEditId) {
        EditNodeObject copy = new EditNodeObject(
                regenerateEditId ? IdGenerator.EDIT_ID_GENERATOR.nextId() : getEditId(),
                getLeftRange(), getRightRange(), getTimesRange(),
                objektValue);

        for (EditNodeAbstract child : getAbstractChildren()) {
            final EditNodeAbstract deepCopy = child.deepCopy(regenerateEditId);
            copy.addChildPhase1(deepCopy, copy.getChildCount());
            copy.addChildPhase2Fast(deepCopy);
        }
        copy.setCastName(castName);
        copy.castInferred = castInferred; // provenance survives the copy
        copy.castInherited = castInherited;
        copy.setObjektId(getObjektId());
        copy.setLinkTarget(getLinkTarget());
        copy.setJsonType(getJsonType()); // the type descriptor (with @editString) survives the copy
        copy.setMintedDisplay(getMintedDisplay());
        return copy;
    }

    // ========== Removal callback ==========
    @Override
    public void sayOnRemoved(EditNode parent) {
        if (parent instanceof EditNodeProperty prop) {
            prop.onChildObjectDataRemoved(this);
        }
    }

    // ========== Type constraints ==========
    @Override
    public boolean canBeChildOf(EditNode parent) {
        return parent != null && parent.canBeParentOfObjectData();
    }

    @Override
    public boolean canBeParentOfPropertyData() {
        return !isLinkReference();
    }

    @Override
    public boolean canBeParentOfAnnotation() {
        return !isLinkReference();
    }

    @Override
    public String getTypeKey() {
        return FOREOBJECT;
    }

    /**
     * Reads the values of an object level annotation (repositories-konzept.md): the string rows of the child
     * annotation node with the given plain name (without {@code @} prefix, not composite). The annotation node is
     * the single storage - the values are derived on read, never duplicated, so editing or deleting the
     * annotation changes the result immediately (undo/redo included).
     *
     * @param annotationName the plain annotation name, e.g. {@link AnnotationKeys#ALLOWED_TYPE_KEYS}
     * @return the annotation values in row order, empty when the annotation is absent or has no rows
     */
    public List<String> getAnnotationValues(String annotationName) {
        final List<String> values = new ArrayList<>();
        if (annotationName == null) {
            return values;
        }
        for (EditNode child : getChildren()) {
            if (child instanceof EditNodeAnnotation ann
                    && annotationName.equals(ann.getAnnotationName())
                    && ann.getTargetField() == null) {
                values.addAll(ann.getValues());
            }
        }
        return values;
    }

    @Override
    public Map<String, JackAttribut> getAttributes() {
        Map<String, JackAttribut> attributes = new HashMap<>();
        attributes.put("value", new JackAttribut("value", getValue()));
        attributes.put("infotype", new JackAttribut("infotype", getObjektInfo()));
        attributes.put("objektId", new JackAttribut("objektId", getObjektId()));
        attributes.put("jsonType", new JackAttribut("jsonType", getJsonType()));
        attributes.put("|cast name", new JackAttribut("cast name", getCastName()));
        attributes.put("|cast inherited", new JackAttribut("cast inherited", isCastInherited()));
        attributes.put("|linkTarget", new JackAttribut("linkTarget", getLinkTarget()));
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
        JackAttribut valueAttr = props.get("value");
        if (valueAttr != null) {
            setValue((String) valueAttr.getValue());
        }
        JackAttribut infoAttr = props.get("infotype");
        if (infoAttr != null) {
            setObjektInfo((String) infoAttr.getValue());
        }
        JackAttribut info2Attr = props.get("info");
        if (info2Attr != null) {
            setObjektInfo((String) info2Attr.getValue());
        }
        JackAttribut idAttr = props.get("objektId");
        if (idAttr != null) {
            setObjektId((String) idAttr.getValue());
        }
        JackAttribut typeAttr = props.get("jsonType");
        if (typeAttr != null) {
            setJsonType((JsonTypeDescriptor) typeAttr.getValue());
        }
        JackAttribut linkTargetAttr = props.get("|linkTarget");
        if (linkTargetAttr != null) {
            setLinkTarget((String) linkTargetAttr.getValue());
        }
        JackAttribut castNameAttr = props.get("|cast name");
        if (castNameAttr != null) {
            setCastName((String) castNameAttr.getValue());
        }
        JackAttribut castInheritedAttr = props.get("|cast inherited");
        if (castInheritedAttr != null && Boolean.TRUE.equals(castInheritedAttr.getValue())) {
            castInherited = true;
        }
    }

}
