/*
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.io.JsonParseException;
import de.jare.jsoncasted.io.JsonParser;
import de.jare.jsoncasted.io.convertservice.WoodElementResolver;
import de.jare.jsoncasted.io.convertservice.WoodResolution;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.item.builder.JsonBuilder;
import de.jare.jsoncasted.lang.JsonNode;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.lang.JsonResource;
import de.jare.jsoncasted.lang.JsonTerms;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_CLASS;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_WOOD_LINK;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_WOOD_MODEL;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_WOOD_OBJECT_ID;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_WOOD_PROVIDERS;
import static de.jare.jsoncasted.lang.JsonTerms.TERM_WOOD_PROVIDERS;
import de.jare.jsoncasted.model.JsonBuildException;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.descriptor.def.JsonModelDescriptorDefinition;
import de.jare.jsoncasted.validation.descriptor.DescriptorValidationRunner;
import de.jare.jsoncasted.project.BundleDescriptor;
import de.jare.jsoncasted.project.ProjectFileService;
import de.jare.jsoncasted.project.WoodProjectDefinition;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Utility class for converting between JSON data structures and EditTree representations. Provides methods to create
 * EditTree structures from JSON files, strings, and JsonResource objects. Uses JsonParserService from the
 * jsoncasted.parserservice package for parsing operations.
 *
 * @author Janusch Rentenatus
 */
public final class JsonTreeConverter {

    private JsonTreeConverter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Creates an EditTree from a JSON file.
     *
     * @param file the JSON file to load
     * @return a new EditTree containing the JSON content
     * @throws IOException if the file cannot be read
     * @throws JsonParseException if JSON parsing fails
     */
    public static EditTree fromJsonFile(File file) throws IOException, JsonParseException {
        JsonResource resource = JsonParserService.parse(file, JsonDebugLevel.SIMPLE);
        if (resource == null) {
            throw new IOException("Failed to parse file: " + file.getAbsolutePath());
        }
        final String rootName = resolveRootName(resource);
        final EditTree retEditTree = convertRessourceToEditTree(resource, rootName);
        retEditTree.setProviderName(rootName);
        // P0 "drop the second DOM" (model-editor.md §1.1): a plain file import keeps no parsed
        // DOM in heap - a sidecar copy of the file is the merge base, re-parsed lazily on demand.
        // (Bundle trees go through convertRessourceToEditTree directly and share the parse DOM.)
        retEditTree.adoptBaseSnapshotFile(file);

        String descriptionFilePath = WoodElementResolver.extractDescriptionFilePath(resource);
        File descriptionFile = WoodElementResolver.findDescriptionFile(descriptionFilePath, file);
        final EditTree loaded = loadDescrAndConvertRessourceToEditTree(retEditTree, descriptionFilePath, descriptionFile);
        // a description file opened on its own (e.g. the model of a bundle) carries no _woodModel of its own:
        // parse it with the meta model (the description of JsonModelDescriptor) so the model is editable typed
        if (loaded.getJsonModelDescriptor() == null) {
            adoptMetaDescriptorIfDescription(loaded, resource);
        }
        if (loaded.getJsonModelDescriptor() == null) {
            adoptBundleDescriptorIfBundleFile(loaded, resource);
        }
        // a file inside a bundle folder without its own _woodModel is parsed with the bundle's
        // model (the description the bundle main points to), even when opened directly on its own
        if (loaded.getJsonModelDescriptor() == null) {
            adoptBundleModelOfEnclosingBundle(loaded, file);
        }
        return loaded;
    }

    /**
     * Meta model adoption: when the given resource IS a model description (its root object carries
     * {@code describedTypes}), the tree gets the in-memory meta descriptor of
     * {@link JsonModelDescriptorDefinition} - freshly described on every call, so hand edited {@code @} values of
     * the opened file are adopted onto the copy without leaking into the shared definition. The root type is
     * wired so the on-the-fly parser binds the tree hard against the meta model (editString templates of the
     * description model, e.g. {@code ${typeName}} for describedTypes entries, become effective).
     *
     * @param tree the edit tree to adopt the meta descriptor into
     * @param resource the parsed resource to inspect
     * @return true when the resource was detected as a description and the meta descriptor was adopted
     */
    public static boolean adoptMetaDescriptorIfDescription(EditTree tree, JsonResource resource) {
        if (tree == null || resource == null || resource.getRoot() == null) {
            return false;
        }
        final JsonNode root = resource.getRoot();
        if (root.getType() != JsonNodeType.OBJECT || root.asObjectValues() == null
                || !root.asObjectValues().containsKey(JsonTerms.TERM_DESCRIBED_TYPES)) {
            return false;
        }
        final JsonModelDescriptorDefinition definition = JsonModelDescriptorDefinition.getInstance();
        final JsonModelDescriptor meta = definition.getModel().describe(); // fresh copy, not the cached one
        meta.adoptAnnotationValues(root); // hand edited @ values of this file override the declaration values
        tree.setJsonModelDescriptor(meta);
        tree.setDescriptionFilePath(null);
        final EditNodeAbstract treeRoot = tree.getRoot();
        if (treeRoot instanceof EditNodeObject rootObj) {
            final JsonTypeDescriptor rootType = meta.getType(definition.getRootClass().getcName());
            if (rootType != null) {
                tree.setRootType(rootType);
                rootObj.setCastNameInferred(rootType.getTypeName());
            }
        }
        return true;
    }

