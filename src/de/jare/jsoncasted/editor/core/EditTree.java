/*
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.lang.JsonNode;
import de.jare.jsoncasted.lang.JsonResource;
import de.jare.jsoncasted.lang.JsonTerms;
import de.jare.jsoncasted.lang.ResourceFingerprint;
import de.jare.jsoncasted.project.BaseSnapshotFiles;
import java.io.File;
import java.io.FileReader;
import java.nio.file.Files;
import java.nio.file.Path;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonFieldTypeNote;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Represents the editable tree structure for JSON data. Maintains a hierarchy of EditNode instances and provides fast
 * lookup by ID.
 *
 * @author Janusch Rentenatus
 */
public class EditTree {

    private final EditNodeAbstract root;
    private final EditTimes weightMonitor;
    private EditProviderBox expectedBox;
    private EditLinkingSet linkingSet;
    // File level metadata that has no editable representation in the tree: the root's _woodProviders
    // member captured at import (concept project-view.md, fix of the provider round trip).
    // The editor keeps it verbatim and EditTreeWriter writes it back on save - a save may never
    // silently strip the bundle wiring of a file.
    private JsonNode providersNode;
    private String descriptionFilePath;
    // set when a referenced model description could not be loaded (validation.md §8): the tree then
    // parses without model (no parse mode possible), but the error must stay visible - banner + marker
    private String modelError;
    private String providerName = JsonTerms.THIS_SYNONYM;
    private ParseMode parseMode = ParseMode.SOFT_PARSE;
    private JsonModelDescriptor jsonModelDescriptor;
    private JsonTypeDescriptor rootType;

    // On-the-Fly Parsing Infrastruktur
    private TypeParserService parserService;
    private TypeParserListener parserListener;
    private final ConcurrentLinkedQueue<EditNodeAbstract> parseQueue = new ConcurrentLinkedQueue<>();
    private final java.util.concurrent.Semaphore parseQueueSignal = new java.util.concurrent.Semaphore(0);
    private final Set<EditNodeAbstract> pendingNodes = ConcurrentHashMap.newKeySet();

    /**
     * Creates a new EditTree with a root node containing the specified text. The root node is initialized as an
     * EditNodeObject with the given text, and the tree is ready to be manipulated with various edit commands.
     *
     * @param rootText the text to be contained in the root node of the tree
     */
    public EditTree(String rootText) {
        this(new EditNodeObject(String.valueOf(rootText)), new EditTimes());
    }

    /**
     * Creates a new EditTree around an existing root, for example a deep copy shown in a second view: the root is
     * range-relabeled, gets this tree as its edit tree and the parse states of a fresh tree (NONE) - it is
     * detached from the origin tree's parse and linking state.
     *
     * @param root the root node of the tree, not null.
     */
    public EditTree(EditNodeAbstract root) {
        this(root, new EditTimes());
    }

    /**
     * Creates a new EditTree with the specified root node. The provided root node becomes the top-level node of the
     * tree, and all subsequent nodes added to the tree will be organized under this root. This constructor allows for
     * initializing the tree with a pre-defined structure if desired.
     *
     * @param root the root node of the tree, which must not be null and will serve as the base for all other nodes in
     * the tree
     */
    EditTree(EditNodeAbstract root, EditTimes weightMonitor) {
        this.root = root;
        this.weightMonitor = weightMonitor;
        rangeRelabeling(root);

        // Setze die Tree-Referenz für den Root Node und alle Nachfahren.
        // Children werden beim addChildPhase1 normalerweise vom Parent
        // vererbt, aber JsonTreeConverter baut den Baum bevor das EditTree
        // existiert, sodass die Tree-Referenz nie propagiert wurde.
        root.setEditTree(this);
        propagateEditTree(root);

        // Initialisiere den ParseState für alle Knoten auf NONE
        initializeParseStates(root);
    }

    /**
     * Propagiert die Tree-Referenz rekursiv auf alle Nachfahren des übergebenen Knotens. Wird im Konstruktor
     * aufgerufen, um sicherzustellen, dass jeder Knoten im Baum seine EditTree-Referenz kennt.
     *
     * @param node der Startknoten
     */
    private void propagateEditTree(EditNodeAbstract node) {
        if (node == null) {
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            EditNode child = node.getChildAt(i);
            if (child instanceof EditNodeAbstract) {
                ((EditNodeAbstract) child).setEditTree(this);
                propagateEditTree((EditNodeAbstract) child);
            }
        }
    }

    /**
     * Initialisiert den ParseState für alle Knoten im Baum auf NONE. Wird beim Erstellen des Baums aufgerufen.
     *
     * @param node der Startknoten (normalerweise root)
     */
    private void initializeParseStates(EditNodeAbstract node) {
        if (node != null) {
            node.setParseState(ParseState.NONE);
            node.setLastParsedHash(0);
            for (int i = 0; i < node.getChildCount(); i++) {
                EditNode child = node.getChildAt(i);
                if (child instanceof EditNodeAbstract) {
                    initializeParseStates((EditNodeAbstract) child);
                }
            }
        }
    }

    /**
     * Returns the root node of the tree. The root node is the top-level node from which all other nodes in the tree
     * descend. It serves as the entry point for traversing and manipulating the tree structure. This method allows
     * access to the root node for operations such as adding child nodes, searching for nodes, and performing edits on
     * the tree.
     *
     *
     * @return the root node of the tree
     *
     */
    public EditNodeAbstract getRoot() {
        return root;
    }

    /**
     * Finds a node in the tree based on the provided reference node. This method uses the edit ID (and by interval
     * labeling left range, and times range) of the reference node to locate the corresponding node in the tree.
     *
     * @param referenz the reference node containing the edit ID, (and by interval labeling left range, and times range)
     * to search for in the tree
     * @return the node in the tree that matches the criteria specified by the reference node, or null if no such node
     * is found
     */
    public EditNodeAbstract findNodeByIdAndRange(EditNode referenz) {
        return findNodeByIdAndRange(referenz.getEditId(), referenz.getLeftRange(), referenz.getTimesRange(),
                root, true);
    }

    /**
     * Finds a node in the tree based on the provided abstract entry. This method uses the node ID (and by interval
     * labeling left range, and times range) of the abstract entry to locate the corresponding node in the tree.
     *
     * Start is the root node.
     *
     * @param entry the abstract entry containing the node ID, (and by interval labeling left range, and times range) to
     * search for in the tree
     * @return the node in the tree that matches the criteria specified by the abstract entry, or null if no such node
     * is found
     */
    public EditNodeAbstract findNodeByIdAndRange(SimpleEntry entry) {
        return findNodeByIdAndRange(entry.nodeId, entry.leftRange, entry.timesRange, root, true);
    }

    /**
     * Finds a node in the tree based on the provided node ID, left range, and times range. This method uses the node ID
     * (and by interval labeling left range, and times range) of the abstract entry to locate the corresponding node in
     * the tree.
     *
     * Start is the root node.
     *
     * @param id the ID of the node to search for
     * @param left the left range of the node to search for
     * @param times the times range of the node to search for
     * @return the node in the tree that matches the criteria specified by the parameters, or null if no such node is
     * found
     */
    public EditNodeAbstract findNodeByIdAndRange(long id, long left, long times) {
        return findNodeByIdAndRange(id, left, times, root, true);
    }

    /**
     * Finds a node in the tree based on the provided node ID, left range, and times range, with an option for fallback.
     * This method uses the node ID (and by interval labeling left range, and times range) of the abstract entry to
     * locate the corresponding node in the tree.
     *
     * @param id the ID of the node to search for
     * @param left the left range of the node by interval labeling to search for
     * @param times the times range of the node by interval labeling to search for
     * @param fallback whether to use fallback mechanism
     * @return the node in the tree that matches the criteria specified by the parameters, or null if no such node is
     * found
     */
    public EditNodeAbstract findNodeByIdAndRange(long id, long left, long times, boolean fallback) {
        return findNodeByIdAndRange(id, left, times, root, fallback);
    }

