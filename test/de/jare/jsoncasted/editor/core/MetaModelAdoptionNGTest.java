/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.descriptor.def.JsonModelDescriptorDefinition;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests of the meta model adoption (JsonTreeConverter.adoptMetaDescriptorIfDescription): a file whose root carries
 * {@code describedTypes} - i.e. a model description, e.g. the model of a bundle - is parsed with the meta model
 * (the description of JsonModelDescriptor), so the editString display templates of the description model become
 * effective: a describedTypes entry renders as its typeName. Plain instance files without describedTypes keep the
 * soft parse (descriptor null).
 *
 * @author Janusch Rentenatus
 */
public class MetaModelAdoptionNGTest {

    private static final String DESCRIPTION_JSON = "{\n"
            + "  \"modelName\": \"Mini\",\n"
            + "  \"describedTypes\": {\n"
            + "    \"profile\": { \"typeName\": \"profile\", \"nodeType\": \"OBJECT\" }\n"
            + "  }\n"
            + "}\n";

    private static final String INSTANCE_JSON = "{\n"
            + "  \"name\": \"Alice\"\n"
            + "}\n";

    private static void waitForParser(EditTree tree) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                Thread.sleep(150);
                if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                    return;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Parser did not settle within the timeout");
    }

    /**
     * A description file opened on its own is adopted by the meta model: descriptor set, root bound to the meta
     * root type, and the describedTypes entry displays via the meta model editString template (Type ${typeName}:${nodeType}).
     */
    @Test
    public void descriptionFileIsParsedWithMetaModel() throws Exception {
        final EditTree tree = JsonTreeConverter.fromJsonString(DESCRIPTION_JSON, "model");
        final JsonModelDescriptor descriptor = tree.getJsonModelDescriptor();
        assertNotNull(descriptor, "a description file must get the meta descriptor");
        assertEquals(descriptor.getModelName(), JsonModelDescriptorDefinition.getInstance().getModel().getmName());

        waitForParser(tree);
        final EditNodeAbstract root = tree.getRoot();
        assertTrue(root instanceof EditNodeObject);
        assertEquals(((EditNodeObject) root).getCastName(),
                JsonModelDescriptorDefinition.getInstance().getRootClass().getcName(),
                "the root binds to the meta root type");

        // the meta model declares editString "Type ${typeName}:${nodeType}" on JsonTypeDescriptor
        final JsonTypeDescriptor typeEntryType = descriptor.getType("de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor");
        assertEquals(EditStringEvaluator.declaredTemplate(typeEntryType), "Type ${typeName}:${nodeType}");

        // a describedTypes entry resolves to JsonTypeDescriptor and displays its typeName
        EditNodeObject entry = null;
        for (EditNode c : root.getChildren()) {
            if (c instanceof EditNodeProperty p && "describedTypes".equals(p.getName())) {
                for (EditNode m : p.getChildren()) {
                    if (m instanceof EditNodeObject mapObj) {
                        for (EditNode kp : mapObj.getChildren()) {
                            if (kp instanceof EditNodeProperty keyProp && "profile".equals(keyProp.getName())) {
                                for (EditNode v : keyProp.getChildren()) {
                                    if (v instanceof EditNodeObject obj) {
                                        entry = obj;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertNotNull(entry, "the profile entry of describedTypes");
        assertEquals(entry.getEditStatus(), EditStatus.OKAY, "hard parse against the meta model: " + entry.getEditMessage());
        assertEquals(EditStringEvaluator.displayText(entry), "Type profile:OBJECT",
                "the entry renders via the meta model editString template");

        // the map container itself renders as "map::<size>" via the map type's editString template
        for (EditNode c : root.getChildren()) {
            if (c instanceof EditNodeProperty p && "describedTypes".equals(p.getName())) {
                for (EditNode m : p.getChildren()) {
                    if (m instanceof EditNodeObject mapContainer) {
                        assertEquals(EditStringEvaluator.displayText(mapContainer), "map::1",
                                "the describedTypes map container masks as map::<size> instead of Object: "
                                + EditStringEvaluator.displayText(mapContainer));
                    }
                }
            }
        }
    }

    /**
     * Transient map key sort: a map container (JsonInstance wrapper) sorts its key entries by key with
     * ByName - no @sortableList whitelist needed, one undo step, undo restores the original order.
     */
    @Test
    public void mapContainerSortsByKeyTransiently() throws Exception {
        final String twoTypes = "{\n"
                + "  \"modelName\": \"Mini\",\n"
                + "  \"describedTypes\": {\n"
                + "    \"zebra\": { \"typeName\": \"zebra\", \"nodeType\": \"OBJECT\" },\n"
                + "    \"alpha\": { \"typeName\": \"alpha\", \"nodeType\": \"OBJECT\" },\n"
                + "    \"mid\": { \"typeName\": \"mid\", \"nodeType\": \"OBJECT\" }\n"
                + "  }\n"
                + "}\n";
        final EditTree tree = JsonTreeConverter.fromJsonString(twoTypes, "model");
        assertNotNull(tree.getJsonModelDescriptor());
        waitForParser(tree);

        EditNodeObject mapContainer = null;
        for (EditNode c : tree.getRoot().getChildren()) {
            if (c instanceof EditNodeProperty p && "describedTypes".equals(p.getName())) {
                for (EditNode m : p.getChildren()) {
                    if (m instanceof EditNodeObject obj
                            && de.jare.jsoncasted.editor.command.SortNodesCommand.isMapContainer(obj)) {
                        mapContainer = obj;
                    }
                }
            }
        }
        assertNotNull(mapContainer, "the describedTypes map container");
        final java.util.List<String> before = keyOrder(mapContainer);
        assertEquals(before, java.util.List.of("zebra", "alpha", "mid"));

        final de.jare.jsoncasted.editor.command.SortNodesCommand cmd =
                new de.jare.jsoncasted.editor.command.SortNodesCommand(mapContainer,
                        de.jare.jsoncasted.sst.impl.ByName.ascending(), "key");
        assertTrue(cmd.check(tree).isAllowed(), "map containers sort by key without a whitelist");
        cmd.execute(tree, false);
        assertEquals(keyOrder(mapContainer), java.util.List.of("alpha", "mid", "zebra"), "sorted by key asc");

        cmd.undo(tree);
        assertEquals(keyOrder(mapContainer), before, "undo restores the original map order");
    }

    private static java.util.List<String> keyOrder(EditNodeObject mapContainer) {
        final java.util.List<String> keys = new java.util.ArrayList<>();
        for (EditNode child : mapContainer.getChildren()) {
            keys.add(child.getName());
        }
        return keys;
    }

    /**
     * A plain instance file (no describedTypes) keeps the soft parse: no descriptor, no meta adoption.
     */
    @Test
    public void instanceFileKeepsSoftParse() throws Exception {
        final EditTree tree = JsonTreeConverter.fromJsonString(INSTANCE_JSON, "this");
        assertNull(tree.getJsonModelDescriptor(), "an instance file without _woodModel and without describedTypes stays soft");
    }

    /**
     * The bundle knows its model by itself: when the bundle's MAIN file is a description, the main tree is
     * parsed with the meta model - no _woodModel entry needed in the file.
     */
    @Test
    public void bundleMainDescriptionGetsMetaModel() throws Exception {
        final java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("meta-model-bundle-main");
        try {
            java.nio.file.Files.write(dir.resolve("model.json"),
                    DESCRIPTION_JSON.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            final EditBundle bundle = EditBundle.open(dir.resolve("model.json").toFile());
            try {
                final EditTree main = bundle.getMainTree();
                assertNotNull(main.getJsonModelDescriptor(),
                        "the bundle's main file is a description: meta model adopted without _woodModel");
                assertTrue(main.getRoot() instanceof EditNodeObject);
                assertEquals(((EditNodeObject) main.getRoot()).getCastName(),
                        JsonModelDescriptorDefinition.getInstance().getRootClass().getcName());
            } finally {
                bundle.close();
            }
        } finally {
            for (java.nio.file.Path child : java.nio.file.Files.list(dir).toList()) {
                java.nio.file.Files.deleteIfExists(child);
            }
            java.nio.file.Files.deleteIfExists(dir);
        }
    }

    /**
     * Same for a description as bundle SUB resource (provider): the sub tree gets the meta model too.
     */
    @Test
    public void bundleSubresourceDescriptionGetsMetaModel() throws Exception {
        final java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("meta-model-bundle-sub");
        try {
            final String modelPath = dir.resolve("model.json").toString().replace("\\", "\\\\");
            java.nio.file.Files.write(dir.resolve("model.json"),
                    DESCRIPTION_JSON.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.nio.file.Files.write(dir.resolve("main.json"), ("{\"_woodProviders\": [{\"synonym\": \"model\", \"filename\": \""
                    + modelPath + "\"}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            final EditBundle bundle = EditBundle.open(dir.resolve("main.json").toFile());
            try {
                final EditTree model = bundle.findBySynonym("model");
                assertNotNull(model, "the model sub resource tree");
                assertNotNull(model.getJsonModelDescriptor(),
                        "a description sub resource is parsed with the meta model");
            } finally {
                bundle.close();
            }
        } finally {
            for (java.nio.file.Path child : java.nio.file.Files.list(dir).toList()) {
                java.nio.file.Files.deleteIfExists(child);
            }
            java.nio.file.Files.deleteIfExists(dir);
        }
    }
}
