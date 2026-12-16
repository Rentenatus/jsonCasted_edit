/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available
 * under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.io.JsonParseException;
import de.jare.jsoncasted.io.convertservice.WoodElementResolver;
import de.jare.jsoncasted.lang.JsonBundle;
import de.jare.jsoncasted.lang.JsonResource;
import de.jare.jsoncasted.lang.JsonTerms;
import de.jare.jsoncasted.project.BundleResolver;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The session clamp of docs/concepts/JSON_BUNDLE.md (jsonCasted) (docs/working/PLAN_JsonBundle.md (jsonCasted) phase 3): the edit layer's registry
 * {@code {canonical path, synonym} -> EditTree}, exactly parallel to the parse layer. One {@link JsonBundle}
 * load provides the resource graph; every {@link JsonResource} is converted exactly ONCE into an
 * {@link EditTree} - B then exists as a single EditTree shared by the A and E tabs, the session-side twin of
 * the parse layer's {@code B == B'}.
 *
 * <p>
 * Two clamps, two truths (concept): the {@code JsonBundle} owned the file truth during open (fingerprints,
 * reload, consumption); after conversion this class keeps only the rescued facts (sorted synonyms, the
 * dependents graph, per-tree sidecar bases) and runs on the edit layer alone - the parse DOM is dropped
 * (CONCEPT_ModelEditor.md §5, "bundle sessions drop layer 1"). The session truth lives on the
 * {@link EditTree} itself (CLEAN/EDITED, CURRENT/OUTDATED) - the bundle only aggregates.
 * </p>
 *
 * @author Janusch Rentenatus
 */
public final class EditBundle {

    // Layer-1 facts rescued at open time (CONCEPT_ModelEditor.md §5, "bundle sessions drop layer 1"):
    // after the constructor the parse bundle is closed and garbage - the session runs on the edit layer
    // alone (sidecar base per tree, captured synonym order and dependents graph).
    private final List<String> sortedSynonyms;
    private final List<String> warnings;
    private final Map<String, Set<String>> dependentsBySynonym = new LinkedHashMap<>();
    private final EditTree mainTree;
    private final Map<String, EditTree> treesByPath = new LinkedHashMap<>();
    private final Map<String, EditTree> treesBySynonym = new LinkedHashMap<>();
    private boolean closed;

    /**
     * Opens the editor session of a bundle main file: one parse-layer bundle load, one conversion per
     * resource. The main tree builds on the same rails as a plain file import (description file, descriptor,
     * root type), the sub trees convert without their own descriptor.
     *
     * @param mainFile the bundle's main resource file, not null.
     * @return the open edit bundle.
     * @throws IOException if a file cannot be read.
     * @throws JsonParseException if parsing or an identity rule fails.
     */
    public static EditBundle open(File mainFile) throws IOException, JsonParseException {
        Objects.requireNonNull(mainFile, "mainFile must not be null");
        final JsonBundle parse = JsonBundle.open(mainFile, JsonDebugLevel.SIMPLE);
        try {
            return new EditBundle(parse);
        } catch (IOException | JsonParseException | RuntimeException ex) {
            parse.close();
            throw ex;
        }
    }

    /**
     * Opens the editor session of a bundle main file WITH the descriptor imports wired (concept
     * WoodJsonJack CONCEPT_ProjectImports.md, PLAN_ProjectImports.md phase 2): the parse layer
     * resolves the enclosing bundle's {@code imports} through the given {@link BundleResolver}
     * and wires the imported namespaces; the convert layer then converts every registered
     * resource - the own bundle's files AND the import-wired foreign ones - exactly once into a
     * shared {@link EditTree}, so cross-bundle {@code bundleName::id} links resolve through
     * {@link #resolveLink(String)}. Unresolved imports arrive as warnings (see
     * {@link #getWarnings()}), never as load failures.
     *
     * @param mainFile the bundle's main resource file, not null.
     * @param resolver the project's bundle resolver, not null.
     * @return the open edit bundle.
     * @throws IOException if a file cannot be read.
     * @throws JsonParseException if parsing, an identity rule or a wired Wood ID collision fails.
     */
    public static EditBundle open(File mainFile, BundleResolver resolver) throws IOException, JsonParseException {
        Objects.requireNonNull(mainFile, "mainFile must not be null");
        Objects.requireNonNull(resolver, "resolver must not be null");
        final JsonBundle parse = JsonBundle.open(mainFile, resolver, JsonDebugLevel.SIMPLE);
        try {
            return new EditBundle(parse);
        } catch (IOException | JsonParseException | RuntimeException ex) {
            parse.close();
            throw ex;
        }
    }

