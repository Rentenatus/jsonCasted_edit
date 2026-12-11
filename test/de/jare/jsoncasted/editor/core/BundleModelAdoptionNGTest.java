/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.model.descriptor.JsonModelDescriptor;
import de.jare.jsoncasted.project.WoodProjectDefinition;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.testng.Assert.*;
import static de.jare.jsoncasted.editor.EditTreeTestSupport.*;
import org.testng.annotations.Test;

/**
 * Tests of the bundle model adoption (JsonTreeConverter.adoptBundleDescriptorIfBundleFile): a file named
 * {@code .woodbundle.json} is the bundle document - there is no model file on disk for it, so the tree gets
 * the in-memory bundle model of {@link WoodProjectDefinition} (its bundleRoot, generated via describe()).
 * The descriptor file opens typed (name/main/files/imports) instead of "without semantics". A plain JSON
 * file keeps the soft parse (descriptor null).
 *
 * @author Janusch Rentenatus
 */
public class BundleModelAdoptionNGTest {

    private static final String BUNDLE_DOC_JSON = "{\n"
            + "  \"name\": \"config1\",\n"
            + "  \"main\": \"config1.json\",\n"
            + "  \"files\": [\"config1.json\"]\n"
            + "}\n";

    /**
     * A .woodbundle.json opened on its own is adopted by the in-memory bundle model: descriptor set
     * (model WoodProject), root bound to the BundleDescriptor type, no description file path.
     */
    @Test
    public void bundleDocumentIsParsedWithInMemoryBundleModel() throws Exception {
        final Path dir = Files.createTempDirectory("zzz-bundleadopt");
        final Path doc = dir.resolve(".woodbundle.json");
        Files.writeString(doc, BUNDLE_DOC_JSON, StandardCharsets.UTF_8);

        final EditTree tree = JsonTreeConverter.fromJsonFile(doc.toFile());
        final JsonModelDescriptor descriptor = tree.getJsonModelDescriptor();
        assertNotNull(descriptor, "a bundle document must get the in-memory bundle model");
        assertEquals(descriptor.getModelName(), "WoodProject");
        assertNull(tree.getDescriptionFilePath(), "no description file exists for the bundle document");

        waitForParser(tree);
        final EditNodeAbstract root = tree.getRoot();
        assertTrue(root instanceof EditNodeObject);
        assertEquals(((EditNodeObject) root).getCastName(),
                WoodProjectDefinition.getInstance().getBundleRoot().getcName(),
                "the root binds to the bundle root type (BundleDescriptor)");
        assertNotNull(descriptor.getType(WoodProjectDefinition.getInstance().getBundleRoot().getcName()),
                "the bundle root type is described");
    }

    /**
     * A plain JSON file next to the bundle document keeps the soft parse - only .woodbundle.json adopts.
     */
    @Test
    public void plainJsonFileKeepsSoftParse() throws Exception {
        final Path dir = Files.createTempDirectory("zzz-bundleadopt2");
        final Path plain = dir.resolve("config1.json");
        Files.writeString(plain, "{\"a\": 1}", StandardCharsets.UTF_8);

        final EditTree tree = JsonTreeConverter.fromJsonFile(plain.toFile());
        assertNull(tree.getJsonModelDescriptor(), "a plain instance file carries no model");
    }
}
