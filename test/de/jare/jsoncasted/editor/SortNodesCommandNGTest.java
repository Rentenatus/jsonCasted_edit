/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.command.CommandAvailability;
import de.jare.jsoncasted.editor.command.SortNodesCommand;
import de.jare.jsoncasted.editor.core.AnnotationKeys;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.item.JsonAnnotation;
import de.jare.jsoncasted.sst.dsl.DslComparatorDef;
import java.util.ArrayList;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests for {@link SortNodesCommand} (sstnode-konzept.md, @sortableList): the command sorts only the model-resolved
 * children of a whitelisted array property (unresolved children keep their positions), is available only in hard
 * parse mode with the comparator name in the whitelist, and undo restores the old order.
 *
 * @author Janusch Rentenatus
 */
public class SortNodesCommandNGTest {

    // the Alien element has no type in the descriptor: it stays unresolved and must not take part in the sort
    private static final String REPO_JSON = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"people\",\n"
            + "  \"@sortableList:contents\": [\"byAge\", \"byNameDesc\"],\n"
            + "  \"contents\": [\n"
            + "    {\"_class\": \"Person\", \"name\": \"Bob\", \"age\": 30},\n"
            + "    {\"_class\": \"Alien\"},\n"
            + "    {\"_class\": \"Person\", \"name\": \"alice\", \"age\": 20},\n"
            + "    {\"_class\": \"Person\", \"name\": \"Zulu\", \"age\": 25}\n"
            + "  ]\n"
            + "}\n";

