/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.core.validation.EditNodeDiagnostic;
import de.jare.jsoncasted.editor.core.validation.EditValidationResult;
import de.jare.jsoncasted.editor.core.validation.EditValidationRunner;
import de.jare.jsoncasted.editor.core.validation.SortableListValidator;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.item.JsonAnnotation;
import de.jare.jsoncasted.sst.dsl.DslComparatorDef;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests for the sortable list whitelist annotation {@code @sortableList:<field>} (sstnode-konzept.md):
 * {@link EditNodeProperty#getSortableList()} reads the whitelisted names from the field level composite annotation
 * (hard parse only), {@link EditNodeProperty#getComparatorDefs()} exposes the field's comparator declarations
 * (plain data, specs unparsed), and {@link SortableListValidator} warns about whitelisted names that the field
 * does not declare.
 *
 * @author Janusch Rentenatus
 */
public class SortableListNGTest {

    private static final String REPO_JSON = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"people\",\n"
            + "  \"@sortableList:contents\": [\"byName\", \"unknownName\"],\n"
            + "  \"contents\": [ {\"_class\": \"Person\", \"name\": \"Bob\", \"age\": 30} ]\n"
            + "}\n";

    private static final String REPO_JSON_NO_ANNOTATION = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"people\",\n"
            + "  \"contents\": [ {\"_class\": \"Person\", \"name\": \"Bob\"} ]\n"
            + "}\n";

    private static JsonModelDescriptor sortableDescriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("sortableTest");
        final JsonTypeDescriptor string = new JsonTypeDescriptor("String").withPrimitive(true);
        final JsonTypeDescriptor object = new JsonTypeDescriptor("Object");
        final JsonTypeDescriptor person = new JsonTypeDescriptor("Person").withNodeType(JsonNodeType.OBJECT);
        object.addImplementor(person);
        final JsonTypeDescriptor repo = new JsonTypeDescriptor("JsonRepo").withNodeType(JsonNodeType.OBJECT);
        repo.addField(new JsonFieldDescriptor("repoName", "String", JsonCollectionType.NONE, false, false, null, null));
        final JsonFieldDescriptor contents = new JsonFieldDescriptor("contents", "Object", JsonCollectionType.LIST, false, false, null, null);
        contents.setAnnotations(List.of(new JsonAnnotation(AnnotationKeys.SORTABLE_LIST)));
        contents.setComparators(List.of(
                new DslComparatorDef("byName", "-lower(name)"),
                new DslComparatorDef("byAge", "age")));
        repo.addField(contents);
        desc.addType(string);
        desc.addType(object);
        desc.addType(person);
        desc.addType(repo);
        return desc;
    }

    private static EditTree importRepo(String json, JsonModelDescriptor desc) throws Exception {
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(
                JsonParserService.parse(json, JsonDebugLevel.SIMPLE), "root");
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        if (root.getCastName() == null) {
            root.setCastName("JsonRepo");
        }
        if (desc != null) {
            tree.setJsonModelDescriptor(desc);
        }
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

    private static EditNodeProperty childProperty(EditNodeObject owner, String name) {
        for (EditNode child : owner.getChildren()) {
            if (child instanceof EditNodeProperty prop && name.equals(prop.getName())) {
                return prop;
            }
        }
        return null;
    }

    /**
     * Hard parse: the whitelist names are read from the field level composite annotation, in order.
     */
    @Test
    public void sortableListIsReadFromFieldLevelAnnotation() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, sortableDescriptor());
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");
        assertNotNull(contents);
        assertNotNull(contents.getJsonField(), "hard parse: contents must be resolved");
        assertEquals(contents.getSortableList(), List.of("byName", "unknownName"));
    }

    /**
     * The comparator declarations of the field are plain data: names + unparsed specs.
     */
    @Test
    public void comparatorDefsComeFromTheFieldDescriptor() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, sortableDescriptor());
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");

        final List<DslComparatorDef> defs = contents.getComparatorDefs();
        assertEquals(defs.size(), 2);
        assertEquals(defs.get(0).getName(), "byName");
        assertEquals(defs.get(0).getSpec(), "-lower(name)", "the spec stays unparsed on the edit side");
        assertEquals(defs.get(1).getName(), "byAge");
    }

    /**
     * Soft parse (no descriptor): the annotation stays visible but the whitelist is not interpreted.
     */
    @Test
    public void softParseDoesNotInterpretTheWhitelist() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, null);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");
        assertNotNull(contents);
        assertNull(contents.getJsonField(), "soft parse: field unresolved");
        assertTrue(contents.getSortableList().isEmpty(), "no interpretation without a resolved field");
        assertTrue(contents.getComparatorDefs().isEmpty());
    }

    /**
     * Non array properties are never sortable, even with an annotation present.
     */
    @Test
    public void nonArrayPropertyIsNotSortable() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, sortableDescriptor());
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty repoName = childProperty(root, "repoName");
        assertNotNull(repoName);
        assertTrue(repoName.getSortableList().isEmpty());
    }

    /**
     * Validator: the whitelisted name without a field declaration is a WARNING with code model.sortableList;
     * the declared name is fine.
     */
    @Test
    public void validatorWarnsAboutUnknownWhitelistName() throws Exception {
        final JsonModelDescriptor desc = sortableDescriptor();
        final EditTree tree = importRepo(REPO_JSON, desc);

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        final List<EditNodeDiagnostic> warnings = result.getWarnings().stream()
                .filter(d -> SortableListValidator.CODE.equals(d.getCode())).toList();

        assertEquals(warnings.size(), 1, "exactly the unknown name is flagged: " + result.getWarnings());
        assertTrue(warnings.get(0).getMessage().contains("unknownName"), warnings.get(0).getMessage());
        assertFalse(warnings.get(0).getMessage().contains("byName'"), "the declared name is not flagged");
    }

    /**
     * Validator without the annotation: no model.sortableList diagnostics.
     */
    @Test
    public void validatorSilentWithoutAnnotation() throws Exception {
        final JsonModelDescriptor desc = sortableDescriptor();
        final EditTree tree = importRepo(REPO_JSON_NO_ANNOTATION, desc);

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getWarnings().stream().noneMatch(d -> SortableListValidator.CODE.equals(d.getCode())),
                "no whitelist annotation, no model.sortableList warnings");
    }
}