    /**
     * Bundle model adoption: when the given resource's file IS a bundle document
     * ({@code .woodbundle.json}), the tree gets the in-memory bundle model of
     * {@link WoodProjectDefinition} (its {@code bundleRoot}, the {@code BundleDescriptor} class) -
     * freshly described on every call via {@code describe()}, because there is no model file on disk
     * for the bundle document. Without this the descriptor opens "without semantics"; with it the
     * fields name/main/files/imports/protected are typed and editable like any modeled file.
     *
     * @param tree the edit tree to adopt the bundle model into
     * @param resource the parsed resource to inspect
     * @return true when the resource is a bundle document and the bundle model was adopted
     */
    public static boolean adoptBundleDescriptorIfBundleFile(EditTree tree, JsonResource resource) {
        if (tree == null || resource == null || !resource.hasResourceFile()) {
            return false;
        }
        if (!ProjectFileService.BUNDLE_FILE.equals(new File(resource.getResourceFile()).getName())) {
            return false;
        }
        final WoodProjectDefinition definition = WoodProjectDefinition.getInstance();
        final JsonModelDescriptor bundleModel = definition.getModel().describe(); // fresh copy per call
        if (resource.getRoot() != null) {
            bundleModel.adoptAnnotationValues(resource.getRoot()); // hand edited @ values of this file
        }
        tree.setJsonModelDescriptor(bundleModel);
        tree.setDescriptionFilePath(null);
        final EditNodeAbstract treeRoot = tree.getRoot();
        if (treeRoot instanceof EditNodeObject rootObj) {
            final JsonTypeDescriptor rootType = bundleModel.getType(definition.getBundleRoot().getcName());
            if (rootType != null) {
                tree.setRootType(rootType);
                rootObj.setCastNameInferred(rootType.getTypeName());
            }
        }
        return true;
    }

    /**
     * Loads a model descriptor from a description file: one raw parse serves both the cast based
     * build (blind for @ keys) and the annotation value adoption, which walks the raw node tree
     * because declaration values live in @ key entries.
     *
     * @param descriptionFile the description file, not null
     * @return the built descriptor
     */
    private static JsonModelDescriptor loadDescriptor(File descriptionFile)
            throws JsonParseException, JsonBuildException, IOException {
        final JsonModelDescriptorDefinition definition = JsonModelDescriptorDefinition.getInstance();
        final JsonResource rawResource = JsonParserService.parse(descriptionFile, JsonDebugLevel.SIMPLE);
        final WoodResolution resolution = JsonParser.parse(rawResource, definition.getDescriptor(),
                definition.getRootClass().getcName(), JsonDebugLevel.SIMPLE);
        final JsonModelDescriptor descriptor =
                (JsonModelDescriptor) JsonBuilder.buildInstance(definition.getModel(), false, resolution.getAnswer());
        descriptor.normalizeRepoTree(); // package-tree.md C5 (jc): merge the four repo trees into the flat map; builds them for flat-map legacy files
        descriptor.adoptAnnotationValues(rawResource.getRoot());
        // validation.md §4 Lane C: run the default descriptor validator (core rules) on every loaded
        // model description; the result travels on the descriptor so wjj can render it as markers
        descriptor.setLastValidation(new DescriptorValidationRunner().validate(descriptor));
        // two-way sync AFTER validation: hand-edited files may have types only in the flat map or only
        // in the repo tree — both directions are merged so the EditNodes of the model tree see every type
        descriptor.syncRepoTreeWithMap();
        return descriptor;
    }

    /**
     * The one adoption rail of every model fallback: sets the descriptor (this starts the tree's
     * parser service against the model), records the description path and wires the root type from
     * the descriptor, so an adopted model types the tree - root included - exactly like a
     * _woodModel declared in the file itself.
     *
     * @param tree the edit tree to adopt the model into
     * @param descriptor the model descriptor to adopt, not null
     * @param descriptionFilePath the description path to record, may be null (in-memory models)
     */
    public static void adoptModel(EditTree tree, JsonModelDescriptor descriptor, String descriptionFilePath) {
        if (tree == null || descriptor == null) {
            return;
        }
        tree.setJsonModelDescriptor(descriptor);
        tree.setDescriptionFilePath(descriptionFilePath);
        tree.setModelError(null);
        wireRootTypeFromDescriptor(tree, descriptor);
    }

