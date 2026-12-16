/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core.validation;

import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.editor.core.EditNodeObject;
import de.jare.jsoncasted.editor.core.EditNodeProperty;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNodeType;
import de.jare.jsoncasted.lang.JsonResource;
import de.jare.jsoncasted.model.JsonTypeVisibility;
import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.model.descriptor.JsonTypeDescriptor;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * External ghost types in the editor (dependent-models.md §11): an object node whose type is external (a PUBLIC
 * import served as ghost) must be a link stub, never embedded inline - the validator warns with
 * {@code model.externalType.embedded}. A link reference stub of an external type is the correct form.
 *
 * @author Janusch Rentenatus
 */
public class ExternalTypeEmbeddingNGTest {

    private static final String ROOT_JSON = "{\n"
            + "  \"_woodObjectId\": \"1\",\n"
            + "  \"name\": \"root\"\n"
            + "}\n";

    private static JsonModelDescriptor descriptor() {
        final JsonModelDescriptor desc = new JsonModelDescriptor("externalEmbeddingTest");
        // a ghost as served by the import fallback: PUBLIC + external
        desc.addType(new JsonTypeDescriptor("Tarif")
                .withNodeType(JsonNodeType.OBJECT)
                .withVisibility(JsonTypeVisibility.PUBLIC)
                .withOrigin(de.jare.jsoncasted.model.JsonTypeOrigin.EXTERNAL));
        return desc;
    }

    private static EditTree importTree(JsonModelDescriptor desc) throws Exception {
        final JsonResource resource = JsonParserService.parse(ROOT_JSON, JsonDebugLevel.SIMPLE);
        final EditTree tree = JsonTreeConverter.convertRessourceToEditTree(resource, "root");
        tree.setJsonModelDescriptor(desc);
        return tree;
    }

    /**
     * An inline object of an external type is an embedding - WARNING.
     */
    @Test
    public void testEmbeddedExternalObjectWarns() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("tarife");
        tree.addChild(tree.getRoot(), holder);

        final EditNodeObject embedded = new EditNodeObject("Tarif"); // resolves to the external ghost
        tree.addChild(holder, embedded);
        assertNotNull(embedded.getJsonType());
        assertTrue(embedded.getJsonType().isExternal());
        assertNull(embedded.getObjektId(), "an external ghost gets no birth id in B - it is linked, not owned");

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getWarnings().stream().anyMatch(d -> ExternalTypeEmbeddingValidator.CODE.equals(d.getCode())),
                "an embedded external object must warn: " + result.getWarnings());
        assertTrue(result.getErrors().stream().noneMatch(
                d -> de.jare.jsoncasted.editor.core.validation.PublicTypeWoodIdValidator.CODE.equals(d.getCode())),
                "an external ghost must not trigger the missing-id error: " + result.getErrors());
    }

    /**
     * A link stub of an external type is the correct form - no warning.
     */
    @Test
    public void testLinkStubOfExternalTypeIsFine() throws Exception {
        final JsonModelDescriptor desc = descriptor();
        final EditTree tree = importTree(desc);
        final EditNodeProperty holder = new EditNodeProperty("tarife");
        tree.addChild(tree.getRoot(), holder);

        final EditNodeObject stub = new EditNodeObject("Tarif");
        stub.setLinkTarget("a::5");
        tree.addChild(holder, stub);

        final EditValidationResult result = new EditValidationRunner().validate(tree, desc);
        assertTrue(result.getWarnings().stream().noneMatch(d -> ExternalTypeEmbeddingValidator.CODE.equals(d.getCode())),
                "a link stub must not warn as embedded: " + result.getWarnings());
    }

}