    /**
     * Finds a node in the tree based on the provided node ID, left range, and times range, with an option for fallback.
     * This method uses the node ID (and by interval labeling left range, and times range) of the abstract entry to
     * locate the corresponding node in the tree.
     *
     * @param id the ID of the node to search for
     * @param left the left range of the node by interval labeling to search for
     * @param times the times range of the node by interval labeling to search for
     * @param startNode the node to start the search from
     * @param fallback whether to use fallback mechanism
     * @return the node in the tree that matches the criteria specified by the parameters, or null if no such node is
     * found
     */
    public EditNodeAbstract findNodeByIdAndRange(long id, long left, long times, EditNodeAbstract startNode, boolean fallback) {
        EditNodeAbstract ret = findNodeByIdAndRange(id, left, times, startNode);
        if (ret == null && fallback) {
            return findNodeById(id, startNode);
        }
        return ret;
    }

    /**
     * Finds a node in the tree based on the provided node ID, left range, and times range, starting from a specified
     * node. This method performs a search through the tree structure beginning at the given start node to find a node
     * that matches the specified criteria. The search checks if the current node matches the ID, and if not, it
     * iterates through the children of the current node to find a match based on the left range and times range. If a
     * matching node is found, it is returned; otherwise, the method returns null.
     *
     * @param id the ID of the node to search for
     * @param left the left range of the node by interval labeling to search for
     * @param times the times range of the node by interval labeling to search for
     * @param startNode the node to start the search from
     * @return
     */
    private EditNodeAbstract findNodeByIdAndRange(long id, long left, long times, EditNodeAbstract startNode) {
        if (startNode == null) {
            return null;
        }

        // Check if current node matches the id
        if (startNode.getEditId() == id) {
            return startNode;
        }

        // Iterate through all children
        for (int i = 0; i < startNode.getChildCount(); i++) {
            EditNodeAbstract child = startNode.getChildAt(i);
            if (child == null) {
                continue;
            }

            // If child matches the id, return it
            if (child.getEditId() == id) {
                return child;
            }

            // Check if timesRange is greater than times - use old method
            if (child.getTimesRange() > times) {
                EditNodeAbstract result = findNodeById(id, child);
                if (result != null) {
                    return result;
                }
                continue;
            }

            // Check if left is within the child's range (inclusive)
            if (left >= child.getLeftRange() && left <= child.getRightRange()) {
                EditNodeAbstract result = findNodeByIdAndRange(id, left, times, child);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    /**
     * Finds a node in the tree based on the provided node ID, starting from a specified node.
     *
     * It dont using interval labeling, so it is not as efficient as findNodeByIdAndRange.
     *
     * Start is the root node.
     *
     * @param id the ID of the node to search for
     * @return the node in the tree that matches the specified ID, or null if no such node is found
     */
    public EditNodeAbstract findNodeById(long id) {
        return findNodeById(id, root);
    }

    /**
     * Finds a node in the tree based on the provided node ID, starting from a specified node. This method performs a
     * search through the tree structure beginning at the given start node to find a node that matches the specified ID.
     * The search checks if the current node matches the ID, and if not, it iterates through the children of the current
     * node to find a match based on the ID alone. If a matching node is found, it is returned; otherwise, the method
     * returns null.
     *
     * It dont using interval labeling, so it is not as efficient as findNodeByIdAndRange.
     *
     * @param id the ID of the node to search for
     * @param startNode the node to start the search from
     * @return the node in the tree that matches the specified ID, or null if no such node is found
     */
    public EditNodeAbstract findNodeById(long id, EditNodeAbstract startNode) {
        if (startNode == null) {
            return null;
        }

        java.util.ArrayDeque<EditNodeAbstract> stack = new java.util.ArrayDeque<>();
        stack.push(startNode);

        while (!stack.isEmpty()) {
            EditNodeAbstract node = stack.pop();

            if (node.getEditId() == id) {
                return node;
            }

            for (int i = node.getChildCount() - 1; i >= 0; i--) {
                EditNodeAbstract child = (EditNodeAbstract) node.getChildAt(i);
                if (child != null) {
                    stack.push(child);
                }
            }
        }
        return null;
    }

    public boolean isNodeOfThisTree(EditNode node) {
        return node.isOrHasParent(root);
    }

    /**
     * Checks if the tree contains a node with the specified ID.
     *
     * @param start the node to start the search from
     * @param search the node to search for within the tree
     * @return true if the tree contains a node with the specified ID, false otherwise
     */
    public boolean hasNodeStarting(EditNodeAbstract start, EditNode search) {
        if (start == null) {
            return false;
        }
        return findNodeByIdAndRange(search.getEditId(), search.getLeftRange(), search.getTimesRange(), start) != null;
    }

    /**
     * Checks if the tree contains a node with the specified ID.
     *
     * It dont using interval labeling, so it is not as efficient as findNodeByIdAndRange.
     *
     * @param id the ID of the node to check for in the tree
     * @return
     */
    public boolean containsNode(long id) {
        return findNodeById(id) != null;
    }

    /**
     * Adds a new node to the tree under the specified parent node.
     *
     * @param parentNode the parent node under which the new node should be added
     * @param template the template of new node to be added to the tree
     * @param regenerateEditId
     * @return true if the node was added successfully, false otherwise
     */
    public EditNodeAbstract addNode(EditNodeAbstract parentNode, EditNodeAbstract template, boolean regenerateEditId) {
        return addNode(parentNode, template, -1, regenerateEditId);
    }

    /**
     * Adds a new node to the tree under the specified parent node at a given index.
     *
     * @param parentNode the parent node under which the new node should be added
     * @param template the template of new node to be added to the tree
     * @param index the index at which the new node should be inserted under the parent node, or -1 to append to the end
     * of the children list
     * @param regenerateEditId
     * @return newNode if the node was added successfully
     */
    public EditNodeAbstract addNode(EditNodeAbstract parentNode, EditNodeAbstract template, int index, boolean regenerateEditId) {
        if (template == null) {
            throw new IllegalArgumentException("New node cannot be null");
        }
        if (parentNode == null) {
            throw new IllegalStateException("Parent node cannot be null");
        }
        checkMembership(parentNode);
        if (!regenerateEditId) {
            checkCycles(template, parentNode);
        }
        EditNodeAbstract newNode = template.deepCopy(regenerateEditId);

        if (index >= 0 && index <= parentNode.getChildCount()) {
            addChild(parentNode, newNode, index);
        } else {
            addChild(parentNode, newNode);
        }

        return newNode;
    }

    /**
     * Adds a new child node to the specified parent node.This method takes the parent node and the text for the new
     * child node as parameters.
     *
     * @param parentNode the parent node under which the new child node should be added
     * @param nodeText the text to be contained in the new child node
     * @param asArray
     * @return the newly created child node that was added to the tree
     */
    public EditNodeAbstract addNewChild(EditNodeAbstract parentNode, String nodeText, boolean asArray) {
        checkParentProps(parentNode);
        EditNodeAbstract newNode = parentNode.addNewChild(nodeText, asArray, weightMonitor);

        // Automatische Typzuordnung für den neuen Node
        if (jsonModelDescriptor != null) {
            newNode.tryAssignType(jsonModelDescriptor);
        }

        // Notify parser listener about child addition
        notifyChildAdded(parentNode, newNode);

        return newNode;
    }

    /**
     * Adds a new child node to the specified parent node at a given index.This method takes the parent node, the text
     * for the new child node, and the index at which the new child node should be inserted as parameters.
     *
     * @param parentNode the parent node under which the new child node should be added
     * @param nodeText the text to be contained in the new child node
     * @param index the index at which the new child node should be inserted under the parent node, or -1 to append to
     * the end of the children list
     * @param asArray
     * @return the newly created child node that was added to the tree
     */
    public EditNodeAbstract addNewChild(EditNodeAbstract parentNode, String nodeText, int index, boolean asArray) {
        checkParentProps(parentNode);
        EditNodeAbstract newNode = parentNode.addNewChild(nodeText, index, asArray, weightMonitor);

        // Automatische Typzuordnung für den neuen Node
        if (jsonModelDescriptor != null) {
            newNode.tryAssignType(jsonModelDescriptor);
        }

        // Notify parser listener about child addition
        notifyChildAdded(parentNode, newNode);

        return newNode;
    }

    /**
     * Checks the properties of the parent node to ensure it is valid for adding a child node. This method verifies that
     * the parent node is not null and that it is part of the tree structure. If the parent node is null, it throws an
     * IllegalArgumentException. If the parent node is not part of the tree, it also throws an IllegalArgumentException.
     * This method is used as a precondition check before adding a child node to ensure that the operation is performed
     * on a valid parent node within the tree.
     *
     * @param parentNode the parent node to be checked for validity before adding a child node
     * @throws IllegalArgumentException if the parent node is null or not part of the tree
     */
    public void checkParentProps(EditNode parentNode) throws IllegalArgumentException {
        if (parentNode == null) {
            throw new IllegalArgumentException("Parent node cannot be null.");
        }
        checkMembership(parentNode);
    }

    /**
     * Checks the properties of the new node and parent node to ensure they are valid for adding a child node. This
     * method verifies that both nodes are not null and that the new node can be a child of the parent node. If either
     * node is null, it throws an IllegalArgumentException. If the new node cannot be a child of the parent node, it
     * also throws an IllegalArgumentException. This method is used as a precondition check before adding a child node
     * to ensure that the operation is performed on valid nodes within the tree.
     *
     * @param newNode the new node to be checked for validity before adding as a child
     * @param parentNode the parent node to be checked for validity before adding a child node
     * @throws IllegalArgumentException if either node is null or the new node cannot be a child of the parent node
     */
    public void checkNewAndParentProps(EditNodeAbstract newNode, EditNode parentNode) throws IllegalArgumentException {
        if (newNode == null || parentNode == null) {
            throw new IllegalArgumentException("New and parent nodes cannot be null.");
        }
        checkMembership(parentNode);
        checkCycles(newNode, parentNode);
        if (!newNode.canBeChildOf(parentNode)) {
            throw new IllegalArgumentException("This new node cannot become a child of the specified parent.");
        }
    }

    /**
     * Checks if the parent node is part of the tree structure.
     *
     * @param node the parent node to be checked
     * @throws IllegalArgumentException if the parent node is not part of the tree
     */
    public void checkMembership(EditNode node) throws IllegalArgumentException {
        if (!isNodeOfThisTree(node)) {
            throw new IllegalArgumentException("The node must be a node from the tree");
        }
    }

    /**
     * Checks for cycles in the tree structure.
     *
     * @param newNode the new node to be checked
     * @param parentNode the parent node to be checked
     * @throws IllegalArgumentException if a cycle is detected
     */
    public void checkCycles(EditNodeAbstract newNode, EditNode parentNode) throws IllegalArgumentException {
        if (hasNodeStarting(newNode, parentNode)) {
            throw new IllegalArgumentException("A parent node must not be cyclically contained within a child node.");
        }
    }

    /**
     * Adds a child node to the specified parent node.
     *
     * @param parentNode the parent node to which the child will be added
     * @param newNode the new node to be added as a child
     */
    public void addChild(EditNodeAbstract parentNode, EditNodeAbstract newNode) {
        checkNewAndParentProps(newNode, parentNode);
        parentNode.addChild(newNode, weightMonitor);

        // Automatische Typzuordnung für den neuen Node
        if (jsonModelDescriptor != null) {
            newNode.tryAssignType(jsonModelDescriptor);
        }

        // ID at birth for PUBLIC types (dependent-models.md §6) - before the subtree enters the linking set
        assignBirthWoodIds(newNode);

        // Wood identities and references of the inserted subtree move into the
        // linking set, so the set always points at the instances in the tree.
        registerWoodLinks(newNode);

        // Notify parser listener about child addition
        notifyChildAdded(parentNode, newNode);
    }

    /**
     * Adds a child node to the specified parent node at a given index.
     *
     * @param parentNode the parent node to which the child will be added
     * @param newNode the new node to be added as a child
     * @param index the index at which the new node should be inserted under the parent node, or -1 to append to the end
     * of the children list
     */
    public void addChild(EditNodeAbstract parentNode, EditNodeAbstract newNode, int index) {
        checkNewAndParentProps(newNode, parentNode);
        parentNode.addChild(newNode, index, weightMonitor);

        // Automatische Typzuordnung für den neuen Node
        if (jsonModelDescriptor != null) {
            newNode.tryAssignType(jsonModelDescriptor);
        }

        // ID at birth for PUBLIC types (dependent-models.md §6) - before the subtree enters the linking set
        assignBirthWoodIds(newNode);

        // Wood identities and references of the inserted subtree move into the
        // linking set, so the set always points at the instances in the tree.
        registerWoodLinks(newNode);

        // Notify parser listener about child addition
        notifyChildAdded(parentNode, newNode);
    }

    /**
     * ID at birth for PUBLIC types (dependent-models.md §6): every object node of a freshly inserted subtree whose
     * resolved type is explicitly PUBLIC and that does not carry a wood id yet gets a fresh one here. Nodes that
     * already have an identity (e.g. a pasted copy) keep it - duplicates are reported by the WoodLinkValidator.
     *
     * @param node the root of the inserted subtree
     */
    private void assignBirthWoodIds(EditNodeAbstract node) {
        walkWoodObjects(node, obj -> {
            final String existing = obj.getObjektId();
            if (existing != null && !existing.isBlank()) {
                return;
            }
            // link stubs carry a linkTarget, not an own identity; external clones (dependent-models.md §11) are
            // never born in this tree - they are linked, not owned
            if (obj.isLinkReference()) {
                return;
            }
            final JsonTypeDescriptor type = obj.getJsonType();
            if (type != null && type.isPublic() && !type.isExternal()) {
                obj.setObjektId(String.valueOf(nextBirthWoodId()));
            }
        });
    }

    /**
     * Next free numeric wood id of this tree: one above the highest numeric identity known to the linking set.
     *
     * @return the next free numeric id, at least 1
     */
    private long nextBirthWoodId() {
        long max = 0;
        final EditLinkingSet set = getLinkingSet();
        if (set != null) {
            for (String key : set.getObjectIdMap().keySet()) {
                final int sep = key.lastIndexOf("::");
                final String raw = sep >= 0 ? key.substring(sep + 2) : key;
                try {
                    max = Math.max(max, Long.parseLong(raw.trim()));
                } catch (NumberFormatException ignored) {
                    // non-numeric identities (e.g. rerolled "r1") do not constrain the numeric range
                }
            }
        }
        return max + 1;
    }

    /**
     * Removes a child node from the specified parent node. This method takes the parent node and the child node to be
     * removed as parameters.
     *
     * @param parentNode the parent node from which the child node should be removed
     * @param child the child node to be removed from the parent node
     * @return true if the child node was successfully removed from the parent node, false otherwise
     */
    public boolean removeChild(EditNodeAbstract parentNode, EditNodeAbstract child) {
        checkParentProps(parentNode);
        boolean removed = parentNode.removeChild(child);

        if (removed) {
            // Delete is a tree operation: identities stay in the linking set (the object may hang in the air while
            // references exist), only the stub pointers of the removed subtree leave the reverse index. An undo
            // re-inserts a copy and registers it again.
            unregisterWoodLinks(child);
        }

        // Notify parser listener about child removal
        if (removed) {
            notifyChildRemoved(parentNode, child);
        }

        return removed;
    }

    /**
     * Removes a node from the tree based on the provided child node. This method takes the child node to be removed as
     * a parameter. It first checks if the child node is null. Then, it retrieves the parent node of the child node. If
     * the parent node is null, it returns false, indicating that the child node cannot be removed because it has no
     * parent. If the parent node is found, it checks if the parent node is part of the tree using the
     * checkParentMembership method. Finally, it removes the child node from its parent and returns true if the child
     * was successfully removed, or false if the child was not found among the parent's children.
     *
     * @param child the child node to be removed from the tree
     * @return true if the child node was successfully removed from the tree, false otherwise
     */
    public boolean removeNode(EditNodeAbstract child) {
        if (child == null) {
            throw new IllegalArgumentException("Child node cannot be null");
        }
        EditNodeAbstract parentNode = child.getParent();
        if (parentNode == null) {
            return false;
        }
        checkMembership(parentNode);
        return removeChild(parentNode, child);
    }

    /**
     * Removes a node from the tree based on the provided node ID.
     *
     * @param nodeId the ID of the node to be removed from the tree
     * @param nodeLeft the left range of the node to search for
     * @param nodeTimes the times range of the node to search for
     * @return the removed node if it was successfully removed from the tree, or null if no node with the specified ID
     * exists in the tree or if the node could not be removed
     */
    public EditNode removeNode(long nodeId, long nodeLeft, long nodeTimes) {
        EditNodeAbstract node = findNodeByIdAndRange(nodeId, nodeLeft, nodeTimes);
        if (node == null) {
            return null;
        }

        if (node == root) {
            throw new IllegalStateException("Cannot remove root node");
        }

        EditNodeAbstract parent = node.getParent();
        if (parent == null) {
            throw new IllegalStateException("Node has no parent");
        }

        boolean removed = parent.removeChild(node);

        return removed ? node : null;
    }

    /**
     * Removes multiple nodes from the tree efficiently. Nodes are removed in reverse order to maintain correct indices.
     *
     * @param entries of the nodes to remove
     */
    public void removeNodes(SimpleEntry[] entries) {
        // Remove in reverse order to maintain correct indices
        for (int i = entries.length - 1; i >= 0; i--) {
            removeNode(entries[i].nodeId, entries[i].leftRange, entries[i].timesRange);
        }
    }

    /**
     * Returns the total number of nodes in the tree. This method performs a traversal of the tree structure to count
     * all nodes, starting from the root node and including all descendant nodes. It uses a stack to keep track of nodes
     * to visit, and increments a counter for each node encountered during the traversal. The final count is returned as
     * the total number of nodes in the tree.
     *
     * @return the total number of nodes in the tree
     */
    public int getNodeCount() {
        if (root == null) {
            return 0;
        }

        int count = 0;
        java.util.ArrayDeque<EditNodeAbstract> stack = new java.util.ArrayDeque<>();
        stack.push(root);

        while (!stack.isEmpty()) {
            EditNodeAbstract node = stack.pop();
            count++;

            for (int i = node.getChildCount() - 1; i >= 0; i--) {
                EditNodeAbstract child = (EditNodeAbstract) node.getChildAt(i);
                if (child != null) {
                    stack.push(child);
                }
            }
        }

        return count;
    }

    /**
     * Clears the tree by removing all nodes. This method iterates through the children of the root node and removes
     * each child node until there are no more children left. It effectively resets the tree to an empty state, leaving
     * only the root node without any descendants.
     */
    public void clear() {
        while (root.getChildCount() > 0) {
            EditNodeAbstract child = (EditNodeAbstract) root.getChildAt(0);
            root.removeChild(child);
        }
    }

    /**
     * Builds a set of reachable node IDs starting from the specified node. This method performs a traversal of the tree
     * structure beginning at the given node and collects the edit IDs of all reachable nodes, including the starting
     * node itself. The collected IDs are added to the provided set, which can be used for various purposes such as
     * tracking visited nodes, performing operations on specific subsets of the tree, or for debugging and analysis of
     * the tree structure.
     *
     * @param node the node to start the traversal from
     * @param reachable the set to which reachable node IDs will be added
     */
    public void buildReachableSet(EditNode node, java.util.Set<Long> reachable) {
        reachable.add(node.getEditId());
        for (int i = 0; i < node.getChildCount(); i++) {
            buildReachableSet(node.getChildAt(i), reachable);
        }
    }

    @Override
    public String toString() {
        return "EditTree[root=" + root + ", nodes=" + getNodeCount() + "]";
    }

    /**
     * Returns the expected EditProviderBox for this tree.
     *
     * @return the expected provider box, or {@code null} if not set.
     */
    public EditProviderBox getExpectedBox() {
        return expectedBox;
    }

    /**
     * Sets the expected EditProviderBox for this tree.
     *
     * @param expectedBox the expected provider box to set.
     */
    public void setExpectedBox(EditProviderBox expectedBox) {
        this.expectedBox = expectedBox;
    }

    /**
     * Returns the linking set for cross-tree reference resolution.
     *
     * @return the linking set, or {@code null} if not set.
     */
    /**
     * Registers the wood identities and link references of a freshly inserted subtree in the linking set. Every
     * command that inserts nodes (add, paste, undo of a delete, move) passes through addChild, so the identity map
     * always points at the instances that live in the tree. Re-registering an identity rebinds it to the new
     * instance - the undo of a delete inserts a deep copy, and the set must follow that copy.
     *
     * @param node the root of the inserted subtree
     */
    private void registerWoodLinks(EditNodeAbstract node) {
        final EditLinkingSet linkingSet = getLinkingSet();
        if (linkingSet == null) {
            return;
        }
        walkWoodObjects(node, obj -> {
            if (obj.getObjektId() != null && !obj.getObjektId().isEmpty()) {
                linkingSet.registerObject(obj);
            }
            if (obj.isLinkReference()) {
                linkingSet.registerLinkReference(obj);
            }
        });
        linkingSet.resolveLinkTargets();
    }

    /**
     * Removes the link reference stubs of a removed subtree from the reverse index. Object identities stay in the
     * linking set - that is the holding space semantics of the delete.
     *
     * @param node the root of the removed subtree
     */
    private void unregisterWoodLinks(EditNodeAbstract node) {
        final EditLinkingSet linkingSet = getLinkingSet();
        if (linkingSet == null) {
            return;
        }
        walkWoodObjects(node, obj -> {
            if (obj.isLinkReference()) {
                linkingSet.removeLinkReference(obj);
            }
        });
    }

    /**
     * Visits every EditNodeObject of the given subtree.
     *
     * @param node the subtree root
     * @param visitor the visitor to call for each object node
     */
    private static void walkWoodObjects(EditNodeAbstract node, java.util.function.Consumer<EditNodeObject> visitor) {
        if (node instanceof EditNodeObject obj) {
            visitor.accept(obj);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof EditNodeAbstract child) {
                walkWoodObjects(child, visitor);
            }
        }
    }

    public EditLinkingSet getLinkingSet() {
        return linkingSet;
    }

    /**
     * Returns the captured {@code _woodProviders} member of the import root - file level metadata the
     * editor preserves verbatim because it has no editable representation (the fix of the provider
     * round trip gap: a save must not strip the bundle wiring of a file).
     *
     * @return the providers member of the imported root, or {@code null} when the file has none.
     */
    public JsonNode getProvidersNode() {
        return providersNode;
    }

    /**
     * Sets the captured {@code _woodProviders} member (the import converter installs the one found
     * in the parsed root; a later reroll of provider synonyms may replace it wholesale).
     *
     * @param providersNode the providers member, or {@code null} to clear.
     */
    public void setProvidersNode(JsonNode providersNode) {
        this.providersNode = providersNode;
    }

    /**
     * Sets the linking set for this tree.
     *
     * @param linkingSet the linking set to set.
     */
    public void setLinkingSet(EditLinkingSet linkingSet) {
        this.linkingSet = linkingSet;
    }

    /**
     * The import state of this tree (gap G1 of docs/concepts/tree-diff.md (jsonCasted) in jsonCasted): the parsed resource this EditTree was
     * created from, retained as the base side of the 3-way merge. The JsonResource root is the layer-1 data held on
     * layer-2 storage per the concept's layer assignment — the import state is part of the status. {@code null} for
     * trees built without an import (then no merge against an external change is possible).
     */
    private JsonResource baseSnapshot;

    /**
     * Sidecar file copy of the origin file (model-editor.md §1.1, P0 "drop the second DOM"):
     * the merge base on disk, re-parsed lazily only when a 3-way merge/diff against the external
     * state actually runs. {@code baseSnapshot} stays the in-memory DOM when it is shared with a
     * parse bundle; plain file imports drop the DOM and live on this sidecar alone.
     */
    private Path baseFile;

    // State model of docs/concepts/json-bundle.md (jsonCasted), edit layer - deliberately separate vocabulary from the parse layer:
    // the working-copy axis CLEAN/EDITED (unsaved changes in memory - the first dirty tracking for editor trees;
    // STALE of the parse layer means an outdated cached parse, never this) and the file-currency axis
    // CURRENT/OUTDATED (the origin file changed externally; the working copy detached from the file state).
    // Hard/soft parse is NOT a lifecycle dimension (it is the editing mode) and node-level EditStatus is per-node
    // parse feedback - neither touches these axes. The dirty state flips on the command funnels, the fingerprint
    // is adopted at import and refreshed on every successful save (making the axes computable on the edit layer
    // alone, without any layer-1 object).
    private ResourceFingerprint importedFingerprint;
    private String originFile;
    private boolean edited;

    /**
     * Derives the origin fingerprint for adoption: the resource's captured load state when it has one (the
     * bundle capture), else a fresh capture from the resource's file (standalone import).
     */
    private static ResourceFingerprint originFingerprintOf(JsonResource resource) {
        if (resource == null) {
            return null;
        }
        if (resource.getFingerprint() != null) {
            return resource.getFingerprint();
        }
        return resource.hasResourceFile()
                ? ResourceFingerprint.of(new File(resource.getResourceFile())) : null;
    }

    /**
     * Adopts the import state as the merge base. Called by the import converter right after creation; a later save
     * must refresh the snapshot to the saved state.
     *
     * @param baseSnapshot the imported resource, not {@code null}.
     */
    public void adoptBaseSnapshot(JsonResource baseSnapshot) {
        this.baseSnapshot = baseSnapshot;
        this.importedFingerprint = originFingerprintOf(baseSnapshot);
        this.originFile = baseSnapshot != null && baseSnapshot.hasResourceFile()
                ? baseSnapshot.getResourceFile() : null;
        this.edited = false;
    }

    /**
     * Returns the retained import state, the base side of the 3-way merge. When only the sidecar
     * exists (plain file import, DOM dropped to keep one copy of the model in heap), the base is
     * re-parsed lazily from the sidecar and cached; the resource then reports the ORIGIN file,
     * not the sidecar.
     *
     * @return the imported resource, or {@code null} when this tree has no import state.
     */
    public JsonResource getBaseSnapshot() {
        if (baseSnapshot == null && baseFile != null && Files.exists(baseFile)) {
            try (FileReader reader = new FileReader(baseFile.toFile())) {
                final JsonResource container = originFile != null
                        ? JsonResource.forFile(originFile) : JsonResource.empty();
                baseSnapshot = de.jare.jsoncasted.io.parserservice.JsonParserService.parse(
                        reader, container, de.jare.debug.JsonDebugLevel.SIMPLE);
            } catch (Exception e) {
                return null; // unreadable sidecar: behave like no base (W2)
            }
        }
        return baseSnapshot;
    }

    /**
     * True when this tree has a merge base at all - in-memory DOM or sidecar on disk. Use this (not
     * {@link #getBaseSnapshot()} != null) for W2/W3 choices, so no lazy parse is triggered by a
     * mere null check.
     *
     * @return true when a base side exists for 3-way analysis.
     */
    public boolean hasBaseSnapshot() {
        return baseSnapshot != null || (baseFile != null && Files.exists(baseFile));
    }

    /**
     * True when the merge base is currently held as an in-memory parse DOM. False for sidecar-based
     * trees (plain file imports, bundle sessions) - their base is re-parsed lazily by
     * {@link #getBaseSnapshot()} only when a merge actually needs it. Never triggers a parse.
     *
     * @return true when an in-memory base DOM is held.
     */
    public boolean hasInMemoryBaseSnapshot() {
        return baseSnapshot != null;
    }

    /**
     * @return the path of the origin file this tree was imported from / saves to, or {@code null}.
     */
    public String getOriginFile() {
        return originFile;
    }

    /**
     * File-based import adoption (model-editor.md §1.1): stores the origin file as sidecar
     * copy and drops the parsed DOM - the tree keeps no second copy of the model in heap. The base
     * is materialized lazily by {@link #getBaseSnapshot()} only when a merge actually needs it.
     *
     * @param origin the origin file
     */
    public void adoptBaseSnapshotFile(File origin) throws java.io.IOException {
        this.originFile = origin != null ? origin.getPath() : null;
        this.importedFingerprint = origin != null ? ResourceFingerprint.of(origin) : null;
        this.baseFile = origin != null ? BaseSnapshotFiles.storeCopy(origin, origin) : null;
        this.baseSnapshot = null;
        this.edited = false;
    }

    /**
     * File-based refresh after a save: the just-written file is copied to the sidecar - no re-parse
     * of the saved file. The DOM ref is dropped (the sidecar is the base now).
     *
     * @param saved the file that was just written
     */
    public void adoptSavedBaseFile(File saved) throws java.io.IOException {
        if (saved != null) {
            this.originFile = saved.getPath();
            this.importedFingerprint = ResourceFingerprint.of(saved);
            this.baseFile = BaseSnapshotFiles.storeCopy(saved, saved);
        }
        this.baseSnapshot = null;
        this.edited = false;
    }

    /**
     * Releases the base sidecar reference (tab close / tree close); when the last reference on the
     * sidecar goes, the file is deleted. The in-memory DOM ref is dropped too.
     */
    public void releaseBaseSnapshot() {
        BaseSnapshotFiles.release(baseFile);
        baseFile = null;
        baseSnapshot = null;
    }

    /**
     * Refreshes the import state after a save (R4 of docs/concepts/tree-diff.md (jsonCasted) in jsonCasted): the saved file is the new
     * merge base, so the next 3-way analysis runs against what is on disk. Cast provenance is deliberately not
     * touched — the writer persists {@code _class} only for detached {@code _woodDefinitions} rows, not for tree
     * objects, so tree casts stay what they are (inferred stays inferred, content stays content). The save also
     * refreshes the currency fingerprint and sets the working copy back to CLEAN - the successful save IS the new
     * clean state.
     *
     * @param savedResource the parse of the saved file, not {@code null}.
     */
    public void adoptSavedBase(JsonResource savedResource) {
        this.baseSnapshot = savedResource;
        this.importedFingerprint = originFingerprintOf(savedResource);
        this.originFile = savedResource != null && savedResource.hasResourceFile()
                ? savedResource.getResourceFile() : originFile;
        this.edited = false;
    }

    /**
     * Working-copy axis (concept docs/concepts/json-bundle.md (jsonCasted), edit layer): true when unsaved user changes are in memory.
     * Conservative direction: any executed, undone or redone command after the last save counts until the next
     * save or an explicit {@link #markClean()} - a false EDITED never loses work, a false CLEAN would.
     *
     * @return true when the tree carries changes the file does not have.
     */
    public boolean isEdited() {
        return edited;
    }

    /**
     * Flags the working copy as EDITED - called by the command funnels (execute, undo, redo) of every mutating
     * command. DISALLOWED and skipped commands never flag.
     */
    public void markEdited() {
        this.edited = true;
    }

    /**
     * Declares the working copy CLEAN without a save - the manual counterpart of {@link #adoptSavedBase}, for
     * tree exchanges that persist through other rails.
     */
    public void markClean() {
        this.edited = false;
    }

    /**
     * File-currency axis (concept docs/concepts/json-bundle.md (jsonCasted), edit layer): true when the origin file changed externally
     * since the import/save - the working copy is detached from the file state (OUTDATED, never called STALE -
     * that word belongs to the parse layer). Trees without origin file (in-memory, string imports) cannot
     * detach: they stay CURRENT. A vanished origin file counts as OUTDATED - the save guard must not blindly
     * overwrite then.
     *
     * @return true when the file deviates from the adopted import state.
     */
    public boolean isOutdated() {
        if (importedFingerprint == null || originFile == null) {
            return false;
        }
        final ResourceFingerprint current = ResourceFingerprint.of(new File(originFile));
        return current == null || importedFingerprint.differsFrom(current);
    }

    /**
     * The opposite of {@link #isOutdated()}: the file on disk is unchanged since import/save.
     *
     * @return true when the working copy still maps its file.
     */
    public boolean isCurrent() {
        return !isOutdated();
    }

    /**
     * Returns the JsonModelDescriptor for this tree.
     *
     * @return the model descriptor, or {@code null} if not set.
     */
    public JsonModelDescriptor getJsonModelDescriptor() {
        return jsonModelDescriptor;
    }

    /**
     * Returns the root type descriptor for this tree, if set. Used by the parser to assign a type to the root node when
     * its name does not match any type in the model.
     *
     * @return the root type descriptor, or {@code null} if not set.
     */
    public JsonTypeDescriptor getRootType() {
        return rootType;
    }

    /**
     * Sets the root type descriptor for this tree. This allows the parser to assign a type to the root node without
     * hardcoding a specific type name. The caller should obtain the root type from the model definition (e.g.,
     * JsonItemDefinition.getRootClass()).
     *
     * @param rootType the root type descriptor to set, or {@code null} to clear.
     */
    public void setRootType(JsonTypeDescriptor rootType) {
        this.rootType = rootType;
    }

    void setDescriptionFilePath(String descriptionFilePath) {
        this.descriptionFilePath = descriptionFilePath;
    }

    public String getDescriptionFilePath() {
        return descriptionFilePath;
    }

    /**
     * Returns the model load error of this tree (referenced model description could not be
     * loaded), or {@code null} when the model loaded fine or none was referenced.
     *
     * @return the model error message, or null
     */
    public String getModelError() {
        return modelError;
    }

    public void setModelError(String modelError) {
        this.modelError = modelError;
    }

    /**
     * Returns the provider synonym this tree is loaded under. The main resource carries no provider alias of its own
     * and defaults to {@code this}.
     *
     * @return the provider synonym
     */
    public String getProviderName() {
        return providerName;
    }

    /**
     * Sets the provider synonym this tree is displayed under.
     *
     * @param providerName the provider synonym to set
     */
    public void setProviderName(String providerName) {
        this.providerName = providerName;
    }

    /**
     * Returns the current parse mode of this tree.
     *
     * @return the parse mode, never {@code null}
     */
    public ParseMode getParseMode() {
        return parseMode;
    }

    /**
     * Sets the parse mode of this tree. WITHOUT_SEMANTICS stops the background parser and discards the parse queue.
     * SOFT_PARSE starts the background parser and re-parses the whole tree. HARD_PARSE is only accepted when every node
     * has the edit status OKAY; it drains the remaining parse queue synchronously and stops the background threads,
     * because every following change is parsed synchronously by {@link #parseNow(EditNodeAbstract)}.
     *
     * @param newMode the parse mode to set, {@code null} is ignored
     * @return true if the mode was applied, false if HARD_PARSE was rejected because the tree still contains parse
     * problems
     */
    public boolean setParseMode(ParseMode newMode) {
        if (newMode == null || newMode == parseMode) {
            return true;
        }
        if (newMode == ParseMode.HARD_PARSE && findFirstNotOkay(getRoot()) != null) {
            return false;
        }
        this.parseMode = newMode;
        switch (newMode) {
            case WITHOUT_SEMANTICS -> {
                stopParserService();
                parseQueue.clear();
                pendingNodes.clear();
            }
            case SOFT_PARSE -> {
                if (jsonModelDescriptor != null) {
                    startParserService();
                    triggerFullReparse();
                }
            }
            case HARD_PARSE -> {
                if (jsonModelDescriptor != null) {
                    ensureParserService();
                    drainParseQueue();
                    stopParserService();
                }
            }
            default -> {
                // No further action
            }
        }
        return true;
    }

    /**
     * Parses the given node and all nodes queued by the parse cascade synchronously on the calling thread. Used in
     * HARD_PARSE mode so that every change is verified before the mutating call returns.
     *
     * @param node the node to parse, may be {@code null}
     */
    private void parseNow(EditNodeAbstract node) {
        if (parseMode != ParseMode.HARD_PARSE || node == null) {
            return;
        }
        ensureParserService();
        parserService.parseNodeSafely(node);
        drainParseQueue();
    }

    /**
     * Parses a detached subtree synchronously against this tree (hard parse dry run): the caller has wired the
     * parent and tree references of the detached root and its subtree, the parse runs like any hard parse but
     * without tree membership - nothing is docked, no notification fires, the tree itself stays untouched.
     *
     * @param detachedRoot the root of the detached subtree to parse
     */
    void parseDetached(EditNodeAbstract detachedRoot) {
        if (detachedRoot == null) {
            return;
        }
        ensureParserService();
        // Pre-order walk of the whole clone: parents first, so the children
        // resolve against the settled parent type. Nodes the propagation
        // skips (explicit casts) get their parse here too.
        parseDetachedSubtree(detachedRoot);
        drainParseQueue();
    }

    private void parseDetachedSubtree(EditNodeAbstract node) {
        parserService.parseNodeSafely(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            if (node.getChildAt(i) instanceof EditNodeAbstract child) {
                parseDetachedSubtree(child);
            }
        }
    }

    /**
     * Processes the parse queue synchronously until it is empty. Cascades (nodes re-queued during parsing) are handled
     * by the loop; the hash-based skip in the parser bounds the number of passes.
     */
    private void drainParseQueue() {
        EditNodeAbstract queued;
        while ((queued = parseQueue.poll()) != null) {
            parserService.parseNodeSafely(queued);
        }
        pendingNodes.clear();
    }

    /**
     * Creates the parser service instance without starting its background threads, so parseNodeSafely can be used for
     * synchronous parsing.
     */
    private void ensureParserService() {
        if (parserService == null) {
            parserService = new TypeParserService(this);
        }
    }

    /**
     * Returns the first node whose edit status is not OKAY.
     *
     * @param node the node to check together with its children
     * @return the first offending node, or {@code null} if none
     */
    private EditNodeAbstract findFirstNotOkay(EditNodeAbstract node) {
        if (node == null) {
            return null;
        }
        if (node.getEditStatus() != EditStatus.OKAY) {
            return node;
        }
        for (EditNode child : node.getChildren()) {
            if (child instanceof EditNodeAbstract absChild) {
                EditNodeAbstract offender = findFirstNotOkay(absChild);
                if (offender != null) {
                    return offender;
                }
            }
        }
        return null;
    }

    /**
     * Sets the JsonModelDescriptor for this tree. In SOFT_PARSE mode the background parser is started and the whole
     * tree is queued for parsing; in HARD_PARSE mode the tree is parsed synchronously; in WITHOUT_SEMANTICS mode
     * nothing happens.
     *
     * @param jsonModelDescriptor the model descriptor to set.
     */
    public void setJsonModelDescriptor(JsonModelDescriptor jsonModelDescriptor) {
        this.jsonModelDescriptor = jsonModelDescriptor;
        if (jsonModelDescriptor == null) {
            // No model: the parser sleeps (like WITHOUT_SEMANTICS) - no
            // service is started and nothing is queued.
            stopParserService();
            parseQueue.clear();
            pendingNodes.clear();
            return;
        }

        switch (parseMode) {
            case SOFT_PARSE -> {
                // Starte den Parser-Service automatisch, wenn ein Modell gesetzt wird
                startParserService();

                // Füge alle Knoten zur Parse-Queue hinzu, um das asynchrone Parsen zu starten.
                // Die frühere synchrone Zuordnung via assignTypesFromModel() wurde entfernt,
                // da sie doppelt mit dem asynchronen Parser ausgeführt wurde.
                if (parserService != null && parserService.isRunning()) {
                    // Markiere alle Knoten als EDITED, damit sie geparst werden
                    markAllNodesAsEdited(getRoot());
                    // Alle Knoten zur Queue hinzufügen, nicht nur Root
                    queueAllNodesForParsing(getRoot());
                }
            }
            case HARD_PARSE -> {
                // Synchron: alle Knoten sofort verarbeiten
                ensureParserService();
                markAllNodesAsEdited(getRoot());
                queueAllNodesForParsing(getRoot());
                drainParseQueue();
            }
            case WITHOUT_SEMANTICS -> {
                // Parser schläft; nichts zu tun
            }
            default -> {
                // No further action
            }
        }
    }

    /**
     * Startet den TypeParserService für diesen Baum, falls noch nicht gestartet. Erstellt einen neuen Service, wenn
     * keiner existiert.
     */
    public void startParserService() {
        if (parserService == null) {
            parserService = new TypeParserService(this);
        }
        if (!parserService.isRunning()) {
            parserService.start();
        }
    }

    /**
     * Stoppt den TypeParserService für diesen Baum.
     */
    public void stopParserService() {
        if (parserService != null && parserService.isRunning()) {
            parserService.stop();
        }
    }

    /**
     * Markiert alle Knoten im Baum als EDITED, um ein vollständiges Reparsing zu erzwingen.
     *
     * @param node der Startknoten
     */
    private void markAllNodesAsEdited(EditNodeAbstract node) {
        if (node != null) {
            node.setParseState(ParseState.EDITED);
            node.setLastParsedHash(0);
            for (int i = 0; i < node.getChildCount(); i++) {
                EditNode child = node.getChildAt(i);
                if (child instanceof EditNodeAbstract) {
                    markAllNodesAsEdited((EditNodeAbstract) child);
                }
            }
        }
    }

    /**
     * Adds all nodes in the subtree rooted at the given node to the parse queue. Unlike only queuing the root, this
     * ensures every node is processed, not just the root whose children would otherwise stay in EDITED state.
     *
     * @param node the starting node (normally root)
     */
    private void queueAllNodesForParsing(EditNodeAbstract node) {
        if (node != null) {
            addToParseQueue(node);
            for (int i = 0; i < node.getChildCount(); i++) {
                EditNode child = node.getChildAt(i);
                if (child instanceof EditNodeAbstract) {
                    queueAllNodesForParsing((EditNodeAbstract) child);
                }
            }
        }
    }

    // ========== On-the-Fly Parsing Methods ==========
    /**
     * Returns the TypeParserService for this tree.
     *
     * @return the parser service, or {@code null} if not initialized
     */
    public TypeParserService getParserService() {
        return parserService;
    }

    /**
     * Sets the TypeParserService for this tree. The service is responsible for on-the-fly type parsing of nodes.
     * Automatically starts the service if it's not null and not already running.
     *
     * @param parserService the parser service to set
     */
    public void setParserService(TypeParserService parserService) {
        // Stoppen des aktuellen Services, falls vorhanden
        if (this.parserService != null && this.parserService.isRunning()) {
            this.parserService.stop();
        }
        this.parserService = parserService;
        // Automatisch starten, wenn ein neuer Service gesetzt wird
        if (parserService != null && jsonModelDescriptor != null) {
            parserService.start();
        }
    }

    /**
     * Returns the TypeParserListener for this tree.
     *
     * @return the parser listener, or {@code null} if not set
     */
    public TypeParserListener getParserListener() {
        return parserListener;
    }

    /**
     * Sets the TypeParserListener for this tree. The listener receives notifications about node changes that require
     * re-parsing.
     *
     * @param parserListener the parser listener to set
     */
    public void setParserListener(TypeParserListener parserListener) {
        this.parserListener = parserListener;
    }

    /**
     * Notifies the parser listener that a node's name has changed.
     *
     * @param node the node whose name was changed
     * @param oldName the previous name (may be null)
     * @param newName the new name
     */
    public void notifyNodeNameChanged(EditNodeAbstract node, String oldName, String newName) {
        if (parserAsleep()) {
            return;
        }
        if (parseMode == ParseMode.HARD_PARSE) {
            parseNow(node);
            return;
        }
        if (parserListener != null) {
            parserListener.onNodeNameChanged(node, oldName, newName);
        }
    }

    /**
     * Notifies the parser listener that a node's value has changed.
     *
     * @param node the node whose value was changed
     * @param oldValue the previous value (may be null)
     * @param newValue the new value (may be null)
     */
    public void notifyNodeValueChanged(EditNodeAbstract node, String oldValue, String newValue) {
        if (parserAsleep()) {
            return;
        }
        if (parseMode == ParseMode.HARD_PARSE) {
            parseNow(node);
            return;
        }
        if (parserListener != null) {
            parserListener.onNodeValueChanged(node, oldValue, newValue);
        }
    }

    /**
     * Notifies the parser listener that a child has been added.
     *
     * @param parent the parent node to which the child was added
     * @param child the child node that was added
     */
    public void notifyChildAdded(EditNodeAbstract parent, EditNodeAbstract child) {
        if (parserAsleep()) {
            return;
        }
        // A child under a property with a resolved field receives the
        // declared element type immediately, so the parse pass triggered
        // below confirms it instead of seeing an anonymous placeholder.
        if (parent instanceof EditNodeProperty) {
            propagateElementTypeToChildren((EditNodeProperty) parent);
        }
        // Note: the composite target of an annotation is structural (derived
        // from its parent), so a new field needs no orphan re-bind pass here.
        if (parseMode == ParseMode.HARD_PARSE) {
            // TODO hard parse: the automatic tryAssignType in the tree-level
            // add methods resolves the anonymous placeholder "Object" via
            // the model's catch-all type and setCastName() then parses the
            // node immediately (parseNow), so the child is DONE + OKAY with
            // a name-derived cast BEFORE this propagation runs. The
            // confirmed branch then only requeues the mismatching child
            // instead of redirecting it, and the element ends up as an
            // ERROR "does not match" instead of the field's element type.
            // Fix ideas: run the propagation before the auto-typing, or let
            // the auto-typing skip anonymous placeholder nodes under
            // field-carrying properties. Parked for now - SOFT_PARSE is the
            // supported mode for element typing.
            parseNow(parent);
            parseNow(child);
            return;
        }
        if (parserListener != null) {
            parserListener.onChildAdded(parent, child);
        }
    }

    /**
     * Notifies the parser listener that a child has been removed.
     *
     * @param parent the parent node from which the child was removed
     * @param child the child node that was removed
     */
    public void notifyChildRemoved(EditNodeAbstract parent, EditNodeAbstract child) {
        if (parserAsleep()) {
            return;
        }
        if (parseMode == ParseMode.HARD_PARSE) {
            parseNow(parent);
            return;
        }
        if (parserListener != null) {
            parserListener.onChildRemoved(parent, child);
        }
    }

    /**
     * Notifies the parser listener that a node's type descriptor has changed.
     *
     * @param node the node whose type descriptor was changed
     */
    public void notifyTypeDescriptorChanged(EditNodeAbstract node) {
        if (parserAsleep()) {
            return;
        }
        if (parseMode == ParseMode.HARD_PARSE) {
            parseNow(node);
            return;
        }
        if (parserListener != null) {
            parserListener.onTypeDescriptorChanged(node);
        }
    }

    /**
     * Hands the element type declared by the given property's field descriptor to the property's object children. Runs
     * at the field event ({@link EditNodeProperty#setJsonField}) and whenever a child is added under a field-carrying
     * property, so collection elements carry their type immediately instead of waiting for the next parse generation.
     * Map entries carry no field: there the value type comes from the mapping of the parent map type
     * ({@code mappingAllFields}).
     * <p>
     * State-aware rules: children without a confirmed parse result and without an explicit cast decision get the
     * element type as an inherited pre-assignment and are queued for the confirming pass. Children confirmed as DONE +
     * OKAY stay untouched while their type fits the expected element type ({@code contains}, including implementors, or
     * {@code containsSuper} for subtypes); a confirmed child with a non-fitting type is queued - an inherited cast is
     * redirected to the new element type, an explicit cast (user input, {@code _class}) keeps its decision and the
     * parser reports the mismatch. Children with an explicit cast decision are never overwritten. In WITHOUT_SEMANTICS
     * mode nothing happens - the parser sleeps.
     * </p>
     *
     * @param property the property whose children receive the element type
     */
    void propagateElementTypeToChildren(EditNodeProperty property) {
        if (parserAsleep() || property == null) {
            return;
        }
        if (jsonModelDescriptor == null) {
            return;
        }

        // An annotation property ({@code @name}) is implicitly an array of
        // strings: its rows adopt the String element type. Annotations
        // anchored under a field node are no collection elements of that
        // field (annotation concept, decision 6).
        if (property instanceof EditNodeAnnotation) {
            final JsonTypeDescriptor stringType = jsonModelDescriptor.getType("String");
            if (stringType != null) {
                handElementTypeToChildren(property, stringType);
            }
            return;
        }

        JsonTypeDescriptor expected = null;
        boolean collection = false;
        final JsonFieldDescriptor field = property.getJsonField();
        if (field != null) {
            expected = jsonModelDescriptor.getType(field.getTypeName());
            collection = field.getCollectionType() != JsonCollectionType.NONE;
        } else if (property.getParent() instanceof EditNodeObject mapObject
                && mapObject.getJsonType() != null
                && mapObject.getJsonType().getMappingAllFields() != null) {
            // Map entry without a JsonField: the value semantics come from
            // the mapping of the parent map type (value type plus optional
            // collection type), so elements under map keys adopt the mapped
            // value type.
            final JsonFieldTypeNote mapping = mapObject.getJsonType().getMappingAllFields();
            expected = jsonModelDescriptor.getType(mapping.getTypeName());
            collection = mapping.getCollectionType() != JsonCollectionType.NONE;
        }
        if (expected == null) {
            return;
        }
        // Object children under a primitive single field are not the tree
        // converter's doing - no propagation there.
        if (!collection && expected.isPrimitive()) {
            return;
        }
        handElementTypeToChildren(property, expected);
    }

    /**
     * Hands the given element type to the object children of the property, applying the state-aware rules described in
     * {@link #propagateElementTypeToChildren(EditNodeProperty)}: unconfirmed children without an explicit cast decision
     * get the element type as an inherited pre-assignment and are queued for the confirming pass, confirmed children
     * stay untouched while their type fits, and confirmed children with a non-fitting type are queued again.
     *
     * @param property the property whose children receive the element type
     * @param expected the expected element type
     */
    private void handElementTypeToChildren(EditNodeProperty property, JsonTypeDescriptor expected) {
        for (int i = 0; i < property.getChildCount(); i++) {
            if (!(property.getChildAt(i) instanceof EditNodeObject)) {
                continue;
            }
            final EditNodeObject child = (EditNodeObject) property.getChildAt(i);
            final JsonTypeDescriptor current = child.getJsonType();
            if (child.getParseState() == ParseState.DONE
                    && child.getEditStatus() == EditStatus.OKAY) {
                // Confirmed decision: untouched when it still fits.
                if (current != null && (expected.contains(current)
                        || current.containsSuper(expected))) {
                    continue;
                }
                if (child.isCastInherited()) {
                    child.setInheritedCast(expected);
                }
                markForReparse(child);
                continue;
            }
            if (child.hasExplicitCastDecision()) {
                continue;
            }
            if (child.isCastInherited() && current == expected) {
                continue; // already pre-assigned and queued
            }
            child.setInheritedCast(expected);
            markForReparse(child);
        }
    }

    /**
     * The parser sleeps without a model, exactly like in WITHOUT_SEMANTICS mode: a tree without a loaded descriptor has
     * nothing to check against, so no node is queued and no parse pass runs. Loading a descriptor (or switching the
     * mode with a present descriptor) wakes it up again.
     *
     * @return true when the parser has nothing to work with and must stay quiet
     */
    private boolean parserAsleep() {
        return parseMode == ParseMode.WITHOUT_SEMANTICS || jsonModelDescriptor == null;
    }

    /**
     * Marks the given node as EDITED ("zu pruefen") and queues it for the next parse pass. In HARD_PARSE mode the queue
     * is drained synchronously so the caller returns with the verified state.
     *
     * @param node the node to queue for re-parsing
     */
    private void markForReparse(EditNodeAbstract node) {
        node.setParseState(ParseState.EDITED);
        addToParseQueue(node);
        if (parseMode == ParseMode.HARD_PARSE) {
            drainParseQueue();
        }
    }

    /**
     * Returns the parse queue for this tree. Contains nodes that are waiting to be parsed.
     *
     * @return the parse queue (thread-safe)
     */
    public ConcurrentLinkedQueue<EditNodeAbstract> getParseQueue() {
        return parseQueue;
    }

    /**
     * Returns the set of pending nodes for deduplication.
     *
     * @return the pending nodes set (thread-safe)
     */
    public Set<EditNodeAbstract> getPendingNodes() {
        return pendingNodes;
    }

    /**
     * Adds a node to the parse queue, ensuring it is always queued even if it was already pending. This fixes a race
     * condition where the UI-thread re-queues a node that the parser is currently processing: the node is first removed
     * from the pending set and then re-added, so the parser's subsequent removeFromPending call does not lose the
     * re-queue.
     *
     * @param node the node to add to the parse queue
     */
    public void addToParseQueue(EditNodeAbstract node) {
        if (node == null) {
            return;
        }
        // Remove first, then re-add to guarantee the node is queued
        // even if it was already pending.
        pendingNodes.remove(node);
        pendingNodes.add(node);
        parseQueue.add(node);
        // Signal the queue processor that a node is available
        parseQueueSignal.release();
        // Update parse state to PENDING
        node.setParseState(ParseState.PENDING);
    }

    /**
     * Removes a node from the pending set. Does NOT remove from the parse queue: if the node was re-queued by
     * addToParseQueue while the parser was processing it, the re-queued entry must survive so the parser picks it up
     * again.
     *
     * @param node the node to remove
     */
    public void removeFromPending(EditNodeAbstract node) {
        if (node != null) {
            pendingNodes.remove(node);
        }
    }

    /**
     * Waits for the signal that a node was added to the parse queue, at most 500 milliseconds. Lets the queue processor
     * idle without busy waiting and keeps it reactive for shutdown.
     *
     * @throws InterruptedException if the wait is interrupted
     */
    public void awaitParseSignal() throws InterruptedException {
        parseQueueSignal.tryAcquire(500, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /**
     * Weist Typen aus dem Modell allen Nodes im Baum zu. Iteriert durch den gesamten Baum (DFS) und ruft
     * tryAssignType() auf jedem Node auf.
     */
    public void assignTypesFromModel() {
        if (jsonModelDescriptor != null) {
            assignTypesRecursive(getRoot(), jsonModelDescriptor);
        }
    }

    /**
     * Rekursive Hilfsmethode zur Typzuordnung für den gesamten Baum.
     *
     * @param node Der aktuelle Node
     * @param descriptor Der JsonModelDescriptor
     */
    private void assignTypesRecursive(EditNodeAbstract node, JsonModelDescriptor descriptor) {
        node.tryAssignType(descriptor);
        for (int i = 0; i < node.getChildCount(); i++) {
            EditNode child = node.getChildAt(i);
            if (child instanceof EditNodeAbstract) {
                assignTypesRecursive((EditNodeAbstract) child, descriptor);
            }
        }
    }

    /**
     * Weist Typen für einen einzelnen Node und seine Kinder zu.
     *
     * @param node Der Node, für den die Typzuordnung durchgeführt werden soll
     */
    public void assignTypesForNode(EditNodeAbstract node) {
        if (jsonModelDescriptor != null && node != null) {
            node.tryAssignType(jsonModelDescriptor);
            // Auch alle Kinder neu zuordnen, da sich möglicherweise deren Kontext geändert hat
            for (int i = 0; i < node.getChildCount(); i++) {
                EditNode child = node.getChildAt(i);
                if (child instanceof EditNodeAbstract) {
                    assignTypesRecursive((EditNodeAbstract) child, jsonModelDescriptor);
                }
            }
        }
    }

    /**
     * Performs range relabeling on the specified node and its descendants. This method ensures that the node and all
     * its descendants have valid range labels based on their position in the tree.
     *
     * @param node the node to perform range relabeling on
     */
    public void rangeRelabeling(EditNodeAbstract node) {
        checkMembership(node);
        node.rangeRelabeling(weightMonitor);
    }

    // ========== On-the-Fly Parser Lifecycle Methods ==========
    /**
     * Triggers a full re-parse of the entire tree. Marks all nodes as EDITED and adds all nodes to the parse queue.
     * This is useful when you want to force a complete re-evaluation of types.
     */
    public void triggerFullReparse() {
        if (parserService != null && parserService.isRunning()) {
            markAllNodesAsEdited(getRoot());
            queueAllNodesForParsing(getRoot());
        }
    }

    /**
     * Closes this EditTree and releases resources. Stops the parser service and cleans up. Should be called when the
     * tree is no longer needed.
     */
    public void close() {
        stopParserService();
        // Clear references to allow garbage collection
        if (parserService != null) {
            parserService.stop();
            parserService = null;
        }
        parserListener = null;
        parseQueue.clear();
        pendingNodes.clear();
        releaseBaseSnapshot();
    }

    /**
     * Returns whether the parser service is currently running.
     *
     * @return true if the parser service is running, false otherwise
     */
    public boolean isParserRunning() {
        return parserService != null && parserService.isRunning();
    }
    private JsonNode woodScriptNode;

    public JsonNode getWoodScriptNode() {
        return woodScriptNode;
    }

    public void setWoodScriptNode(JsonNode woodScriptNode) {
        this.woodScriptNode = woodScriptNode;
    }

}