    /**
     * Bundle model fallback for a DIRECTLY opened file: when the file sits inside a bundle folder
     * ({@code .woodbundle.json} present) and carries no {@code _woodModel} of its own, it is parsed
     * with the bundle's model - the description the bundle main's {@code _woodModel} points to, so a
     * sub JSON opened on its own still gets semantics.
     *
     * @param tree the opened tree, may be null
     * @param file the opened file, may be null
     * @return true when the enclosing bundle's model was adopted
     */
    public static boolean adoptBundleModelOfEnclosingBundle(EditTree tree, File file) {
        if (tree == null || file == null || tree.getJsonModelDescriptor() != null) {
            return false;
        }
        final File folder = file.getParentFile();
        if (folder == null || !new File(folder, ProjectFileService.BUNDLE_FILE).isFile()) {
            return false;
        }
        try {
            final BundleDescriptor descriptor = new ProjectFileService().loadBundleDescriptor(folder);
            final String mainName = descriptor.getMain();
            if (mainName == null || mainName.isBlank()) {
                return false;
            }
            final File mainFile = new File(folder, mainName);
            if (!mainFile.isFile()) {
                return false;
            }
            final JsonResource mainResource = JsonParserService.parse(mainFile, JsonDebugLevel.SIMPLE);
            if (mainResource == null) {
                return false;
            }
            final String modelPath = WoodElementResolver.extractDescriptionFilePath(mainResource);
            if (modelPath == null || modelPath.isBlank()) {
                return false;
            }
            final File modelFile = WoodElementResolver.findDescriptionFile(modelPath, mainFile);
            if (modelFile == null || !modelFile.isFile()) {
                // a model was referenced but is not there - model error state, not silent no-model
                tree.setModelError("Model description not found: " + modelPath);
                return false;
            }
            adoptModel(tree, loadDescriptor(modelFile), modelPath);
            return true;
        } catch (Exception ex) {
            Logger.getGlobal().log(Level.WARNING, "Bundle model fallback failed for " + file, ex);
            tree.setModelError("Bundle model fallback failed: " + ex.getMessage() + " (" + file + ")");
            return false;
        }
    }

    /**
     * Bundle model fallback for sub resources: a sub tree without its own {@code _woodModel} is
     * parsed with the bundle's model (the main tree's descriptor), so every sub of the bundle
     * opens typed like the main instead of "without semantics". Setting the descriptor starts
     * the tree's parser service against the model (hard parse).
     *
     * @param tree the sub tree, may be null
     * @param mainTree the bundle's main tree carrying the model, may be null
     * @return true when the main's model was adopted
     */
    public static boolean adoptBundleModelFromMain(EditTree tree, EditTree mainTree) {
        if (tree == null || mainTree == null || tree == mainTree
                || tree.getJsonModelDescriptor() != null) {
            return false;
        }
        if (mainTree.getJsonModelDescriptor() == null) {
            // the main's model failed to load - propagate the model error state to the sub
            if (mainTree.getModelError() != null) {
                tree.setModelError(mainTree.getModelError());
            }
            return false;
        }
        // no own description path: the sub carries no _woodModel of its own, the model is the
        // bundle main's - only descriptor and root type are adopted
        adoptModel(tree, mainTree.getJsonModelDescriptor(), null);
        return true;
    }

    /**
     * Derives the display name for the root node from the provider name of the given resource. The main resource
     * carries no provider alias of its own and therefore defaults to {@code this}.
     *
     * @param resource the parsed JSON resource
     * @return the provider name, or {@code this} when the resource has none
     */
    private static String resolveRootName(JsonResource resource) {
        String providerName = resource.getProviderName();
        if (providerName == null || providerName.isBlank()
                || JsonTerms.SELF_SYNONYM.equals(providerName)) {
            return JsonTerms.THIS_SYNONYM;
        }
        return providerName;
    }

    /**
     * Creates an EditTree from a JSON string.
     *
     * @param jsonString the JSON string to parse
     * @param rootName the name to use for the root node of the EditTree
     * @return a new EditTree containing the JSON content
     * @throws IOException if parsing fails
     * @throws JsonParseException if JSON parsing fails
     */
    public static EditTree fromJsonString(String jsonString, String rootName) throws IOException, JsonParseException {
        JsonResource resource = JsonParserService.parse(jsonString, JsonDebugLevel.SIMPLE);
        if (resource == null) {
            throw new IOException("Failed to parse JSON string");
        }
        final EditTree retEditTree = convertRessourceToEditTree(resource, rootName);

        String descriptionFilePath = WoodElementResolver.extractDescriptionFilePath(resource);
        // a string import without a _woodModel reference carries no description path - the plain import
        // (descriptor null) instead of the old new File(null) NullPointerException
        File descriptionFile = descriptionFilePath != null ? new File(descriptionFilePath) : null;
        final EditTree loaded = loadDescrAndConvertRessourceToEditTree(retEditTree, descriptionFilePath, descriptionFile);
        if (loaded.getJsonModelDescriptor() == null) {
            adoptMetaDescriptorIfDescription(loaded, resource);
        }
        if (loaded.getJsonModelDescriptor() == null) {
            adoptBundleDescriptorIfBundleFile(loaded, resource);
        }
        return loaded;
    }

