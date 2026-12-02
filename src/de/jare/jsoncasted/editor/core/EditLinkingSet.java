/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import static de.jare.jsoncasted.lang.JsonTerms.COLONCOLON;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Manages object identities and links within an EditTree for cross-referencing.
 *
 * <p>
 * An EditLinkingSet tracks:</p>
 * <ul>
 * <li>Object IDs and their corresponding EditNodeObject nodes</li>
 * <li>Link references and their target EditNodeObject nodes</li>
 * </ul>
 *
 * <p>
 * This is used to resolve cross-references within the EditTree system. Only nodes from the current tree are held.
 * Identities are not bound to object nodes: array properties with the {@code <"id">[...]} notation register here too,
 * so a shared list and its references stay connected. Reference stubs are object nodes.
 * </p>
 *
 * @author Janusch Rentenatus
 */
public final class EditLinkingSet {

    private String providerName;
    private Map<String, EditNodeAbstract> objectIdMap;
    private Map<String, EditNodeAbstract> linkMap;

    /**
     * Reverse index: link target (e.g. "save::123") to the reference stubs pointing at it. Keys are the
     * link target strings exactly as stored on the referencing EditNodeObject instances, so a UI refresh or the
     * validator can resolve all dependents of one object with a single lookup instead of filtering the link map.
     */
    private Map<String, List<EditNodeAbstract>> referencesByTarget;

    /**
     * Link target keys that could not be resolved inside this tree (cross-provider or dangling),
     * carried over from the parse layer's {@code LinkingSet} as plain strings at conversion time -
     * deliberately no node references, so the edit layer never pins the parse DOM.
     */
    private final Set<String> unconnectedLinks = new LinkedHashSet<>();

    /**
     * Constructs an EditLinkingSet for the specified provider.
     *
     * @param providerName the name of the provider this linking set belongs to.
     */
    public EditLinkingSet(String providerName) {
        this.providerName = providerName;
        this.objectIdMap = new LinkedHashMap<>();
        this.linkMap = new LinkedHashMap<>();
        this.referencesByTarget = new LinkedHashMap<>();
    }

    /**
     * Returns the unresolvable link target keys of this tree (plain strings, no node refs).
     *
     * @return unmodifiable set of unconnected link keys, never null.
     */
    public Set<String> getUnconnectedLinks() {
        return Collections.unmodifiableSet(unconnectedLinks);
    }

    /**
     * Adds an unresolvable link target key (e.g. translated from the parse layer's unconnected set).
     *
     * @param link the link target key, ignored when null or empty
     */
    public void addUnconnectedLink(String link) {
        if (link != null && !link.isEmpty()) {
            unconnectedLinks.add(link);
        }
    }

    /**
     * Returns the provider name for this linking set.
     *
     * @return the provider name.
     */
    public String getProviderName() {
        return providerName;
    }

    /**
     * Sets the provider name for this linking set.
     *
     * @param providerName the provider name to set.
     */
    public void setProviderName(String providerName) {
        this.providerName = providerName;
    }

    /**
     * Returns the map of object IDs to their corresponding EditNodeObject
     * nodes.
     *
     * @return the object ID map (may be modified).
     */
    public Map<String, EditNodeAbstract> getObjectIdMap() {
        return objectIdMap;
    }

    /**
     * Sets the object ID map.
     *
     * @param objectIdMap the map to set, or {@code null} to create an empty
     * map.
     */
    public void setObjectIdMap(Map<String, EditNodeAbstract> objectIdMap) {
        this.objectIdMap = objectIdMap != null ? new LinkedHashMap<>(objectIdMap) : new LinkedHashMap<>();
    }

    /**
     * Returns the map of link references to their corresponding EditNodeObject
     * nodes.
     *
     * @return the link map (may be modified).
     */
    public Map<String, EditNodeAbstract> getLinkMap() {
        return linkMap;
    }

    /**
     * Sets the link map.
     *
     * @param linkMap the map to set, or {@code null} to create an empty map.
     */
    public void setLinkMap(Map<String, EditNodeAbstract> linkMap) {
        this.linkMap = linkMap != null ? new LinkedHashMap<>(linkMap) : new LinkedHashMap<>();
    }