    private EditBundle(JsonBundle parseBundle) throws IOException, JsonParseException {
        final String mainSynonym = resolveMainSynonym(parseBundle);
        this.mainTree = convertMain(parseBundle.getMainResource());
        adoptSidecarBase(parseBundle.getMainResource(), mainTree);
        register(mainSynonym, mainTree);
        // rescue the parse-layer warnings too (unresolved imports of the descriptor wiring land
        // here, concept CONCEPT_ProjectImports.md section 6) - then drop layer 1
        this.warnings = new ArrayList<>(parseBundle.getWarnings());
        final List<String> synonyms = new ArrayList<>(parseBundle.getSortedSynonyms());
        // every registered resource converts exactly once - ALL namespaces (the own bundle's
        // files plus the import-wired foreign ones), not only the session default namespace
        for (JsonResource resource : parseBundle.getRegisteredResources()) {
            if (resource == parseBundle.getMainResource()) {
                continue;
            }
            final String synonym = displayNameOf(resource);
            if (treesBySynonym.containsKey(synonym)) {
                continue;
            }
            final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(resource, synonym);
            tree.setProviderName(displayNameOf(resource));
            // a sub resource that IS a model description (e.g. the model of the bundle) is parsed with the
            // meta model, so it opens typed with the editString display templates of the description model
            JsonTreeConverter.adoptMetaDescriptorIfDescription(tree, resource);
            // a sub resource that IS a bundle document (.woodbundle.json) gets the in-memory bundle model
            if (tree.getJsonModelDescriptor() == null) {
                JsonTreeConverter.adoptBundleDescriptorIfBundleFile(tree, resource);
            }
            // a sub resource without its own _woodModel is parsed with the bundle's model (the
            // main's descriptor), so every sub opens typed like the main
            if (tree.getJsonModelDescriptor() == null) {
                JsonTreeConverter.adoptBundleModelFromMain(tree, mainTree);
            }
            adoptSidecarBase(resource, tree);
            register(synonym, tree);
        }
        // rescue the remaining layer-1 facts, then drop layer 1: no JsonBundle reference is kept
        // (plain list: relabelSynonym renames entries in place; the getter hands out a view)
        this.sortedSynonyms = new ArrayList<>(synonyms);
        final Set<String> allSynonyms = new LinkedHashSet<>(synonyms);
        allSynonyms.add(mainSynonym);
        for (String synonym : allSynonyms) {
            dependentsBySynonym.put(synonym, new LinkedHashSet<>(parseBundle.getDependents(synonym)));
        }
        parseBundle.close();
    }

    /**
     * Puts the tree on the sidecar base (CONCEPT_ModelEditor.md §1.1): the origin file is copied to
     * {@code .wood/tmp/base} and the in-memory parse DOM is dropped, so a bundle session keeps exactly
     * one copy of each model in heap. The base is re-parsed lazily only for a real 3-way merge.
     *
     * @param resource the parse resource the tree was converted from (alive during construction only)
     * @param tree the converted edit tree
     */
    private static void adoptSidecarBase(JsonResource resource, EditTree tree) throws IOException {
        if (resource != null && resource.hasResourceFile()) {
            tree.adoptBaseSnapshotFile(new File(resource.getResourceFile()));
        }
    }

    /**
     * The main conversion on the plain import rails - the bundle's main tree behaves exactly like a
     * fromJsonFile import (description file and descriptor included), only that the parse comes from the
     * bundle's shared instance.
     */
    private static EditTree convertMain(JsonResource mainResource) throws IOException, JsonParseException {
        final String rootName = displayNameOf(mainResource);
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(mainResource, rootName);
        tree.setProviderName(rootName);
        final String descriptionFilePath = WoodElementResolver.extractDescriptionFilePath(mainResource);
        File descriptionFile = null;
        if (mainResource.hasResourceFile()) {
            descriptionFile = WoodElementResolver.findDescriptionFile(
                    descriptionFilePath, new File(mainResource.getResourceFile()));
        }
        final EditTree loaded = JsonTreeConverter.loadDescrAndConvertRessourceToEditTree(
                tree, descriptionFilePath, descriptionFile);
        // the bundle's main file may itself be the model (a description): then no _woodModel is needed -
        // the bundle knows it, and the meta model is adopted by content (root carries describedTypes)
        if (loaded.getJsonModelDescriptor() == null) {
            JsonTreeConverter.adoptMetaDescriptorIfDescription(loaded, mainResource);
        }
        // the bundle's main file may itself be the bundle document (.woodbundle.json, e.g. opened via
        // "Open bundle document"): then the in-memory bundle model of WoodProjectDefinition is adopted
        if (loaded.getJsonModelDescriptor() == null) {
            JsonTreeConverter.adoptBundleDescriptorIfBundleFile(loaded, mainResource);
        }
        // a file opened directly from inside a bundle folder (e.g. a sub file picked in the
        // project view) without its own _woodModel gets the bundle's model, so even a sub opened
        // as the session main is parsed with semantics instead of "without semantics"
        if (loaded.getJsonModelDescriptor() == null && mainResource.hasResourceFile()) {
            JsonTreeConverter.adoptBundleModelOfEnclosingBundle(
                    loaded, new File(mainResource.getResourceFile()));
        }
        return loaded;
    }

