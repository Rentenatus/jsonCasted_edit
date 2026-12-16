/*
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.diff.DifferableNode;
import de.jare.jsoncasted.diff.MerkleHasher;
import de.jare.jsoncasted.diff.NodeKind;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.sst.SstNode;
import de.jare.jsoncasted.tools.SimpleStringSplitter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Abstract base class for all editable JSON tree nodes. Implements EditNode
 * interface and provides common tree structure functionality. Uses interval
 * labeling for efficient tree operations and maintains cached weights for
 *
 * @author Janusch Rentenatus
 */
public abstract non-sealed class EditNodeAbstract implements EditNode, DifferableNode, SimpleStringSplitter {

    /**
     * Default left range value for interval labeling.
     *
     * range = RIGHT - LEFT my be a Long too.
     */
    public final static long LEFT = 0;

    /**
     * Default right range value for interval labeling (Long.MAX_VALUE - 1).
     */
    public final static long RIGHT = Long.MAX_VALUE - 1;

    /**
     * Default times range value (Long.MIN_VALUE + 1).
     */
    public final static long ONSET = Long.MIN_VALUE + 1;

    private final long editId;
    private long leftRange;
    private long rightRange;
    private long timesRange;
    private EditNodeAbstract parent;
    private final List<EditNodeAbstract> children = new ArrayList<>();
    private final List<EditNodeAbstract> sortedChildren = new ArrayList<>();
    private int cachedWeight;
    private volatile EditStatus editStatus;
    private volatile String editMessage;

    // ParseState für On-the-Fly Parsing
    private volatile ParseState parseState = ParseState.NONE;
    private volatile long lastParsedHash;

    // Schwache Referenz zum Tree für Typzuordnung
    private volatile EditTree editTree;

    /**
     * Wood identity of this node: objects carry the raw id text of their {@code _woodObjectId} entry, arrays and
     * list properties carry the id of their {@code <"id">[...]} notation. {@code null} means the node has no identity.
     */
    private volatile String objektId;

    /**
     * Wood link target of this node: a reference stub stands in for an object or list that lives elsewhere (in the
     * tree or in the {@link EditLinkingSet} holding space) and carries no own field children. {@code null} means the
     * node is not a reference.
     */
    private volatile String linkTarget;

    /**
     * Minted display text of this node, computed at copy time from the node's own type template
     * ({@code @editString}) or its {@code name} child. A stash snapshot carries no live model
     * descriptor, so this text is the fallback label when no template resolves (e.g. in the
     * clipboard view or after pasting into a model-less tree). {@code null} means not minted.
     */
    private volatile String mintedDisplay;

    /**
     * Memoized Merkle subtree hash of the diff machinery (see docs/konzepte/TREE_DIFF.md (jsonCasted) in jsonCasted). Kept strictly apart
     * from the edit hash ({@link #lastParsedHash}): the Merkle hash is the subtree identity, comparable across
     * parses; the edit hash stays the local reparse trigger. {@code null} means not yet computed or invalidated.
     */
    private volatile Long merkleHash;

    /**
     * Creates a new EditNodeAbstract with a generated edit ID. Initializes with
     * default range values and stateless edit status.
     */
    public EditNodeAbstract() {
        this.editId = IdGenerator.EDIT_ID_GENERATOR.nextId();
        this.leftRange = LEFT;
        this.rightRange = RIGHT;
        this.timesRange = ONSET;
        this.cachedWeight = 1;
        this.editStatus = EditStatus.STATELESS;
        this.parseState = ParseState.NONE;
    }

    /**
     * Creates a new EditNodeAbstract with the specified edit ID. Initializes
     * with default range values and stateless edit status.
     *
     * @param editId the edit identifier to use
     */
    public EditNodeAbstract(long editId) {
        this.editId = editId;
        this.leftRange = LEFT;
        this.rightRange = RIGHT;
        this.timesRange = ONSET;
        this.cachedWeight = 1;
        this.editStatus = EditStatus.STATELESS;
        this.parseState = ParseState.NONE;
    }

    /**
     * Creates a new EditNodeAbstract with the specified ID and range values.
     *
     * @param editId the edit identifier to use
     * @param leftRange the left range value for interval labeling
     * @param rightRange the right range value for interval labeling
     * @param timesRange the times range value for tracking
     */
    EditNodeAbstract(long editId, long leftRange, long rightRange, long timesRange) {
        this.editId = editId;
        this.leftRange = leftRange;
        this.rightRange = rightRange;
        this.timesRange = timesRange;
        this.cachedWeight = 1;
        this.editStatus = EditStatus.STATELESS;
        this.parseState = ParseState.NONE;
    }

    @Override
    public long getEditId() {
        return editId;
    }

    @Override
    public EditStatus getEditStatus() {
        return editStatus;
    }

    /**
     * Sets the edit status for this node.
     *
     * @param editStatus the new edit status (one of EditStatus values)
     */
    @Override
    public void setEditStatus(EditStatus editStatus) {
        this.editStatus = editStatus;
    }

    @Override
    public String getEditMessage() {
        return editMessage;
    }

    /**
     * The scalar value text of the diff projection. Declared here because EditNode carries a default getValue()
     * while DifferableNode demands the method — the concrete kinds define their own value semantics.
     *
     * @return the raw value text, or {@code null}.
     */
    @Override
    public abstract String getValue();

    // ========== SstNode (sstnode-konzept.md): edit side of the common node view ==========
    // name()/scalarValue()/children() come from DifferableNode defaults; the typed scalars and the
    // resolution guards are implemented here once for the whole sealed hierarchy.

    @Override
    public JsonNodeType nodeType() {
        return this instanceof EditNodeProperty prop ? prop.getType() : JsonNodeType.OBJECT;
    }

    @Override
    public SstNode child(String name) {
        if (name == null || nodeType() == JsonNodeType.ARRAY) {
            return null; // array rows have synthetic names
        }
        for (EditNode child : getChildren()) {
            if (child instanceof EditNodeProperty prop && !(child instanceof EditNodeAnnotation)
                    && name.equals(prop.getName())) {
                return prop;
            }
        }
        return null;
    }

    @Override
    public String asText() {
        return nodeType() == JsonNodeType.STRING ? getValue() : null;
    }

    @Override
    public Double asNumber() {
        if (nodeType() != JsonNodeType.NUMBER) {
            return null;
        }
        try {
            return Double.valueOf(getValue());
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Long asLong() {
        if (nodeType() != JsonNodeType.LONG) {
            return null;
        }
        try {
            return Long.valueOf(getValue());
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Boolean asBoolean() {
        return nodeType() == JsonNodeType.BOOLEAN ? Boolean.valueOf(getValue()) : null;
    }

    @Override
    public boolean isModelResolved() {
        return getEditStatus() == EditStatus.OKAY;
    }

    @Override
    public void requireModelResolved() {
        if (!isModelResolved()) {
            throw new IllegalStateException("Edit node is not model-resolved (status " + getEditStatus() + "): " + this);
        }
    }

    @Override
    public Long metaNumber(String name) {
        if ("id".equals(name)) {
            return getEditId();
        }
        return EditNode.super.metaNumber(name);
    }

    @Override
    public String metaString(String name) {
        if ("name".equals(name)) {
            // enum pass-through: literal (the node value) -> enum constant name via the resolved type's permittedValues
            final String literal = getValue();
            final JsonTypeDescriptor type = resolvedType();
            if (literal != null && type != null && type.getPermittedValues() != null) {
                return type.getPermittedValues().get(literal);
            }
            return null;
        }
        return EditNode.super.metaString(name);
    }

    private JsonTypeDescriptor resolvedType() {
        if (this instanceof EditNodeProperty prop && prop.getJsonField() != null) {
            final EditTree tree = getEditTree();
            final JsonModelDescriptor desc = tree != null ? tree.getJsonModelDescriptor() : null;
            return desc != null ? desc.getType(prop.getJsonField().getTypeName()) : null;
        }
        if (this instanceof EditNodeObject obj) {
            return obj.getJsonType();
        }
        return null;
    }

    /**
     * Sets the edit message for this node.
     *
     * @param editMessage the edit message to set
     */
    @Override
    public void setEditMessage(String editMessage) {
        this.editMessage = editMessage;
    }

    // ========== ParseState methods ==========

    /**
     * Returns the parse state for this node.
     *
     * @return the parse state (one of ParseState values)
     */
    public ParseState getParseState() {
        return parseState;
    }

    /**
     * Sets the parse state for this node.
     *
     * @param parseState the new parse state
     */
    public void setParseState(ParseState parseState) {
        this.parseState = parseState;
    }

    /**
     * Returns the last parsed hash for this node.
     * Used for optimization to avoid unnecessary re-parsing.
     *
     * @return the last parsed hash value
     */
    public long getLastParsedHash() {
        return lastParsedHash;
    }

    /**
     * Sets the last parsed hash for this node.
     *
     * @param lastParsedHash the hash value to set
     */
    public void setLastParsedHash(long lastParsedHash) {
        this.lastParsedHash = lastParsedHash;
    }

    /**
     * Returns the wood identity of this node: the raw id text of the {@code _woodObjectId} entry on objects, or the id
     * of the {@code <"id">[...]} notation on arrays and list properties.
     *
     * @return the objektId, or null when the node has no identity
     */
    public String getObjektId() {
        return objektId;
    }

    /**
     * Sets the wood identity of this node.
     *
     * @param objektId the raw id text to set, or null to remove the identity
     */
    public void setObjektId(String objektId) {
        this.objektId = objektId;
        markMerkleDirty();
    }

    /**
     * Returns the wood link target of this node.
     *
     * @return the link target (e.g. "this::123"), or null when this node is not a reference stub
     */
    public String getLinkTarget() {
        return linkTarget;
    }

    /**
     * Sets the wood link target. A non-null link target turns this node into a reference stub.
     *
     * @param linkTarget the link target to set, or null to make this node a regular node
     */
    public void setLinkTarget(String linkTarget) {
        this.linkTarget = linkTarget;
        markMerkleDirty();
    }

    /**
     * Checks whether this node is a reference stub standing in for an object or list that lives elsewhere (in the
     * tree or in the EditLinkingSet holding space).
     *
     * @return true when a link target is set
     */
    public boolean isLinkReference() {
        return linkTarget != null && !linkTarget.isEmpty();
    }

    /**
     * Returns the minted display text (see field doc), or null when this node was never minted.
     *
     * @return the minted display text, or null
     */
    public String getMintedDisplay() {
        return mintedDisplay;
    }

    /**
     * Sets the minted display text (copy-time label for model-less contexts like the clipboard stash).
     *
     * @param mintedDisplay the display text, or null to clear
     */
    public void setMintedDisplay(String mintedDisplay) {
        this.mintedDisplay = mintedDisplay;
    }

    // ========== DifferableNode: read-only semantic projection for the diff engine (see docs/konzepte/TREE_DIFF.md (jsonCasted)) ==========

    /**
     * Returns the semantic node kind of the diff projection: object data is OBJECT (including primitive array
     * rows, which are EditNodeObject instances holding their text in the object value), array properties — plain
     * array properties and nested EditNodePropertyArr alike — are ARRAY, a property holding object data is
     * PROPERTY, everything else (scalar properties) is VALUE. Annotations are parse feedback and never take part
     * in a diff.
     *
     * @return the kind, never {@code null}.
     */
    @Override
    public NodeKind getKind() {
        if (this instanceof EditNodeObject) {
            return NodeKind.OBJECT;
        }
        if (this instanceof EditNodeProperty prop) {
            final JsonNodeType type = prop.getType();
            if (type == JsonNodeType.ARRAY) {
                return NodeKind.ARRAY;
            }
            if (type == JsonNodeType.OBJECT) {
                return NodeKind.PROPERTY;
            }
        }
        return NodeKind.VALUE;
    }

    /**
     * Returns the member key of this node in its parent: a property is the keyed member of its parent object, so
     * its key is its property name. Properties inside an array (nested array rows, scalar rows wrapped in
     * properties) are positional — their name is not a member key, otherwise a reorder reports the same label for
     * every row. Array rows and object data children have no member key.
     *
     * @return the property name for keyed members, else {@code null}.
     */
    @Override
    public String getMemberKey() {
        return this instanceof EditNodeProperty && getParent() instanceof EditNodeObject
                ? getName() : null;
    }

    /**
     * Returns the cast name ({@code _class} content) of object nodes; other kinds carry no cast.
     *
     * @return the cast name, or {@code null}.
     */
    @Override
    public String getCastName() {
        return this instanceof EditNodeObject ? ((EditNodeObject) this).getCastName() : null;
    }

    /**
     * Returns the scalar type tag of this node ({@code string}, {@code long}, {@code number}, {@code boolean},
     * {@code null}), or {@code null} for non-scalars. A type-only change is a VALUE change, never a no-op.
     *
     * @return the scalar type tag, or {@code null}.
     */
    @Override
    public String getValueTag() {
        if (this instanceof EditNodeProperty prop) {
            final JsonNodeType type = prop.getType();
            return type == null ? null : type.getName();
        }
        return null;
    }

    /**
     * Returns the children of this node in the diff projection: ordered, annotations excluded — they are parse
     * feedback, not content, and would otherwise turn editor state into diff noise.
     *
     * @return the projection children, never {@code null}.
     */
    @Override
    public List<DifferableNode> children() {
        final List<DifferableNode> result = new ArrayList<>(children.size());
        for (EditNodeAbstract child : children) {
            if (child instanceof EditNodeAnnotation) {
                continue;
            }
            result.add(child);
        }
        return result;
    }

    /**
     * Returns the memoized Merkle subtree hash, computing it bottom-up on first query (see
     * {@link MerkleHasher#nodeHash}). Mutations invalidate the chain of the mutated node through
     * {@link #markMerkleDirty()}, so the lazy recomputation is O(changed) per edit and O(depth) per node.
     *
     * @return the 64-bit Merkle hash of the subtree rooted at this node.
     */
    @Override
    public long getMerkleHash() {
        final Long cached = merkleHash;
        if (cached != null) {
            return cached;
        }
        final long hash = MerkleHasher.nodeHash(this); // children hash lazily through this call
        merkleHash = hash;
        return hash;
    }

    /**
     * Invalidates the memoized Merkle hash of this node and of all its ancestors — O(depth). Called by every
     * content or structure mutation, so a later {@link #getMerkleHash()} recomputes exactly the dirty chain.
     */
    protected void markMerkleDirty() {
        EditNodeAbstract node = this;
        while (node != null) {
            node.merkleHash = null;
            node = node.parent;
        }
    }

    /**
     * Computes a flat (non-recursive) hash for this node based on its immediate properties.
     * This is used to detect changes that require re-parsing without traversing the entire subtree.
     *
     * The hash is computed from:
     * - editId
     * - name
     * - value (if present)
     * - child count
     * - jsonType (for EditNodeObject) or jsonField (for EditNodeProperty)
     *
     * Including jsonType/jsonField ensures that when a parent's type changes,
     * the child's hash changes as well, triggering re-parsing of the child.
     *
     * @return a hash code representing the current state of this node
     */
    public long computeHash() {
        // Use name and value for content-based hashing
        String name = getName();
        String value = getValue();
        int childCount = getChildCount();

        // Include type-specific descriptors so that a parent type change
        // invalidates the child's hash and triggers re-parsing. For object
        // nodes the cast name is the primary parsing input and therefore
        // part of the hash as well.
        Object typeDescriptor = null;
        String castName = null;
        if (this instanceof EditNodeObject) {
            typeDescriptor = ((EditNodeObject) this).getJsonType();
            castName = ((EditNodeObject) this).getCastName();
        } else if (this instanceof EditNodeProperty) {
            typeDescriptor = ((EditNodeProperty) this).getJsonField();
        }

        // Combine all relevant factors into a single hash
        // Using Objects.hash to create a stable hash from multiple values
        // Objects.hash returns int, so we convert to long and ensure positive
        int hash = Objects.hash(
            editId,
            name,
            value,
            childCount,
            typeDescriptor,
            castName
        );
        return (long) hash & 0xFFFFFFFFL; // Ensure positive long value
    }

    /**
     * Checks if this node needs re-parsing based on its parse state.
     *
     * @return true if the node needs parsing (NONE or EDITED state)
     */
    public boolean needsParsing() {
        return parseState == null || parseState.needsParsing();
    }

    /**
     * Adds edit-related attributes to the provided map of JackAttribut objects.
     *
     * @param attributes the map to add attributes to
     * @return the modified attributes map
     */
    public Map<String, JackAttribut> putEditAttributes(Map<String, JackAttribut> attributes) {
        attributes.put("|edit id", new JackAttribut("edit id", getEditId()));
        attributes.put("|edit status", new JackAttribut("edit status", getEditStatus().toString()));
        attributes.put("|edit message", new JackAttribut("edit message", getEditMessage()));
        attributes.put("|parse state", new JackAttribut("parse state", getParseState().toString()));
        attributes.put("|last parsed hash", new JackAttribut("last parsed hash", getLastParsedHash()));
        attributes.put("|child count", new JackAttribut("child count", children.size()));
        return attributes;
    }

    @Override
    public long getLeftRange() {
        return leftRange;
    }

    /**
     * Sets the left range value for interval labeling.
     *
     * @param leftRange the new left range value
     */
    void setLeftRange(long leftRange) {
        this.leftRange = leftRange;
    }

    @Override
    public long getRightRange() {
        return rightRange;
    }

    /**
     * Sets the right range value for interval labeling.
     *
     * @param rightRange the new right range value
     */
    void setRightRange(long rightRange) {
        this.rightRange = rightRange;
    }

    @Override
    public long getTimesRange() {
        return timesRange;
    }

    void setTimesRange(long timesRange) {
        this.timesRange = timesRange;
    }

    // ========== Tree structure methods ==========
    @Override
    public EditNodeAbstract getParent() {
        return parent;
    }

    void setParent(EditNodeAbstract parent) {
        this.parent = parent;
    }

    /**
     * Sets the EditTree reference for this node. Used for type assignment
     * triggering.
     *
     * @param editTree the EditTree this node belongs to
     */
    void setEditTree(EditTree editTree) {
        this.editTree = editTree;
    }

    /**
     * Returns the EditTree this node belongs to.
     *
     * @return the EditTree, or null if not set
     */
    EditTree getEditTree() {
        return editTree;
    }

    @Override
    public List<EditNode> getChildren() {
        return Collections.unmodifiableList(children);
    }

    List<EditNodeAbstract> getAbstractChildren() {
        return Collections.unmodifiableList(children);
    }

    @Override
    public int getChildCount() {
        return children.size();
    }

    @Override
    public int getWeight(EditTimes weightMonitor) {
        int weight = 1;
        synchronized (weightMonitor) {
            for (EditNodeAbstract child : children) {
                weight += child.getWeight(weightMonitor);
            }
            return cachedWeight = weight;
        }
    }

    @Override
    public int getCachedWeight() {
        return cachedWeight;
    }

    @Override
    public EditNodeAbstract getChildAt(int index) {
        return children.get(index);
    }

    @Override
    public int getChildIndex(EditNode child) {
        return children.indexOf(child);
    }

    public boolean isRangeConsistent() {
        synchronized (sortedChildren) {
            // Pruefe gegen sortedChildren (nach Range sortiert)
            for (int i = 0; i < sortedChildren.size(); i++) {
                EditNodeAbstract child = sortedChildren.get(i);
                // Kind muss innerhalb des Eltern-Ranges liegen
                if (child.getLeftRange() < this.leftRange || child.getRightRange() > this.rightRange) {
                    return false;
                }
                // In sortierter Liste: Keine Ueberlappung wenn rightRange <= next.leftRange
                if (i < sortedChildren.size() - 1) {
                    EditNodeAbstract next = sortedChildren.get(i + 1);
                    if (child.getRightRange() > next.getLeftRange()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Adds a child node to this node at the end of the children list.
     *
     * @param child the child node to add
     * @param weightMonitor the EditTimes monitor for tracking
     */
    void addChild(EditNodeAbstract child, final EditTimes weightMonitor) {
        addChild(child, children.size(), weightMonitor);
    }

    /**
     * Adds a child node to this node at the specified index.
     *
     * @param child the child node to add
     * @param index the index at which to add the child
     * @param weightMonitor the EditTimes monitor for tracking
     */
    void addChild(EditNodeAbstract child, int index, final EditTimes weightMonitor) {
        addChildPhase1(child, index);
        addChildPhase2(child, weightMonitor);
    }

    /**
     * Phase 1 of adding a child: validates and prepares the child for addition.
     *
     * @param child the child node to add
     * @param index the index at which to add the child
     * @throws IllegalArgumentException if child is null
     * @throws IndexOutOfBoundsException if index is out of bounds
     */
    void addChildPhase1(EditNodeAbstract child, int index) {
        if (child == null) {
            throw new IllegalArgumentException("Child cannot be null");
        }
        if (index < 0 || index > children.size()) {
            throw new IndexOutOfBoundsException("Index: " + index);
        }
        EditNodeAbstract oldParent = child.getParent();
        if (oldParent != null && oldParent != this) {
            oldParent.removeChild(child);
        }
        children.add(index, child);
        child.setParent(this);
        markMerkleDirty(); // the parent's subtree hash changes with every structural edit

        // Setze die Tree-Referenz für das Kind, falls diese Node sie hat
        if (editTree != null) {
            child.setEditTree(editTree);
        }
    }

    /**
     * Phase 2 of adding a child: assigns range values to the child and adds it
     * to sortedChildren. Finds the largest available interval in sortedChildren
     * and assigns appropriate ranges.
     *
     * @param child the child node to add
     * @param weightMonitor the EditTimes monitor for tracking
     */
    private void addChildPhase2(EditNodeAbstract child, final EditTimes weightMonitor) {
        synchronized (weightMonitor) {
            // Finde den groessten freien Intervall in sortedChildren
            long maxGapStart = this.leftRange;
            long maxGapSize = 0;
            EditNodeAbstract current;

            synchronized (sortedChildren) {
                // Pruefe Intervall vor dem ersten Kind
                if (sortedChildren.isEmpty()) {
                    // Keine Kinder, ganzer Eltern-Range ist frei
                    maxGapSize = this.rightRange - this.leftRange + 1;
                    setNextFreeRangeTo(child, this.leftRange, maxGapSize, weightMonitor);
                    sortedChildren.add(child);
                    return;
                } else {
                    current = sortedChildren.get(0);
                    long gapSize = current.getLeftRange() - this.leftRange;
                    if (gapSize > maxGapSize) {
                        maxGapSize = gapSize;
                        maxGapStart = this.leftRange;
                    }
                }
                int sortedIndex = 0;

                // Pruefe Intervalle zwischen den Kindern
                for (int i = 1; i < sortedChildren.size(); i++) {
                    EditNodeAbstract next = sortedChildren.get(i);
                    long gapSize = next.getLeftRange() - current.getRightRange() - 1;
                    if (gapSize > maxGapSize) {
                        maxGapSize = gapSize;
                        maxGapStart = current.getRightRange() + 1;
                        sortedIndex = i;
                    }
                    current = next;
                }

                // Pruefe Intervall nach dem letzten Kind
                long gapSize = this.rightRange - current.getRightRange();
                if (gapSize > maxGapSize) {
                    maxGapSize = gapSize;
                    maxGapStart = current.getRightRange() + 1;
                    sortedIndex = sortedChildren.size();
                }

                if (maxGapSize > 0) {
                    setNextFreeRangeTo(child, maxGapStart, maxGapSize, weightMonitor);
                } else {
                    sortedIndex = sortedChildren.size();
                    child.setLeftRange(this.rightRange);
                    child.setRightRange(this.rightRange);
                    child.setTimesRange(weightMonitor.update());
                    child.rangeRelabelingFor(1);
                }
                sortedChildren.add(sortedIndex, child);
            }
        }
    }

    /**
     * Fast version of phase 2 that only adds the child to sortedChildren
     * without range calculation.
     *
     * @param child the child node to add
     */
    void addChildPhase2Fast(EditNodeAbstract child) {
        synchronized (sortedChildren) {
            sortedChildren.add(child);
        }
    }

    /**
     * Assigns range values to a child node based on the largest available
     * interval. Uses 25% of the largest available interval on the left side, at
     * least weight*2.
     *
     * @param child the child node to assign ranges to
     * @param gapStart the start of the available gap
     * @param maxGapSize the size of the available gap
     * @param weightMonitor the EditTimes monitor for tracking
     * @return the start of the assigned range
     */
    private long setNextFreeRangeTo(EditNodeAbstract child, long gapStart, long maxGapSize, final EditTimes weightMonitor) {
        int weight = child.getWeight(weightMonitor);
        // Use 25% of the largest available interval on the left side—at least `weight * 2`,
        //  but no more than the available amount.
        long rangeSize = Math.max(0, Math.min(maxGapSize, Math.max(weight + weight, maxGapSize / 4)));
        child.setLeftRange(gapStart);
        child.setRightRange(Math.min(this.rightRange, gapStart + rangeSize));
        child.setTimesRange(weightMonitor.update());
        child.rangeRelabelingFor(weight - 1);
        return gapStart;
    }

    /**
     * Performs range relabeling for this node and its children. Adjusts range
     * values to maintain proper interval labeling.
     *
     * @param weightMonitor the EditTimes monitor for tracking
     */
    public void rangeRelabeling(final EditTimes weightMonitor) {
        int size;
        EditNodeAbstract[] sortetArr;
        synchronized (sortedChildren) {
            sortetArr = sortedChildren.toArray(new EditNodeAbstract[size = sortedChildren.size()]);
        }
        if (size == 0) {
            return;
        }

        int totalWeight = 0;
        synchronized (weightMonitor) {
            for (EditNodeAbstract child : sortetArr) {
                int weight = child.getWeight(weightMonitor);
                totalWeight += weight;
            }
            long range = rightRange - leftRange + 1;
            if (parent == null || totalWeight + totalWeight < range) { // 100% offset
                setTimesRange(weightMonitor.update());
                rangeRelabelingFor(totalWeight);
                return;
            }
        }
        // Fallback:
        parent.rangeRelabeling(weightMonitor);
    }

    /**
     * Recursively performs range relabeling for this node's children based on
     * total weight. Distributes at least 75% of the range proportionally to
     * child weights.
     *
     * @param totalWeight the total weight of all children
     */
    private void rangeRelabelingFor(int totalWeight) {
        int size;
        EditNodeAbstract[] sortetArr;
        synchronized (sortedChildren) {
            sortetArr = sortedChildren.toArray(new EditNodeAbstract[size = sortedChildren.size()]);
        }

        if (size == 0) {
            return;
        }
        // Mindestes 75.0% verteilen
        double lookingRange = this.rightRange - this.leftRange + 1; // inklusiv
        lookingRange = lookingRange * Math.max(0.75d, totalWeight / lookingRange);

        // Verteile anteilig an Gewichten chronologisch
        long currentStart = this.leftRange;
        for (int i = 0; i < size; i++) {
            EditNodeAbstract child = sortetArr[i];
            int weight = child.getCachedWeight();
            double weightRatio = ((double) weight) / totalWeight;
            long rangeSize = Math.max(1, (long) (weightRatio * lookingRange + 0.5d));
            child.setLeftRange(currentStart);
            child.setRightRange(Math.min(this.rightRange, currentStart + rangeSize - 1)); // inklusiv
            child.setTimesRange(getTimesRange());
            currentStart = Math.min(this.rightRange, child.getRightRange() + 1);
            child.rangeRelabelingFor(weight - 1);
        }
    }

    /**
     * Removes a child node from this node.
     *
     * @param child the child node to remove
     * @return true if the child was removed, false otherwise
     */
    public boolean removeChild(EditNodeAbstract child) {
        boolean removed = children.remove(child);
        if (removed) {
            synchronized (sortedChildren) {
                sortedChildren.remove(child);
                child.setParent(null);
                child.setEditTree(null); // Tree-Referenz zurücksetzen
                // Notify child that it was removed
                child.sayOnRemoved(this);
            }
            markMerkleDirty();
        }
        return removed;
    }

    /**
     * Creates a deep copy of this node with the option to regenerate the edit
     * ID.
     *
     * @param regenerateEditId if true, generates a new edit ID for the copy
     * @return a deep copy of this node
     */
    public abstract EditNodeAbstract deepCopy(boolean regenerateEditId);

    /**
     * Creates a deep copy of this node with a new edit ID.
     *
     * @return a deep copy of this node with a new edit ID
     */
    public EditNodeAbstract deepCopy() {
        return deepCopy(true);
    }

    /**
     * Called when this node is removed from its parent node, giving the parent
     * a chance to update its internal state.
     *
     * @param parent the parent node from which this node was removed
     */
    abstract void sayOnRemoved(EditNode parent);

    // ========== Factory methods ==========
    /**
     * Creates and adds a new child node with the specified name.
     *
     * @param aName the name for the new child node
     * @param asArray if true, creates an array child node
     * @param weightMonitor the EditTimes monitor for tracking
     * @return the newly created child node
     */
    public EditNodeAbstract addNewChild(String aName, boolean asArray, final EditTimes weightMonitor) {
        EditNodeAbstract child = asArray ? createArrChild(aName) : createChild(aName);
        addChild(child, weightMonitor);
        return child;
    }

    /**
     * Creates and adds a new child node with the specified name at the
     * specified index.
     *
     * @param aName the name for the new child node
     * @param index the index at which to add the child
     * @param asArray if true, creates an array child node
     * @param weightMonitor the EditTimes monitor for tracking
     * @return the newly created child node
     */
    EditNodeAbstract addNewChild(String aName, int index, boolean asArray, final EditTimes weightMonitor) {
        EditNodeAbstract child = asArray ? createArrChild(aName) : createChild(aName);
        addChild(child, index, weightMonitor);
        return child;
    }

    /**
     * Creates a new child node with the specified name.
     *
     * @param aName the name for the new child node
     * @return a new EditNodeAbstract child node
     */
    public abstract EditNodeAbstract createChild(String aName);

    /**
     * Creates a new array child node with the specified name.
     *
     * @param aName the name for the new array child node
     * @return a new EditNodeAbstract array child node
     */
    public abstract EditNodeAbstract createArrChild(String aName);

    /**
     * Creates a new neighbor node with the specified name.
     *
     * @param aName the name for the new neighbor node
     * @return a new EditNodeAbstract neighbor node
     */
    public abstract EditNodeAbstract createNeighbor(String aName);

}