    /**
     *
     * @param descriptionFilePath
     * @param descriptionFile
     * @param retEditTree
     * @return
     * @throws JsonParseException
     */
    public static EditTree loadDescrAndConvertRessourceToEditTree(EditTree retEditTree, String descriptionFilePath, File descriptionFile) throws JsonParseException {
        JsonModelDescriptor descriptor = null;
        if (descriptionFile == null && descriptionFilePath != null && !descriptionFilePath.isBlank()) {
            // a model was referenced (_woodModel) but the file is not there - model error, not silent no-model
            retEditTree.setModelError("Model description not found: " + descriptionFilePath);
        }
        if (descriptionFile != null) {
            try {
                descriptor = loadDescriptor(descriptionFile);
            } catch (JsonParseException | JsonBuildException | IOException | NullPointerException | ClassCastException ex) {
                final String failedMsg = "Load JsonModelDescriptor failed. ";
                Logger.getGlobal().log(Level.SEVERE, failedMsg, ex);
                final EditNodeAbstract root = retEditTree.getRoot();
                if (root != null) {
                    root.setEditMessage(failedMsg + ex.getMessage());
                    root.setEditStatus(EditStatus.ERROR);
                }
                // model error state (validation.md §8): visible banner + marker, parse stays model-less
                retEditTree.setModelError(failedMsg + ex.getMessage() + " (" + descriptionFilePath + ")");
            }
        }
        retEditTree.setJsonModelDescriptor(descriptor);
        retEditTree.setDescriptionFilePath(descriptionFilePath);
        if (descriptor != null) {
            retEditTree.setModelError(null); // successful adopt clears a previous model error
        }

        wireRootTypeFromDescriptor(retEditTree, descriptor);

        return retEditTree;
    }

    /**
     * Resolves the root type from the descriptor when the root carries no cast name (no _class in
     * the JSON; the root name is the file name without extension). Used by the direct import AND by
     * every model fallback, so an adopted model types the root exactly like a _woodModel declared in
     * the file itself - otherwise the fallback tree would keep the descriptor but never assign the
     * root type.
     *
     * @param tree the edit tree whose root may get an inferred cast name
     * @param descriptor the model descriptor, may be null
     */
    private static void wireRootTypeFromDescriptor(EditTree tree, JsonModelDescriptor descriptor) {
        if (descriptor == null || tree == null) {
            return;
        }
        final EditNodeAbstract root = tree.getRoot();
        if (root instanceof EditNodeObject rootObj
                && (rootObj.getCastName() == null || rootObj.getCastName().isEmpty())) {
            final String rootCast = descriptor.getRootNodeCast();
            if (rootCast != null && !rootCast.isEmpty()) {
                JsonTypeDescriptor rootType = descriptor.getType(rootCast);
                if (rootType == null) {
                    rootType = descriptor.getTypePerceptive(rootCast);
                }
                if (rootType != null) {
                    // Wire the root type so the parser's root fallback can
                    // assign it when the root carries no cast name.
                    tree.setRootType(rootType);
                    rootObj.setCastNameInferred(rootType.getTypeName());
                }
            }
        }
    }

    /**
     * Converts a JsonResource to an EditTree structure.
     *
     * @param resource the JsonResource containing the parsed JSON data
     * @param rootName the name to use for the root node of the EditTree
     * @return a new EditTree containing the JSON content from the resource
     * @throws JsonParseException if JSON parsing fails during conversion
     */
    public static EditTree convertRessourceToEditTree(JsonResource resource, String rootName) throws JsonParseException {
        EditTimes weightMonitor = new EditTimes();
        final EditLinkingSet linkingSet = new EditLinkingSet(resolveProviderName(resource));
        // transient source map: translates the parse LinkingSet entry-wise into the EditLinkingSet below,
        // then becomes garbage - the edit layer never keeps a JsonNode reference (no DOM pinning)
        final java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap = new java.util.IdentityHashMap<>();
        EditNodeAbstract root = importFromJsonNode(resource.getRoot(), rootName, weightMonitor, linkingSet, sourceMap);
        EditTree tree = new EditTree(root, weightMonitor);
        tree.setLinkingSet(linkingSet);
        translateParseLinkingSet(resource, linkingSet, sourceMap);
        tree.adoptBaseSnapshot(resource); // G1: retain the import state as the merge base
        // The provider round trip fix (concept project-view.md): the root's _woodProviders member is
        // file level metadata without editable representation - captured here, written back on save.
        final JsonNode providers = providersOf(resource.getRoot());
        if (providers != null) {
            tree.setProvidersNode(providers);
        }
        // _woodScript gets the same treatment: the script hook section is file level metadata,
        // captured verbatim and written back on save (never silently stripped).
        final JsonNode woodScript = woodScriptOf(resource.getRoot());
        if (woodScript != null) {
            tree.setWoodScriptNode(woodScript);
        }
        return tree;
    }