    /**
     * The display name of a resource: its provider synonym, or {@code this} for the main resource (the same
     * normalization the plain file import uses).
     */
    private static String displayNameOf(JsonResource resource) {
        final String providerName = resource.getProviderName();
        if (providerName == null || providerName.isBlank()
                || JsonTerms.SELF_SYNONYM.equals(providerName)) {
            return JsonTerms.THIS_SYNONYM;
        }
        return providerName;
    }

    private String resolveMainSynonym(JsonBundle parseBundle) {
        final String providerName = parseBundle.getMainResource().getProviderName();
        return providerName != null ? providerName : JsonTerms.SELF_SYNONYM;
    }

    private void register(String synonym, EditTree tree) {
        treesBySynonym.put(synonym, tree);
        final String originFile = tree.getOriginFile();
        if (originFile != null) {
            treesByPath.put(canonicalOf(originFile), tree);
        }
    }

    /**
     * Renames the session registration of a tree (the reroll of provider synonyms, concept
     * CONCEPT_ProjectView.md section 7.1): the tree answers to the new synonym from now on; the
     * path registration stays (the file did not move). Called only from the reroll transaction.
     *
     * @param oldSynonym the synonym the tree answered to
     * @param newSynonym the rerolled synonym
     */
    public void relabelSynonym(String oldSynonym, String newSynonym) {
        if (oldSynonym == null || oldSynonym.isBlank() || newSynonym == null || newSynonym.isBlank()) {
            return;
        }
        final EditTree tree = treesBySynonym.remove(oldSynonym);
        if (tree != null) {
            treesBySynonym.put(newSynonym, tree);
        }
        // the captured dependents graph follows the relabel (keys and values)
        final Set<String> deps = dependentsBySynonym.remove(oldSynonym);
        if (deps != null) {
            dependentsBySynonym.put(newSynonym, deps);
        }
        for (Set<String> set : dependentsBySynonym.values()) {
            if (set.remove(oldSynonym)) {
                set.add(newSynonym);
            }
        }
        final List<String> relabeled = new ArrayList<>(sortedSynonyms.size());
        for (String s : sortedSynonyms) {
            relabeled.add(s.equals(oldSynonym) ? newSynonym : s);
        }
        sortedSynonyms.clear();
        sortedSynonyms.addAll(relabeled);
    }

    private static String canonicalOf(String filename) {
        try {
            return new File(filename).getCanonicalPath();
        } catch (IOException ex) {
            return new File(filename).getAbsolutePath();
        }
    }

    /**
     * Returns the session's main tree - the tab identity of the bundle main file.
     *
     * @return the main tree, not null while open.
     */
    public EditTree getMainTree() {
        return mainTree;
    }

    /**
     * Returns the warnings rescued from the parse layer at open time - with the resolver open lane
     * these carry the unresolved descriptor imports with their guidance (concept
     * CONCEPT_ProjectImports.md section 6); the legacy lane collects alias/reconciliation warnings.
     *
     * @return unmodifiable warning lines, empty when none.
     */
    public List<String> getWarnings() {
        requireOpen();
        return Collections.unmodifiableList(warnings);
    }

    /**
     * Returns the shared session tree of a provider synonym - the tree every tab of that resource edits.
     *
     * @param synonym the provider synonym, not null.
     * @return the shared EditTree, or null when the bundle holds no such synonym.
     */
    public EditTree findBySynonym(String synonym) {
        requireOpen();
        return treesBySynonym.get(synonym);
    }