    /**
     * Finds an EditNodeObject by its object ID.
     *
     * @param objectId the object ID to search for.
     * @return the corresponding EditNodeObject, or {@code null} if not found.
     * @throws NullPointerException if objectId is null.
     */
    public EditNodeAbstract findObjectById(String objectId) {
        Objects.requireNonNull(objectId, "objectId must not be null");
        return objectIdMap.get(providerName + COLONCOLON + objectId);
    }

    /**
     * Finds an EditNodeObject by its link reference.
     *
     * @param link the link reference to search for.
     * @return the corresponding EditNodeObject, or {@code null} if not found.
     * @throws NullPointerException if link is null.
     */
    public EditNodeAbstract findLinkTarget(String link) {
        Objects.requireNonNull(link, "link must not be null");
        return linkMap.get(link);
    }

    /**
     * Registers an EditNodeObject with its ID in the object ID map.
     *
     * @param editNode the EditNodeObject to register.
     * @throws NullPointerException if editNode is null.
     */
    public void registerObject(EditNodeAbstract editNode) {
        Objects.requireNonNull(editNode, "editNode must not be null");
        String objektId = editNode.getObjektId();
        if (objektId != null && !objektId.isEmpty()) {
            objectIdMap.put(providerName + COLONCOLON + objektId, editNode);
        }
    }

    /**
     * Registers an EditNodeObject as a link target.
     *
     * @param link the link reference.
     * @param editNode the EditNodeObject to register as link target.
     * @throws NullPointerException if link or editNode is null.
     */
    public void registerLink(String link, EditNodeAbstract editNode) {
        Objects.requireNonNull(link, "link must not be null");
        Objects.requireNonNull(editNode, "editNode must not be null");
        linkMap.put(link, editNode);
    }

    /**
     * Removes an EditNodeObject from the object ID map.
     *
     * @param editNode the EditNodeObject to remove.
     * @return true if the node was removed, false otherwise.
     */
    public boolean removeObject(EditNodeAbstract editNode) {
        if (editNode == null) {
            return false;
        }
        String objektId = editNode.getObjektId();
        if (objektId == null || objektId.isEmpty()) {
            return false;
        }
        // Final delete: the target leaves the identity map and its dependents follow - the referencesByTarget entry
        // is removed with it, so a later lookup reports no references anymore. Link map entries pointing at the
        // removed object are cleaned up as well.
        final String qualifiedId = providerName + COLONCOLON + objektId;
        referencesByTarget.remove(qualifiedId);
        linkMap.values().removeIf(target -> target == editNode);
        return objectIdMap.remove(qualifiedId) != null;
    }

    /**
     * Removes a link reference from the link map.
     *
     * @param link the link reference to remove.
     * @return the EditNodeObject that was removed, or null if not found.
     */
    public EditNodeAbstract removeLink(String link) {
        if (link == null) {
            return null;
        }
        return linkMap.remove(link);
    }

    /**
     * Registers an EditNodeObject as a reference stub. The stub's link target is used as the reverse index key.
     *
     * @param reference the reference stub to register, must carry a link target.
     * @return true when the stub was newly added to the reverse index.
     * @throws NullPointerException if reference is null.
     */
    public boolean registerLinkReference(EditNodeObject reference) {
        Objects.requireNonNull(reference, "reference must not be null");
        final String target = reference.getLinkTarget();
        if (target == null || target.isEmpty()) {
            return false;
        }
        final List<EditNodeAbstract> references = referencesByTarget.computeIfAbsent(target, k -> new ArrayList<>());
        if (references.contains(reference)) {
            return false;
        }
        return references.add(reference);
    }

    /**
     * Removes an EditNodeObject from the reverse index.
     *
     * @param reference the reference stub to remove.
     * @return true when the stub was removed.
     */
    public boolean removeLinkReference(EditNodeObject reference) {
        if (reference == null) {
            return false;
        }
        final String target = reference.getLinkTarget();
        if (target == null || target.isEmpty()) {
            return false;
        }
        final List<EditNodeAbstract> references = referencesByTarget.get(target);
        if (references == null) {
            return false;
        }
        final boolean removed = references.remove(reference);
        if (references.isEmpty()) {
            referencesByTarget.remove(target);
        }
        return removed;
    }

