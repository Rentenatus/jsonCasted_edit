/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.command.AddNodeCommand;
import de.jare.jsoncasted.editor.core.validation.EditValidationResult;
import de.jare.jsoncasted.editor.core.validation.EditValidationRunner;
import de.jare.jsoncasted.editor.core.validation.PublicTypeWoodIdValidator;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonResource;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.model.JsonTypeVisibility;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Wood id at birth for PUBLIC types in the editor (dependent-models.md §6): an object node inserted via
 * AddNodeCommand whose resolved type is explicitly PUBLIC gets a fresh numeric _woodObjectId immediately
 * (EditTree.addChild, before the linking set registration). PROTECTED types (the default) get no id.
 * The PublicTypeWoodIdValidator (code {@code model.woodId.missingOnPublicType}) flags a PUBLIC object
 * without an id as an error - phase 2 only consumes ids, it never assigns them.
 *
 * @author Janusch Rentenatus
 */
public class PublicTypeBirthIdNGTest {

    private static final String ROOT_JSON = "{\n"
            + "  \"_woodObjectId\": \"1\",\n"
            + "  \"name\": \"root\"\n"
            + "}\n";

    private static JsonModelDescriptor descriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("birthIdTest");
        final JsonTypeDescriptor tarif = new JsonTypeDescriptor("Tarif")
                .withNodeType(JsonNodeType.OBJECT)
                .withVisibility(JsonTypeVisibility.PUBLIC);
        desc.addType(tarif);
        final JsonTypeDescriptor internal = new JsonTypeDescriptor("Internal")
                .withNodeType(JsonNodeType.OBJECT); // PROTECTED default: visibility stays null
        desc.addType(internal);
        return desc;
    }

    private static EditTree importTree(JsonModelDescriptor desc) throws Exception {
        final JsonResource resource = JsonParserService.parse(ROOT_JSON, JsonDebugLevel.SIMPLE);
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(resource, "root");
        tree.setJsonModelDescriptor(desc);
        return tree;
    }

    /**
     * AddNodeCommand with a PUBLIC-typed object: the new node carries a fresh numeric wood id right after the
     * command, and the linking set knows the identity.
     */
    @Test
    public void testAddNodeCommandGivesPublicNodeBirthId() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("tarife");
        tree.addChild(tree.getRoot(), holder);

        final EditNodeObject template = new EditNodeObject("Tarif");
        new AddNodeCommand(holder, template).execute(tree, false);

        final EditNodeAbstract added = holder.getChildAt(holder.getChildCount() - 1);
        assertTrue(added instanceof EditNodeObject);
        final String id = added.getObjektId();
        assertNotNull(id, "a PUBLIC object must get its wood id at birth");
        assertTrue(id.matches("\\d+"), "the birth id is numeric: " + id);
        assertEquals(((EditNodeObject) added).getJsonType().getTypeName(), "Tarif");
        assertTrue(tree.getLinkingSet().getObjectIdMap().containsValue(added),
                "the birth id must be registered in the linking set");
    }

    /**
     * A second PUBLIC node gets the next free id - no collision with the first one.
     */
    @Test
    public void testSecondPublicNodeGetsNextFreeId() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("tarife");
        tree.addChild(tree.getRoot(), holder);

        new AddNodeCommand(holder, new EditNodeObject("Tarif")).execute(tree, false);
        new AddNodeCommand(holder, new EditNodeObject("Tarif")).execute(tree, false);

        final String first = holder.getChildAt(0).getObjektId();
        final String second = holder.getChildAt(1).getObjektId();
        assertNotNull(first);
        assertNotNull(second);
        assertNotEquals(first, second, "each PUBLIC birth gets its own id");
        assertEquals(Long.parseLong(second), Long.parseLong(first) + 1);
    }

    /**
     * Control case: a PROTECTED type (the default) is containment-inline and gets NO id at birth.
     */
    @Test
    public void testProtectedNodeGetsNoBirthId() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("internals");
        tree.addChild(tree.getRoot(), holder);

        new AddNodeCommand(holder, new EditNodeObject("Internal")).execute(tree, false);

        final EditNodeAbstract added = holder.getChildAt(holder.getChildCount() - 1);
        assertNull(added.getObjektId(),
                "a PROTECTED object is inline containment and needs no identity: " + added.getObjektId());
    }

    /**
     * A link stub of a PUBLIC type carries a linkTarget, not an own id: it gets no birth id and the validator
     * must not flag it as missing-id (review finding F2/F3).
     */
    @Test
    public void testLinkStubOfPublicTypeGetsNoIdAndNoError() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("refs");
        tree.addChild(tree.getRoot(), holder);

        final EditNodeObject stub = new EditNodeObject("Tarif");
        stub.setLinkTarget("a::5");
        tree.addChild(holder, stub);

        assertNull(stub.getObjektId(), "a link stub must not get a birth id");
        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getErrors().stream().noneMatch(d -> PublicTypeWoodIdValidator.CODE.equals(d.getCode())),
                "a link stub must not be flagged as missing id: " + result.getErrors());
    }

    /**
     * The validator flags a PUBLIC object without an id as ERROR with code model.woodId.missingOnPublicType.
     * (Simulated late type resolution: the node is inserted while its type is still unknown, so no birth id
     * is assigned, and the type is attached afterwards.)
     */
    @Test
    public void testValidatorFlagsPublicObjectWithoutId() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("tarife");
        tree.addChild(tree.getRoot(), holder);

        final EditNodeObject orphan = new EditNodeObject("unknownAtBirth");
        tree.addChild(holder, orphan); // type unknown -> no birth id
        assertNull(orphan.getObjektId());
        orphan.setJsonType(desc.getType("Tarif")); // late resolution to the PUBLIC type

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getErrors().stream().anyMatch(d -> PublicTypeWoodIdValidator.CODE.equals(d.getCode())),
                "a PUBLIC object without id must be an error: " + result.getErrors());
    }

    /**
     * Once the PUBLIC object carries its (birth) id, the validator is silent; PROTECTED objects without an
     * id are fine too.
     */
    @Test
    public void testValidatorSilentWhenIdPresentOrProtected() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("mix");
        tree.addChild(tree.getRoot(), holder);

        new AddNodeCommand(holder, new EditNodeObject("Tarif")).execute(tree, false); // birth id assigned
        new AddNodeCommand(holder, new EditNodeObject("Internal")).execute(tree, false); // PROTECTED, no id

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getErrors().stream().noneMatch(d -> PublicTypeWoodIdValidator.CODE.equals(d.getCode())),
                "no missing-id error expected: " + result.getErrors());
    }

}
