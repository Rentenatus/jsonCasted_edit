/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.sst.SstNode;
import de.jare.jsoncasted.sst.SstNodeComparators;
import java.util.ArrayList;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests for the edit side of the common node view (sstnode-konzept.md): the sealed {@link EditNode} interface
 * extends {@link SstNode}, so every edit node answers the contract - typed scalars derived from value+type,
 * child() navigation skipping annotations, resolution guards (OKAY = resolved, otherwise requireModelResolved
 * throws), and SstNodeComparators sort edit nodes directly.
 *
 * @author Janusch Rentenatus
 */
public class SstNodeEditNGTest {

    private static final String JSON = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"calcs\",\n"
            + "  \"@allowedTypeKeys:contents\": [\"C\"],\n"
            + "  \"contents\": [ {\"_class\": \"C\", \"name\": \"b\", \"age\": 30, \"level\": \"l1\"}, {\"_class\": \"C\", \"name\": \"a\", \"age\": 7} ]\n"
            + "}\n";

    private static JsonModelDescriptor descriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("sstEditTest");
        final JsonTypeDescriptor string = new JsonTypeDescriptor("String").withPrimitive(true);
        final JsonTypeDescriptor object = new JsonTypeDescriptor("Object");
        final JsonTypeDescriptor c = new JsonTypeDescriptor("C").withNodeType(JsonNodeType.OBJECT);
        c.addField(new JsonFieldDescriptor("name", "String", JsonCollectionType.NONE, false, false, null, null));
        c.addField(new JsonFieldDescriptor("age", "Long", JsonCollectionType.NONE, false, false, null, null));
        c.addField(new JsonFieldDescriptor("level", "Level", JsonCollectionType.NONE, false, false, null, null));
        final JsonTypeDescriptor level = new JsonTypeDescriptor("Level")
                .withPermittedValues(java.util.Map.of("l1", "LEVEL_ONE", "l2", "LEVEL_TWO"));
        final JsonTypeDescriptor longT = new JsonTypeDescriptor("Long").withPrimitive(true);
        object.addImplementor(c);
        final JsonTypeDescriptor repo = new JsonTypeDescriptor("JsonRepo").withNodeType(JsonNodeType.OBJECT);
        repo.addField(new JsonFieldDescriptor("repoName", "String", JsonCollectionType.NONE, false, false, null, null));
        repo.addField(new JsonFieldDescriptor("contents", "Object", JsonCollectionType.LIST, false, false, null, null));
        desc.addType(string);
        desc.addType(longT);
        desc.addType(level);
        desc.addType(object);
        desc.addType(c);
        desc.addType(repo);
        return desc;
    }

    private static EditTree importTree(JsonModelDescriptor desc) throws Exception {
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(
                JsonParserService.parse(JSON, JsonDebugLevel.SIMPLE), "root");
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        if (root.getCastName() == null) {
            root.setCastName("JsonRepo");
        }
        tree.setJsonModelDescriptor(desc);
        waitForParser(tree);
        return tree;
    }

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
     * Edit nodes answer the SstNode contract: nodeType, typed scalars from value+type, child navigation.
     */
    @Test
    public void editNodesAnswerSstContract() throws Exception {
        final EditTree tree = importTree(descriptor());
        final SstNode root = (SstNode) tree.getRoot();

        assertEquals(root.nodeType(), JsonNodeType.OBJECT);
        assertEquals(root.child("repoName").asText(), "calcs");
        assertEquals(root.child("repoName").nodeType(), JsonNodeType.STRING);

        final SstNode contents = root.child("contents");
        assertNotNull(contents);
        assertEquals(contents.nodeType(), JsonNodeType.ARRAY);
        assertNull(contents.child("name"), "array rows have synthetic names");
        assertEquals(contents.children().size(), 2, "2 elements; annotation children are skipped by children()");

        final SstNode first = (SstNode) contents.children().get(0);
        assertEquals(first.nodeType(), JsonNodeType.OBJECT);
        assertEquals(first.child("name").asText(), "b");
        assertEquals(first.child("age").asLong(), Long.valueOf(30L));
        assertNull(first.child("age").asText(), "long node has no text");
        assertNull(root.child("missing"));
    }

    /**
     * The same comparator that runs on parse nodes sorts edit nodes.
     */
    @Test
    public void comparatorSortsEditNodes() throws Exception {
        final EditTree tree = importTree(descriptor());
        final SstNode contents = ((SstNode) tree.getRoot()).child("contents");

        final List<SstNode> elements = new ArrayList<>();
        for (de.jare.jsoncasted.diff.DifferableNode child : contents.children()) {
            if (((SstNode) child).nodeType() == JsonNodeType.OBJECT) {
                elements.add((SstNode) child);
            }
        }
        elements.sort(SstNodeComparators.byFieldPath("age"));
        assertEquals(elements.get(0).child("name").asText(), "a", "age 7 first");
        assertEquals(elements.get(1).child("name").asText(), "b", "age 30 second");
    }

    /**
     * Resolution guards: a parsed (OKAY) subtree answers throw-free; an unresolved node throws on
     * requireModelResolved and reports isModelResolved() == false.
     */
    @Test
    public void resolutionGuardsOnEditNodes() throws Exception {
        final EditTree tree = importTree(descriptor());
        final SstNode root = (SstNode) tree.getRoot();
        assertTrue(root.isModelResolved(), "parsed root is resolved");
        root.requireModelResolved(); // must not throw

        final EditNodeObject unresolved = new EditNodeObject("x");
        assertFalse(((SstNode) unresolved).isModelResolved(), "fresh node without parse is unresolved");
        assertThrows(IllegalStateException.class, () -> ((SstNode) unresolved).requireModelResolved());
    }

    /**
     * Meta pass-through on edit nodes: "id" = edit id (edit side only), enum "name" resolved via the resolved
     * type's permittedValues (literal -> constant name), "literal" = raw value.
     */
    @Test
    public void metaPassThroughOnEditNodes() throws Exception {
        final EditTree tree = importTree(descriptor());
        final SstNode contents = ((SstNode) tree.getRoot()).child("contents");
        final SstNode first = (SstNode) contents.children().get(0);

        assertEquals(first.metaNumber("size"), Long.valueOf(3L), "object member count");
        assertNotNull(first.metaNumber("id"), "edit side has the edit id as meta");
        assertEquals(first.metaNumber("id"), Long.valueOf(((EditNode) first).getEditId()));

        final SstNode level = first.child("level");
        assertNotNull(level);
        assertEquals(level.metaString("literal"), "l1", "raw literal");
        assertEquals(level.metaString("name"), "LEVEL_ONE", "enum constant name via permittedValues");
        assertEquals(level.metaString("key"), "l1");
    }
}