    /**
     * Returns all reference stubs pointing at the given link target. The final delete of a target object removes the
     * entry, so an empty result means either no references or the target is gone.
     *
     * @param linkTarget the link target (e.g. "save::123").
     * @return the referencing stubs, never null.
     */
    public List<EditNodeAbstract> getReferencesTo(String linkTarget) {
        if (linkTarget == null) {
            return List.of();
        }
        final List<EditNodeAbstract> references = referencesByTarget.get(linkTarget);
        return references != null ? Collections.unmodifiableList(references) : List.of();
    }

    /**
     * Checks whether any reference stub points at the given link target.
     *
     * @param linkTarget the link target (e.g. "save::123").
     * @return true when at least one reference exists.
     */
    public boolean hasReferencesTo(String linkTarget) {
        if (linkTarget == null) {
            return false;
        }
        final List<EditNodeAbstract> references = referencesByTarget.get(linkTarget);
        return references != null && !references.isEmpty();
    }

    /**
     * Connects each registered reference stub to its target: for every link target key the target object is looked up
     * in the identity map and, when present, registered in the link map so findLinkTarget resolves it. Keys pointing at
     * other providers stay unresolved here - a dangling link is a case for the validator, not for the import.
     *
     * Called after the whole tree is built, because a reference may precede its target in the document order.
     */
    public void resolveLinkTargets() {
        for (Map.Entry<String, List<EditNodeAbstract>> entry : referencesByTarget.entrySet()) {
            final EditNodeAbstract target = objectIdMap.get(entry.getKey());
            if (target != null) {
                linkMap.put(entry.getKey(), target);
            }
        }
    }



    /**
     * Returns an unmodifiable view of the object ID map.
     *
     * @return unmodifiable map of object IDs to EditNodeObject instances.
     */
    public Map<String, EditNodeAbstract> getUnmodifiableObjectIdMap() {
        return Collections.unmodifiableMap(objectIdMap);
    }

    /**
     * Returns an unmodifiable view of the link map.
     *
     * @return unmodifiable map of link references to EditNodeObject instances.
     */
    public Map<String, EditNodeAbstract> getUnmodifiableLinkMap() {
        return Collections.unmodifiableMap(linkMap);
    }

    /**
     * Returns all EditNodeObject instances from the object ID map.
     *
     * @return list of all registered EditNodeObject instances.
     */
    public List<EditNodeAbstract> getAllObjects() {
        return new ArrayList<>(objectIdMap.values());
    }

    /**
     * Returns all EditNodeObject instances from the link map.
     *
     * @return list of all linked EditNodeObject instances.
     */
    public List<EditNodeAbstract> getAllLinkTargets() {
        return new ArrayList<>(linkMap.values());
    }

    /**
     * Checks if this set contains an object with the specified ID.
     *
     * @param objectId the object ID to check.
     * @return true if the object exists, false otherwise.
     */
    public boolean containsObjectId(String objectId) {
        if (objectId == null) {
            return false;
        }
        return objectIdMap.containsKey(providerName + COLONCOLON + objectId);
    }

    /**
     * Checks if this set contains a link with the specified reference.
     *
     * @param link the link reference to check.
     * @return true if the link exists, false otherwise.
     */
    public boolean containsLink(String link) {
        if (link == null) {
            return false;
        }
        return linkMap.containsKey(link);
    }

    /**
     * Clears all registered objects and links.
     */
    public void clear() {
        objectIdMap.clear();
        linkMap.clear();
        referencesByTarget.clear();
    }

    @Override
    public String toString() {
        return "EditLinkingSet{"
                + "providerName='" + providerName + '\''
                + ", objectIdMapSize=" + (objectIdMap != null ? objectIdMap.size() : 0)
                + ", linkMapSize=" + (linkMap != null ? linkMap.size() : 0)
                + ", referencesSize=" + (referencesByTarget != null ? referencesByTarget.size() : 0)
                + '}';
    }
}
