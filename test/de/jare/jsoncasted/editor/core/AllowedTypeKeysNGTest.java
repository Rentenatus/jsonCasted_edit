/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.core.validation.AllowedTypeKeysValidator;
import de.jare.jsoncasted.editor.core.validation.EditNodeDiagnostic;
import de.jare.jsoncasted.editor.core.validation.EditValidationResult;
import de.jare.jsoncasted.editor.core.validation.EditValidationRunner;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonCollectionType;
import de.jare.jsoncasted.model.descriptor.JsonFieldDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import de.jare.jsoncasted.model.item.JsonAnnotation;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests for the repository restriction annotation {@code @allowedTypeKeys} (repositories-konzept.md):
 * the annotation is read as derived edit information ({@link EditNodeObject#getAnnotationValues},
 * {@link EditNodeProperty#getAllowedTypeKeys}), the hard edit advisor filters collection rows by it, and the
 * {@link AllowedTypeKeysValidator} flags disallowed elements - only in hard parse mode (resolved field,
 * element type root Object), while typed collections like subRepos stay unrestricted.
 *
 * @author Janusch Rentenatus
 */
public class AllowedTypeKeysNGTest {

    private static final String REPO_JSON = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"calcs\",\n"
            + "  \"@allowedTypeKeys\": [\"Calculator22\", \"Calculator42\"],\n"
            + "  \"contents\": [ {\"_class\": \"Calculator22\"}, {\"_class\": \"Calculator99\"} ],\n"
            + "  \"subRepos\": [ {\"_class\": \"JsonRepo\", \"repoName\": \"sub\"} ]\n"
            + "}\n";

    private static final String REPO_JSON_NO_RESTRICTION = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"calcs\",\n"
            + "  \"contents\": [ {\"_class\": \"Calculator99\"} ]\n"
            + "}\n";

    // field level form: composite key anchored at the contents field node
    private static final String REPO_JSON_FIELD_LEVEL = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"calcs\",\n"
            + "  \"@allowedTypeKeys:contents\": [\"Calculator22\"],\n"
            + "  \"contents\": [ {\"_class\": \"Calculator22\"}, {\"_class\": \"Calculator99\"} ]\n"
            + "}\n";

    // both forms: field level must win over object level
    private static final String REPO_JSON_BOTH_LEVELS = "{\n"
            + "  \"_class\": \"JsonRepo\",\n"
            + "  \"repoName\": \"calcs\",\n"
            + "  \"@allowedTypeKeys\": [\"Calculator42\"],\n"
            + "  \"@allowedTypeKeys:contents\": [\"Calculator22\"],\n"
            + "  \"contents\": [ {\"_class\": \"Calculator22\"}, {\"_class\": \"Calculator42\"} ]\n"
            + "}\n";

    private static JsonModelDescriptor repoDescriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("repoTest");
        final JsonTypeDescriptor string = new JsonTypeDescriptor("String").withPrimitive(true);
        final JsonTypeDescriptor object = new JsonTypeDescriptor("Object");
        final JsonTypeDescriptor calc22 = new JsonTypeDescriptor("Calculator22").withNodeType(JsonNodeType.OBJECT);
        final JsonTypeDescriptor calc42 = new JsonTypeDescriptor("Calculator42").withNodeType(JsonNodeType.OBJECT);
        final JsonTypeDescriptor calc99 = new JsonTypeDescriptor("Calculator99").withNodeType(JsonNodeType.OBJECT);
        object.addImplementor(calc22);
        object.addImplementor(calc42);
        object.addImplementor(calc99);
        final JsonTypeDescriptor repo = new JsonTypeDescriptor("JsonRepo")
                .withNodeType(JsonNodeType.OBJECT)
                .withAnnotations(List.of(new JsonAnnotation(AnnotationKeys.ALLOWED_TYPE_KEYS)));
        repo.addField(new JsonFieldDescriptor("repoName", "String", JsonCollectionType.NONE, false, false, null, null));
        repo.addField(new JsonFieldDescriptor("contents", "Object", JsonCollectionType.LIST, false, false, null, null));
        repo.addField(new JsonFieldDescriptor("subRepos", "JsonRepo", JsonCollectionType.LIST, false, false, null, null));
        desc.addType(string);
        desc.addType(object);
        desc.addType(calc22);
        desc.addType(calc42);
        desc.addType(calc99);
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
        waitForParser(tree);
        return tree;
    }

    private static EditNodeProperty childProperty(EditNodeObject owner, String name) {
        for (EditNode child : owner.getChildren()) {
            if (child instanceof EditNodeProperty prop && name.equals(prop.getName())) {
                return prop;
            }
        }
        return null;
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
     * The object level annotation is read as derived values: the string rows of the annotation node.
     */
    @Test
    public void annotationValuesAreReadFromTheAnnotationNode() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, repoDescriptor());
        final EditNodeObject root = (EditNodeObject) tree.getRoot();

        assertEquals(root.getAnnotationValues(AnnotationKeys.ALLOWED_TYPE_KEYS),
                List.of("Calculator22", "Calculator42"));
        assertTrue(root.getAnnotationValues("noSuchAnnotation").isEmpty());
    }

    /**
     * The restriction applies to the root-Object array (contents) but not to the typed array (subRepos).
     */
    @Test
    public void allowedTypeKeysApplyOnlyToRootObjectArrays() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, repoDescriptor());
        final EditNodeObject root = (EditNodeObject) tree.getRoot();

        final EditNodeProperty contents = childProperty(root, "contents");
        final EditNodeProperty subRepos = childProperty(root, "subRepos");
        assertNotNull(contents);
        assertNotNull(subRepos);
        assertNotNull(contents.getJsonField(), "hard parse: contents must be resolved");

        assertEquals(contents.getAllowedTypeKeys(), List.of("Calculator22", "Calculator42"),
                "contents (element type Object) is restricted by @allowedTypeKeys");
        assertTrue(subRepos.getAllowedTypeKeys().isEmpty(),
                "subRepos (element type JsonRepo) is not restricted");
    }

    /**
     * Soft parse (no descriptor, unresolved field): the annotation stays visible but is not interpreted.
     */
    @Test
    public void softParseDoesNotInterpretTheRestriction() throws Exception {
        final EditTree tree = importRepo(REPO_JSON, null);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();

        assertEquals(root.getAnnotationValues(AnnotationKeys.ALLOWED_TYPE_KEYS),
                List.of("Calculator22", "Calculator42"), "the annotation itself stays readable");
        final EditNodeProperty contents = childProperty(root, "contents");
        assertNotNull(contents);
        assertNull(contents.getJsonField(), "soft parse: field unresolved");
        assertTrue(contents.getAllowedTypeKeys().isEmpty(), "no interpretation without a resolved field");
    }

    /**
     * Hard edit advisor: collection rows are filtered to the allowed type keys.
     */
    @Test
    public void advisorFiltersCollectionRowsByRestriction() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON, desc);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");

        final List<String> labels = HardEditAdvisor.permissibleChildren(contents, desc).stream()
                .map(HardEditAdvisor.ChildProposal::getLabel).toList();

        assertTrue(labels.contains("row (Calculator22)"), labels.toString());
        assertTrue(labels.contains("row (Calculator42)"), labels.toString());
        assertFalse(labels.contains("row (Calculator99)"), "disallowed implementor must not be offered: " + labels);
    }

    /**
     * Without the annotation nothing is filtered.
     */
    @Test
    public void advisorOffersAllImplementorsWithoutRestriction() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON_NO_RESTRICTION, desc);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");

        final List<String> labels = HardEditAdvisor.permissibleChildren(contents, desc).stream()
                .map(HardEditAdvisor.ChildProposal::getLabel).toList();

        assertTrue(labels.contains("row (Calculator99)"), "unrestricted: all implementors offered: " + labels);
    }

    /**
     * Validator: the Calculator99 element is an ERROR with code model.allowedTypeKeys; the subRepos element
     * (typed array, unrestricted) is not flagged.
     */
    @Test
    public void validatorFlagsDisallowedElementType() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON, desc);

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        final List<EditNodeDiagnostic> errors = result.getErrors().stream()
                .filter(d -> AllowedTypeKeysValidator.CODE.equals(d.getCode())).toList();

        assertEquals(errors.size(), 1, "exactly the Calculator99 element is flagged: " + result.getErrors());
        assertTrue(errors.get(0).getMessage().contains("Calculator99"), errors.get(0).getMessage());
        assertNotNull(errors.get(0).getSourceNode(), "the diagnostic points at the element");
    }

    /**
     * Validator without restriction annotation: no model.allowedTypeKeys diagnostics.
     */
    @Test
    public void validatorSilentWithoutRestriction() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON_NO_RESTRICTION, desc);

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getErrors().stream().noneMatch(d -> AllowedTypeKeysValidator.CODE.equals(d.getCode())),
                "no restriction annotation, no model.allowedTypeKeys errors");
    }

    /**
     * Field level form {@code "@allowedTypeKeys:contents"} (composite key, anchored under the contents field
     * node) restricts exactly that field.
     */
    @Test
    public void fieldLevelAnnotationRestrictsItsField() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON_FIELD_LEVEL, desc);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");
        assertNotNull(contents);

        assertEquals(contents.getAllowedTypeKeys(), List.of("Calculator22"),
                "field level form wins for its own field");
        assertTrue(root.getAnnotationValues(AnnotationKeys.ALLOWED_TYPE_KEYS).isEmpty(),
                "no object level annotation present");

        final List<String> labels = HardEditAdvisor.permissibleChildren(contents, desc).stream()
                .map(HardEditAdvisor.ChildProposal::getLabel).toList();
        assertTrue(labels.contains("row (Calculator22)"), labels.toString());
        assertFalse(labels.contains("row (Calculator99)"), labels.toString());

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        final List<EditNodeDiagnostic> errors = result.getErrors().stream()
                .filter(d -> AllowedTypeKeysValidator.CODE.equals(d.getCode())).toList();
        assertEquals(errors.size(), 1, "only Calculator99 is flagged: " + result.getErrors());
        assertTrue(errors.get(0).getMessage().contains("Calculator99"));
    }

    /**
     * Precedence: when both forms are present, the field level annotation wins over the object level one.
     */
    @Test
    public void fieldLevelWinsOverObjectLevel() throws Exception {
        final JsonModelDescriptor desc = repoDescriptor();
        final EditTree tree = importRepo(REPO_JSON_BOTH_LEVELS, desc);
        final EditNodeObject root = (EditNodeObject) tree.getRoot();
        final EditNodeProperty contents = childProperty(root, "contents");

        assertEquals(root.getAnnotationValues(AnnotationKeys.ALLOWED_TYPE_KEYS), List.of("Calculator42"),
                "object level annotation is read as such");
        assertEquals(contents.getAllowedTypeKeys(), List.of("Calculator22"),
                "field level form takes precedence for its field");

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        final List<EditNodeDiagnostic> errors = result.getErrors().stream()
                .filter(d -> AllowedTypeKeysValidator.CODE.equals(d.getCode())).toList();
        assertEquals(errors.size(), 1, "Calculator42 is flagged because field level allows only Calculator22");
        assertTrue(errors.get(0).getMessage().contains("Calculator42"));
    }
}