    /**
     * Translates the parse layer's {@link de.jare.jsoncasted.lang.LinkingSet} entry-wise into the
     * {@link EditLinkingSet} (model-editor.md §5, "bundle sessions drop layer 1"): every parse
     * entry's {@code JsonNode} is mapped through the transient identity map of the conversion walk to
     * its {@code EditNode}, and only then registered. Unconnected (cross-provider/dangling) link keys
     * are carried over as plain strings. The parse {@code linkMap} is deliberately NOT translated: it
     * maps a link key to the reference stub itself (WoodIdFinder), while {@code EditLinkingSet.linkMap}
     * means the resolved target — the edit linkMap is built by the walk's registerLinkReference +
     * resolveLinkTargets alone. No {@code LinkNodeEntry} or {@code JsonNode} reference is stored on
     * the edit layer, so the parse DOM is not pinned and can be dropped after conversion.
     *
     * @param resource the parsed resource (its linking set is the source), may be null
     * @param linkingSet the edit linking set to fill
     * @param sourceMap the transient identity map of the conversion walk, may be null
     */
    private static void translateParseLinkingSet(JsonResource resource, EditLinkingSet linkingSet,
            java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap) {
        if (resource == null || linkingSet == null || sourceMap == null) {
            return;
        }
        final de.jare.jsoncasted.lang.LinkingSet parseSet = resource.getLinkingSet();
        if (parseSet == null) {
            return;
        }
        for (Map.Entry<String, de.jare.jsoncasted.lang.LinkNodeEntry> e : parseSet.getObjectIdMap().entrySet()) {
            final EditNodeAbstract node = e.getValue() != null ? sourceMap.get(e.getValue().getNode()) : null;
            if (node != null) {
                linkingSet.getObjectIdMap().putIfAbsent(e.getKey(), node);
            }
        }
        // NOTE: the parse linkMap is deliberately NOT translated - it maps a link key to the
        // LinkNodeEntry of the reference STUB itself (WoodIdFinder), while EditLinkingSet.linkMap
        // means the resolved TARGET. The edit linkMap is built correctly by the walk's
        // registerLinkReference + resolveLinkTargets (referencesByTarget -> objectIdMap);
        // cross-provider keys stay unresolved tree-locally, EditBundle.resolveLink covers them.
        for (String key : parseSet.getUnconnectedSet()) {
            linkingSet.addUnconnectedLink(key);
        }
    }

    /**
     * The {@code _woodProviders} member of a root, or {@code null} when the root carries none.
     *
     * @param root the parsed root node
     * @return the providers member, or {@code null}
     */
    private static JsonNode providersOf(JsonNode root) {
        final Map<String, JsonNode> members = root != null ? root.asObjectValues() : null;
        return members != null ? members.get(TERM_WOOD_PROVIDERS) : null;
    }

    /**
     * Derives the provider name for the linking set from the resource: the same synonym normalization as the display
     * root name, because the set qualifies object ids with this prefix and must match the provider prefixes used in
     * the file's _woodLink entries.
     *
     * @param resource the parsed JSON resource
     * @return the provider name, or {@code this} when the resource has none
     */
    private static String resolveProviderName(JsonResource resource) {
        String providerName = resource.getProviderName();
        if (providerName == null || providerName.isBlank()
                || JsonTerms.SELF_SYNONYM.equals(providerName)) {
            return JsonTerms.THIS_SYNONYM;
        }
        return providerName;
    }

    /**
     * Imports a JSON node into an EditNode structure.
     *
     * @param jsonNode the JSON node to import
     * @param rootName the name to use for the root node
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @return the root EditNode containing the imported JSON structure
     * @throws JsonParseException if JSON parsing fails during import
     */
    public static EditNodeAbstract importFromJsonNode(JsonNode jsonNode, String rootName, EditTimes weightMonitor) throws JsonParseException {
        return importFromJsonNode(jsonNode, rootName, weightMonitor, null);
    }

    /**
     * Imports a JSON node into an EditNode structure, registering wood identities and references in the given
     * linking set. The set may be null for callers that do not need link tracking.
     *
     * @param jsonNode the JSON node to import
     * @param rootName the name to use for the root node
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @param linkingSet the linking set collecting identities and references, or null
     * @return the root EditNode containing the imported JSON structure
     * @throws JsonParseException if JSON parsing fails during import
     */
    public static EditNodeAbstract importFromJsonNode(JsonNode jsonNode, String rootName, EditTimes weightMonitor,
            EditLinkingSet linkingSet) throws JsonParseException {
        return importFromJsonNode(jsonNode, rootName, weightMonitor, linkingSet, null);
    }