    /**
     * Returns the shared session tree of a canonical file path.
     *
     * @param canonicalPath the file's canonical path, not null.
     * @return the shared EditTree, or null when the bundle holds no such file.
     */
    public EditTree findByPath(String canonicalPath) {
        requireOpen();
        return treesByPath.get(canonicalPath);
    }

    /**
     * Returns the synonyms of the session in the provider graph's topological order (dependencies
     * first), captured at open time - the parse bundle is already closed when this is called.
     *
     * @return unmodifiable sorted synonym list, not null.
     * @throws JsonParseException kept for signature compatibility; an open session has no cycle.
     */
    public List<String> getSortedSynonyms() throws JsonParseException {
        requireOpen();
        return Collections.unmodifiableList(sortedSynonyms);
    }

    /**
     * Returns every synonym of the session - all registered provider synonyms in topological order
     * (dependencies first, as captured at open time) plus the main synonym when it is not already
     * among them. Used by the bundle duplicator to list ALL resources, including transitive ones.
     *
     * @return unmodifiable list of all synonyms, not null.
     * @throws JsonParseException kept for signature compatibility; an open session has no cycle.
     */
    public List<String> getAllSynonyms() throws JsonParseException {
        requireOpen();
        final List<String> all = new ArrayList<>(sortedSynonyms);
        final String mainSynonym = mainTree.getProviderName();
        if (mainSynonym != null && !all.contains(mainSynonym)) {
            all.add(mainSynonym);
        }
        return Collections.unmodifiableList(all);
    }

    /**
     * Returns the synonyms that depend on the given synonym (the reverse dependency graph, captured at
     * open time from the parse bundle): who references resources of that namespace. Edit-layer
     * replacement for {@code parseBundle.getDependents(...)}.
     *
     * @param synonym the provider synonym, not null.
     * @return the dependent synonyms, empty when none.
     */
    public Set<String> getDependents(String synonym) {
        requireOpen();
        final Set<String> dependents = dependentsBySynonym.get(synonym);
        return dependents != null ? Collections.unmodifiableSet(dependents) : Collections.emptySet();
    }

    /**
     * Resolves a synonym-qualified wood link across the session trees (concept docs/concepts/JSON_BUNDLE.md (jsonCasted),
     * integration: cross-tab link resolution): the named provider's tree first - {@code dep::5} lives in B's
     * linking set, so the A and E sides resolve into the SHARED B tree - then, as fallback, any tree's set
     * (the local case and names the parse normalization keeps elsewhere). Tree-local resolution
     * ({@link EditLinkingSet#findLinkTarget}) stays untouched; this is the bundle-wide seam on top.
     *
     * @param qualifiedLink the qualified link ({@code synonym::objectId}), not null.
     * @return the linked node of the shared tree, or null when no session tree knows the link.
     */
    public EditNodeAbstract resolveLink(String qualifiedLink) {
        requireOpen();
        Objects.requireNonNull(qualifiedLink, "qualifiedLink must not be null");
        EditNodeAbstract hit = resolveIn(treesBySynonym.get(providerOf(qualifiedLink)), qualifiedLink);
        if (hit != null) {
            return hit;
        }
        for (final EditTree tree : treesBySynonym.values()) {
            hit = resolveIn(tree, qualifiedLink);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    /**
     * One tree, both maps: the resolved link map first (the tree-local case), then the identity map - the
     * cross-provider case the tree-local resolution deliberately leaves open (keys pointing at other providers
     * are a case for the bundle, not the validator).
     */
    private static EditNodeAbstract resolveIn(EditTree tree, String qualifiedLink) {
        if (tree == null || tree.getLinkingSet() == null) {
            return null;
        }
        final EditLinkingSet set = tree.getLinkingSet();
        final EditNodeAbstract resolved = set.findLinkTarget(qualifiedLink);
        return resolved != null ? resolved : set.getUnmodifiableObjectIdMap().get(qualifiedLink);
    }

    private static String providerOf(String qualifiedLink) {
        final int cut = qualifiedLink.indexOf(JsonTerms.COLONCOLON);
        return cut > 0 ? qualifiedLink.substring(0, cut) : null;
    }

    /**
     * Closes the session: releases every held tree (and with them their retained import states).
     */
    public void close() {
        treesByPath.clear();
        treesBySynonym.clear();
        dependentsBySynonym.clear();
        closed = true;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("The edit bundle is closed");
        }
    }
}
