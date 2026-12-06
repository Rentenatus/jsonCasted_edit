/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.command;

import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.SimpleEntry;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.sst.ComparatorSstNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Command that sorts the children of a sortable array property by a declared comparator (sstnode-konzept.md,
 * {@code @sortableList} whitelist): one undo step, one journal entry - the array order is semantically relevant in
 * JSON.
 *
 * <p>
 * Only the comparator name is whitelisted ({@link EditNodeProperty#getSortableList()}); the spec comes from the
 * field declaration ({@link EditNodeProperty#getComparatorDefs()}) and is parsed on use via
 * {@code DslComparatorDef.toComparator()} - the command receives the built {@link ComparatorSstNode}.</p>
 *
 * <p>
 * Green/throw rule: only model-resolved children ({@link de.jare.jsoncasted.sst.SstNode#isModelResolved()}) take
 * part in the sort; unresolved children keep their positions ("nicht geparst = nicht sortiert"). The command
 * itself works only in hard parse mode - {@link #check} requires a resolved field and the comparator name in the
 * whitelist.</p>
 *
 * @author Janusch Rentenatus
 */
public class SortNodesCommand extends AbstractEditCommand {

    private final SimpleEntry parentEntry;
    private final ComparatorSstNode comparator;
    private final String comparatorName;
    private long[] oldOrder;
    private long[] newOrder;

    /**
     * Creates a sort command for the children of the given array property.
     *
     * @param parent the array property whose children are sorted.
     * @param comparator the built comparator (from the whitelisted declaration's spec).
     * @param comparatorName the whitelist name of the comparator, e.g. {@code "byAge"}.
     */
    public SortNodesCommand(EditNodeAbstract parent, ComparatorSstNode comparator, String comparatorName) {
        super(CommandType.OTHER, "Sort by " + comparatorName);
        this.parentEntry = new SimpleEntry(Objects.requireNonNull(parent, "parent"));
        this.comparator = Objects.requireNonNull(comparator, "comparator");
        this.comparatorName = Objects.requireNonNull(comparatorName, "comparatorName");
    }

    /**
     * Returns the whitelist name of the comparator this command sorts by.
     *
     * @return the comparator name.
     */
    public String getComparatorName() {
        return comparatorName;
    }

    /**
     * Returns the child order (edit ids) before the last execution.
     *
     * @return the old order, or null if never executed.
     */
    public long[] getOldOrder() {
        return oldOrder != null ? oldOrder.clone() : null;
    }

    /**
     * Returns the child order (edit ids) after the last execution.
     *
     * @return the new order, or null if never executed.
     */
    public long[] getNewOrder() {
        return newOrder != null ? newOrder.clone() : null;
    }

    private EditNodeAbstract parent(EditTree tree) {
        return tree.findNodeByIdAndRange(parentEntry);
    }

    @Override
    public CommandAvailability check(EditTree tree) {
        if (tree == null) {
            return CommandAvailability.disallowed("editor.command.tree.missing");
        }
        final EditNodeAbstract parent = parent(tree);
        if (parent == null) {
            return CommandAvailability.disallowed("editor.command.sort.parentMissing");
        }
        if (parent instanceof EditNodeObject mapContainer && isMapContainer(mapContainer)) {
            // transient map key sort: edit layer only, read-only views included, no @sortableList whitelist needed
            return greenChildren(parent).size() < 2
                    ? CommandAvailability.useless("editor.command.sort.nothingToSort")
                    : CommandAvailability.allowed();
        }
        if (!(parent instanceof EditNodeProperty prop) || prop.getType() != JsonNodeType.ARRAY) {
            return CommandAvailability.disallowed("editor.command.sort.notAnArray");
        }
        if (prop.getJsonField() == null) {
            return CommandAvailability.disallowed("editor.command.sort.softParse");
        }
        if (!prop.getSortableList().contains(comparatorName)) {
            return CommandAvailability.disallowed("editor.command.sort.notWhitelisted", comparatorName);
        }
        if (greenChildren(parent).size() < 2) {
            return CommandAvailability.useless("editor.command.sort.nothingToSort");
        }
        return CommandAvailability.allowed();
    }

    @Override
    protected CommandResult doExecute(EditTree tree, boolean redoAction) {
        final EditNodeAbstract parent = parent(tree);
        final List<EditNodeAbstract> children = childrenOf(parent);
        final List<EditNodeAbstract> sorted = computeSortedOrder(children);
        oldOrder = idsOf(children);
        newOrder = idsOf(sorted);
        applyOrder(tree, parent, sorted);
        return new CommandResult(this, redoAction ? CommandAction.REDO : CommandAction.EXECUTE,
                new EditNodeAbstract[]{parent}, null, null, null,
                sorted.toArray(new EditNodeAbstract[0]), null, UPDATE_ACTIONS);
    }

    @Override
    protected CommandResult doUndo(EditTree tree) {
        final EditNodeAbstract parent = parent(tree);
        final List<EditNodeAbstract> children = childrenOf(parent);
        final List<EditNodeAbstract> restored = byIds(children, oldOrder);
        applyOrder(tree, parent, restored);
        return new CommandResult(this, CommandAction.UNDO,
                new EditNodeAbstract[]{parent}, null, null, null,
                restored.toArray(new EditNodeAbstract[0]), null, UPDATE_ACTIONS);
    }

    /**
     * Computes the new child order: the model-resolved (green) children sorted by the comparator, placed at the
     * positions the green children had; unresolved children stay where they are.
     */
    private List<EditNodeAbstract> computeSortedOrder(List<EditNodeAbstract> children) {
        final List<EditNodeAbstract> result = new ArrayList<>(children);
        final List<Integer> greenIdx = new ArrayList<>();
        final List<EditNodeAbstract> green = new ArrayList<>();
        for (int i = 0; i < children.size(); i++) {
            if (children.get(i).isModelResolved()) {
                greenIdx.add(i);
                green.add(children.get(i));
            }
        }
        green.sort(comparator);
        for (int k = 0; k < greenIdx.size(); k++) {
            result.set(greenIdx.get(k), green.get(k));
        }
        return result;
    }

    /**
     * Checks whether the node is a map container (its type is a raw {@code JsonInstance<elementType>} map wrapper).
     *
     * @param node the node to check
     * @return true when the node's resolved type is a map wrapper type
     */
    public static boolean isMapContainer(EditNode node) {
        if (!(node instanceof EditNodeObject obj)) {
            return false;
        }
        final de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor type = obj.getJsonType();
        return type != null && de.jare.jsoncasted.lang.JsonInstance.isWrapperTypeName(type.getTypeName());
    }

    private static List<EditNodeAbstract> greenChildren(EditNodeAbstract parent) {
        final List<EditNodeAbstract> green = new ArrayList<>();
        for (EditNode child : parent.getChildren()) {
            if (child instanceof EditNodeAbstract abs && abs.isModelResolved()) {
                green.add(abs);
            }
        }
        return green;
    }

    private static List<EditNodeAbstract> childrenOf(EditNodeAbstract parent) {
        final List<EditNodeAbstract> out = new ArrayList<>();
        for (EditNode child : parent.getChildren()) {
            out.add((EditNodeAbstract) child);
        }
        return out;
    }

    private static long[] idsOf(List<EditNodeAbstract> nodes) {
        final long[] ids = new long[nodes.size()];
        for (int i = 0; i < nodes.size(); i++) {
            ids[i] = nodes.get(i).getEditId();
        }
        return ids;
    }

    private static List<EditNodeAbstract> byIds(List<EditNodeAbstract> children, long[] order) {
        final List<EditNodeAbstract> out = new ArrayList<>(children.size());
        for (long id : order) {
            EditNodeAbstract found = null;
            for (EditNodeAbstract child : children) {
                if (child.getEditId() == id) {
                    found = child;
                    break;
                }
            }
            if (found == null) {
                throw new IllegalStateException("child " + id + " not found for order restore");
            }
            out.add(found);
        }
        return out;
    }

    private static void applyOrder(EditTree tree, EditNodeAbstract parent, List<EditNodeAbstract> order) {
        for (EditNodeAbstract child : childrenOf(parent)) {
            tree.removeNode(child);
        }
        for (int i = 0; i < order.size(); i++) {
            tree.addChild(parent, order.get(i), i);
        }
    }
}