    /**
     * Import variant that additionally records the {@code JsonNode -> EditNode} pairs of the walk in the
     * given identity map. The map is transient (used to translate the parse layer's LinkingSet into the
     * EditLinkingSet) and must not be retained - it would pin the parse DOM.
     */
    private static EditNodeAbstract importFromJsonNode(JsonNode jsonNode, String rootName, EditTimes weightMonitor,
            EditLinkingSet linkingSet, java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap)
            throws JsonParseException {
        if (jsonNode == null) {
            throw new IllegalArgumentException("Node cannot be null");
        }
        EditNodeObject rootNode = new EditNodeObject(rootName);
        if (sourceMap != null) {
            sourceMap.put(jsonNode, rootNode);
        }
        convertJsonNodeToEditNode(rootNode, jsonNode, weightMonitor, linkingSet, sourceMap);
        if (linkingSet != null) {
            linkingSet.resolveLinkTargets();
        }
        return rootNode;
    }

    /**
     * Converts a JSON node to an EditNode structure and adds it as children to the root node. Handles object values by
     * creating EditProperty nodes for each entry.
     * <p>
     * Metadata keys defined in {@link JsonTerms} (e.g. {@code _class}, {@code _woodObjectId}, {@code _woodLink},
     * {@code _woodModel}, {@code _woodProviders}) are filtered out and not added as child nodes. If a {@code _class}
     * entry is present, its value is stored as the {@link EditNodeObject#setCastName(String) castName} on the root node
     * so the parser can resolve the type via O(1) cache lookup on the first parse pass.
     * </p>
     *
     * @param rootNode the root EditNodeObject to which child nodes will be added
     * @param jsonNode the JSON node to convert
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @throws JsonParseException if JSON parsing fails during conversion
     */
    private static void convertJsonNodeToEditNode(EditNodeObject rootNode, JsonNode jsonNode, EditTimes weightMonitor,
            EditLinkingSet linkingSet, java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap)
            throws JsonParseException {
        Map<String, JsonNode> objectValues = jsonNode.asObjectValues();
        List<Map.Entry<String, JsonNode>> deferredAnnotations = null;
        if (objectValues != null) {
            for (Map.Entry<String, JsonNode> entry : objectValues.entrySet()) {
                String key = entry.getKey();
                // Filter metadata keys — these are structural and should not
                // appear as editable child nodes in the tree.
                if (isMetadataKey(key)) {
                    // If the key is _class, store the value as castName on
                    // the parent EditNodeObject so the parser can use it as
                    // a cache for O(1) type resolution on the first parse.
                    if (TERM_CLASS.equals(key)) {
                        JsonNode classNode = entry.getValue();
                        if (classNode != null) {
                            String castName = classNode.asText();
                            if (castName != null && !castName.isEmpty()) {
                                rootNode.setCastName(castName);
                            }
                        }
                    }
                    // Wood identity: the node keeps the raw id text and registers itself in the linking set, which
                    // qualifies the id with its provider name.
                    if (TERM_WOOD_OBJECT_ID.equals(key)) {
                        String rawId = readText(entry.getValue());
                        if (rawId != null && !rawId.isEmpty()) {
                            rootNode.setObjektId(rawId);
                            if (linkingSet != null) {
                                linkingSet.registerObject(rootNode);
                            }
                        }
                    }
                    // Wood reference: the node becomes a reference stub. The link key is normalized like the
                    // parser does (this::/self:: is resolved against the provider of the linking set).
                    if (TERM_WOOD_LINK.equals(key)) {
                        String normalized = readLinkTarget(entry.getValue(), linkingSet);
                        if (normalized != null && !normalized.isEmpty()) {
                            rootNode.setLinkTarget(normalized);
                            if (linkingSet != null) {
                                linkingSet.registerLinkReference(rootNode);
                            }
                        }
                    }
                    continue;
                }
                if (AnnotationKeys.isCompositeKey(key)) {
                    // Composite annotation keys are resolved after the object's
                    // fields are built: the annotation moves under its target
                    // field node, so iteration order does not matter.
                    if (deferredAnnotations == null) {
                        deferredAnnotations = new ArrayList<>();
                    }
                    deferredAnnotations.add(entry);
                    continue;
                }
                buildEditProperty(rootNode, entry, weightMonitor, linkingSet, sourceMap);
            }
        }
        if (deferredAnnotations != null) {
            for (Map.Entry<String, JsonNode> entry : deferredAnnotations) {
                resolveCompositeAnnotation(rootNode, entry, weightMonitor, linkingSet, sourceMap);
            }
        }
    }