    private static JsonModelDescriptor sortableDescriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("sortCmdTest");
        final JsonTypeDescriptor string = new JsonTypeDescriptor("String").withPrimitive(true);
        final JsonTypeDescriptor object = new JsonTypeDescriptor("Object");
        final JsonTypeDescriptor person = new JsonTypeDescriptor("Person").withNodeType(JsonNodeType.OBJECT);
        object.addImplementor(person);
        final JsonTypeDescriptor repo = new JsonTypeDescriptor("JsonRepo").withNodeType(JsonNodeType.OBJECT);
        repo.addField(new JsonFieldDescriptor("repoName", "String", JsonCollectionType.NONE, false, false, null, null));
        final JsonFieldDescriptor contents = new JsonFieldDescriptor("contents", "Object", JsonCollectionType.LIST, false, false, null, null);
        contents.setAnnotations(List.of(new JsonAnnotation(AnnotationKeys.SORTABLE_LIST)));
        contents.setComparators(List.of(
                new DslComparatorDef("byAge", "age"),
                new DslComparatorDef("byNameDesc", "-lower(name)")));
        repo.addField(contents);
        desc.addType(string);
        desc.addType(object);
        desc.addType(person);
        desc.addType(repo);
        return desc;
    }

    private static EditTree importRepo() throws Exception {
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(
                JsonParserService.parse(REPO_JSON, JsonDebugLevel.SIMPLE), "root");
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        if (root.getCastName() == null) {
            root.setCastName("JsonRepo");
        }
        tree.setJsonModelDescriptor(sortableDescriptor());
        for (int i = 0; i < 100; i++) {
            if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                Thread.sleep(150);
                if (tree.getParseQueue().isEmpty() && tree.getPendingNodes().isEmpty()) {
                    return tree;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Parser did not settle within the timeout");
    }

    private static EditNodeProperty contents(EditTree tree) {
        for (EditNode child : tree.getRoot().getChildren()) {
            if (child instanceof EditNodeProperty prop && "contents".equals(prop.getName())) {
                return prop;
            }
        }
        return null;
    }

    private static List<String> namesOf(EditNodeProperty arr) {
        final List<String> names = new ArrayList<>();
        for (EditNode row : arr.getChildren()) {
            if (row instanceof de.jare.jsoncasted.editor.core.EditNodeAnnotation) {
                names.add("<annotation>");
                continue;
            }
            final de.jare.jsoncasted.sst.SstNode name = row instanceof EditNodeObject obj ? obj.child("name") : null;
            names.add(name != null ? name.asText() : "<unresolved>");
        }
        return names;
    }

    /**
     * Element rows only (annotation rows filtered out) - their order is what the sort changes.
     */
    private static List<String> elementNamesOf(EditNodeProperty arr) {
        final List<String> names = new ArrayList<>();
        for (EditNode row : arr.getChildren()) {
            if (row instanceof de.jare.jsoncasted.editor.core.EditNodeAnnotation) {
                continue;
            }
            final de.jare.jsoncasted.sst.SstNode name = row instanceof EditNodeObject obj ? obj.child("name") : null;
            names.add(name != null ? name.asText() : "<unresolved>");
        }
        return names;
    }

    private static int indexOfUnresolved(EditNodeProperty arr) {
        final List<String> all = namesOf(arr);
        int idx = all.indexOf("<unresolved>");
        return idx;
    }

    /**
     * Only the resolved element rows (annotation and unresolved rows filtered out), in order: this is the
     * subsequence the comparator actually sorts.
     */
    private static List<String> sortedElementNamesOf(EditNodeProperty arr) {
        final List<String> out = new ArrayList<>();
        for (String name : elementNamesOf(arr)) {
            if (!"<unresolved>".equals(name)) {
                out.add(name);
            }
        }
        return out;
    }

    /**
     * The command is available in hard parse mode for a whitelisted name and sorts the green children by age;
     * the unresolved Alien row keeps its position (index 1).
     */
    @Test
    public void executeSortsGreenChildrenAndKeepsUnresolvedInPlace() throws Exception {
        final EditTree tree = importRepo();
        final EditNodeProperty contents = contents(tree);
        assertNotNull(contents);

        final DslComparatorDef byAge = contents.getComparatorDefs().stream()
                .filter(d -> "byAge".equals(d.getName())).findFirst().orElseThrow();
        final SortNodesCommand command = new SortNodesCommand(contents, byAge.toComparator(), "byAge");
        final CommandAvailability availability = command.check(tree);
        assertTrue(availability.isAllowed(), "whitelisted, hard parse, >= 2 green: " + availability.getMessageKey());

        final int alienIndexBefore = indexOfUnresolved(contents);
        command.execute(tree, false);
        assertEquals(sortedElementNamesOf(contents), List.of("alice", "Zulu", "Bob"),
                "green element rows sorted by age asc: " + elementNamesOf(contents));
        assertEquals(indexOfUnresolved(contents), alienIndexBefore,
                "the unresolved row keeps its absolute position (annotation position is parse dependent)");
    }

    /**
     * Undo restores the original order exactly.
     */
    @Test
    public void undoRestoresOldOrder() throws Exception {
        final EditTree tree = importRepo();
        final EditNodeProperty contents = contents(tree);
        final List<String> before = namesOf(contents);

        final DslComparatorDef byAge = contents.getComparatorDefs().stream()
                .filter(d -> "byAge".equals(d.getName())).findFirst().orElseThrow();
        final SortNodesCommand command = new SortNodesCommand(contents, byAge.toComparator(), "byAge");
        command.execute(tree, false);
        assertFalse(namesOf(contents).equals(before), "sorted order differs");

        command.undo(tree);
        assertEquals(namesOf(contents), before, "undo restores the original order");
    }

    /**
     * Descending multi fn spec from the whitelist: -lower(name) sorts descending case-insensitive.
     */
    @Test
    public void executeWithDescSpec() throws Exception {
        final EditTree tree = importRepo();
        final EditNodeProperty contents = contents(tree);

        final DslComparatorDef byNameDesc = contents.getComparatorDefs().stream()
                .filter(d -> "byNameDesc".equals(d.getName())).findFirst().orElseThrow();
        final SortNodesCommand command = new SortNodesCommand(contents, byNameDesc.toComparator(), "byNameDesc");
        assertTrue(command.check(tree).isAllowed());
        final int alienIndexBefore = indexOfUnresolved(contents);
        command.execute(tree, false);
        // desc by lower(name): zulu, bob, alice - the unresolved Alien keeps its position
        assertEquals(sortedElementNamesOf(contents), List.of("Zulu", "Bob", "alice"),
                "green element rows sorted by -lower(name): " + elementNamesOf(contents));
        assertEquals(indexOfUnresolved(contents), alienIndexBefore, "the unresolved row stays in place");
    }

    /**
     * A name outside the whitelist is disallowed; soft parse (no descriptor) is disallowed too.
     */
    @Test
    public void checkRejectsNonWhitelistedNameAndSoftParse() throws Exception {
        final EditTree tree = importRepo();
        final EditNodeProperty contents = contents(tree);

        final SortNodesCommand notWhitelisted = new SortNodesCommand(contents,
                contents.getComparatorDefs().get(0).toComparator(), "nope");
        assertTrue(notWhitelisted.check(tree).isDisallowed(), "name not in @sortableList:contents");

        final EditTree soft = JsonTreeConverter.convertRessourceToEditTree(
                JsonParserService.parse(REPO_JSON, JsonDebugLevel.SIMPLE), "root");
        final SortNodesCommand softCmd = new SortNodesCommand(contents(soft),
                contents.getComparatorDefs().get(0).toComparator(), "byAge");
        assertTrue(softCmd.check(soft).isDisallowed(), "soft parse: no interpretation");
    }
}