    /**
     * Checks whether a JSON property name is a metadata key that should be filtered out during tree construction, not
     * added as an editable child.
     *
     * @param key the property name to check
     * @return true if the key is a reserved metadata term
     */
    private static boolean isMetadataKey(String key) {
        return TERM_WOOD_PROVIDERS.equals(key)
                || TERM_CLASS.equals(key)
                || TERM_WOOD_OBJECT_ID.equals(key)
                || TERM_WOOD_LINK.equals(key)
                || TERM_WOOD_MODEL.equals(key)
                || JsonTerms.TERM_WOOD_SCRIPT.equals(key);
    }

    /**
     * Builds an EditProperty node from a JSON object entry and adds it to the parent node. Handles different JSON node
     * types (array, object, primitive values).
     *
     * @param parent the parent EditNodeObject to which the property will be added
     * @param entry the map entry containing the property name and JSON node value
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @throws JsonParseException if JSON parsing fails during property construction
     */
    private static void buildEditProperty(EditNodeObject parent, Map.Entry<String, JsonNode> entry,
            EditTimes weightMonitor, EditLinkingSet linkingSet,
            java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap) throws JsonParseException {
        buildEditProperty(parent, entry.getKey(), entry, weightMonitor, linkingSet, sourceMap);
    }

    /**
     * Builds an EditProperty node under the given parent, using the given property name instead of the entry key (used
     * for composite annotations, which land under their target field node with their plain annotation name).
     *
     * @param parent the parent node (object or property) to which the property will be added
     * @param propertyName the property name to use for the node
     * @param entry the map entry containing the property name and JSON node value
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @throws JsonParseException if JSON parsing fails during property construction
     */
    private static void buildEditProperty(EditNodeAbstract parent, String propertyName, Map.Entry<String, JsonNode> entry,
            EditTimes weightMonitor, EditLinkingSet linkingSet,
            java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap) throws JsonParseException {
        // An @ key is an annotation: the node class carries the kind, the
        // name stays plain and the composite target is kept as its own field.
        final EditNodeProperty editNode = AnnotationKeys.isAnnotationKey(propertyName)
                ? new EditNodeAnnotation(AnnotationKeys.annotationName(propertyName))
                : new EditNodeProperty(propertyName != null ? propertyName : ".");
        parent.addChild(editNode, weightMonitor);
        JsonNode jsonNode = entry.getValue();
        JsonNodeType type = jsonNode.getType();
        editNode.setType(type);
        if (type == JsonNodeType.ARRAY) {
            transferArrayIdentity(editNode, jsonNode, linkingSet);
            if (sourceMap != null) {
                sourceMap.put(jsonNode, editNode);
            }
            List<JsonNode> arrayValues = jsonNode.asArray();
            if (arrayValues != null) {
                for (JsonNode value : arrayValues) {
                    buildEditObject(editNode, value, weightMonitor, linkingSet, sourceMap);
                }
            }
            return;
        }
        if (type == JsonNodeType.OBJECT) {
            buildEditObject(editNode, jsonNode, weightMonitor, linkingSet, sourceMap);
            return;
        }
        editNode.setValue(convertJsonValueToString(jsonNode));
    }

    /**
     * Resolves a composite annotation key ({@code @doc:profile}): when the target field property exists under the
     * object, the annotation is built as a child of that field node. Without the target field the annotation falls back
     * to a simple object level annotation - the composite target is structural and derived from the anchor position.
     *
     * @param parent the object node holding the annotation entry
     * @param entry the deferred annotation entry
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @throws JsonParseException if JSON parsing fails during property construction
     */
    private static void resolveCompositeAnnotation(EditNodeObject parent, Map.Entry<String, JsonNode> entry,
            EditTimes weightMonitor, EditLinkingSet linkingSet,
            java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap) throws JsonParseException {
        final String target = AnnotationKeys.targetField(entry.getKey());
        for (int i = 0; i < parent.getChildCount(); i++) {
            final EditNode child = parent.getChildAt(i);
            if (child instanceof EditNodeProperty fieldProp && target.equals(child.getName())) {
                buildEditProperty(fieldProp, entry.getKey(), entry, weightMonitor, linkingSet, sourceMap);
                return;
            }
        }
        buildEditProperty(parent, entry, weightMonitor, linkingSet, sourceMap);
    }

    /**
     * Builds an EditNode structure from a JSON node and adds it as a child to the parent property node. Handles
     * different JSON node types (object, array, primitive values) appropriately.
     *
     * @param parent the parent EditNodeProperty to which the node will be added
     * @param jsonNode the JSON node to convert to an EditNode
     * @param weightMonitor the EditTimes monitor for tracking tree construction metrics
     * @throws JsonParseException if JSON parsing fails during construction
     */
    private static void buildEditObject(EditNodeProperty parent, JsonNode jsonNode,
            EditTimes weightMonitor, EditLinkingSet linkingSet,
            java.util.IdentityHashMap<JsonNode, EditNodeAbstract> sourceMap) throws JsonParseException {
        JsonNodeType type = jsonNode.getType();

        if (type == JsonNodeType.OBJECT) {
            EditNodeObject ndoeObject = new EditNodeObject("Object", "{...}");
            if (sourceMap != null) {
                sourceMap.put(jsonNode, ndoeObject);
            }
            convertJsonNodeToEditNode(ndoeObject, jsonNode, weightMonitor, linkingSet, sourceMap);
            parent.addChild(ndoeObject, weightMonitor);
            return;
        }
        if (type == JsonNodeType.ARRAY) {
            EditNodePropertyArr nodeArray = new EditNodePropertyArr();
            parent.addChild(nodeArray, weightMonitor);
            transferArrayIdentity(nodeArray, jsonNode, linkingSet);
            if (sourceMap != null) {
                sourceMap.put(jsonNode, nodeArray);
            }
            List<JsonNode> arrayValues = jsonNode.asArray();
            if (arrayValues != null) {
                for (JsonNode value : arrayValues) {
                    buildEditObject(nodeArray, value, weightMonitor, linkingSet, sourceMap);
                }
            }
            return;
        }
        EditNodeObject nodePrimitiv = new EditNodeObject(jsonNode.toText());
        parent.addChild(nodePrimitiv, weightMonitor);
    }

    /**
     * Transfers the wood identity of an array JSON node onto the edit node: the id of the {@code <"id">[...]}
     * notation becomes the objektId of the array property, and the node registers itself in the linking set so
     * reference stubs can resolve against it.
     *
     * @param editNode the edit node receiving the identity
     * @param jsonNode the array JSON node carrying the identity
     * @param linkingSet the linking set collecting identities, or null
     */
    private static void transferArrayIdentity(EditNodeAbstract editNode, JsonNode jsonNode, EditLinkingSet linkingSet) {
        final String rawId = jsonNode.getWoodObjectId();
        if (rawId == null || rawId.isEmpty()) {
            return;
        }
        editNode.setObjektId(rawId);
        if (linkingSet != null) {
            linkingSet.registerObject(editNode);
        }
    }

    /**
     * Converts a primitive JSON node value to its string representation.
     *
     * @param jsonNode the primitive JSON node
     * @return the string value, or null for JSON null
     */
    private static String convertJsonValueToString(JsonNode jsonNode) {
        if (jsonNode == null || jsonNode.isNull()) {
            return null;
        }
        JsonNodeType type = jsonNode.getType();
        if (type == JsonNodeType.STRING) {
            return jsonNode.asText();
        }
        if (type == JsonNodeType.LONG) {
            return String.valueOf(jsonNode.asLong());
        }
        if (type == JsonNodeType.NUMBER) {
            return String.valueOf(jsonNode.asNumber());
        }
        if (type == JsonNodeType.BOOLEAN) {
            return String.valueOf(jsonNode.asBoolean());
        }
        if (type == JsonNodeType.NULL) {
            return null;
        }
        return jsonNode.asText();
    }

    /**
     * Reads the raw text of a metadata value node (wood object id or link).
     *
     * @param valueNode the metadata value node
     * @return the raw text, or null when the node is absent or JSON null
     */
    private static String readText(JsonNode valueNode) throws JsonParseException {
        return valueNode == null || valueNode.isNull() ? null : valueNode.toText();
    }

    /**
     * Normalizes a _woodLink value the same way the parser does: this:: and self:: prefixes are resolved against
     * the provider name of the linking set, an explicit provider prefix stays as it is. Without a linking set the
     * raw link is returned unchanged.
     *
     * @param valueNode the _woodLink value node
     * @param linkingSet the linking set providing the provider name, may be null
     * @return the normalized link key, or null when no link text is present
     */
    private static String readLinkTarget(JsonNode valueNode, EditLinkingSet linkingSet) throws JsonParseException {
        final String link = readText(valueNode);
        if (link == null || link.isEmpty()) {
            return null;
        }
        if (linkingSet == null) {
            return link;
        }
        if (link.startsWith(JsonTerms.PREFIX_THIS) || link.startsWith(JsonTerms.PREFIX_SELF)) {
            final int splitAt = link.indexOf(JsonTerms.COLONCOLON) + JsonTerms.COLONCOLON.length();
            return linkingSet.getProviderName() + JsonTerms.COLONCOLON + link.substring(splitAt);
        }
        return link;
    }

    private static JsonNode woodScriptOf(JsonNode root) {
        final Map<String, JsonNode> members = root != null ? root.asObjectValues() : null;
        return members != null ? members.get(JsonTerms.TERM_WOOD_SCRIPT) : null;
    }
}
