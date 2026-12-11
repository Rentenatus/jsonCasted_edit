/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available
 * under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.io.JsonParseException;
import de.jare.jsoncasted.project.BundleDescriptor;
import de.jare.jsoncasted.project.BundleImport;
import de.jare.jsoncasted.project.BundleImportResolver;
import de.jare.jsoncasted.project.BundleResolver;
import de.jare.jsoncasted.project.ProjectFileService;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/**
 * Regression tests of the import wiring on the edit layer (concept WoodJsonJack
 * CONCEPT_ProjectImports.md, PLAN_ProjectImports.md phase 2): {@link EditBundle#open(File,
 * BundleResolver)} converts every registered resource - the own bundle's files AND the
 * import-wired foreign ones - exactly once into a shared {@link EditTree}, so a cross-bundle
 * {@code bundleName::id} link resolves through {@link EditBundle#resolveLink(String)}.
 * Unresolved imports arrive as warnings, never as load failures; the legacy open lane stays
 * byte-identical (no resolver, no wiring).
 *
 * @author Janusch Rentenatus
 */
public class EditBundleImportWiringNGTest {

    private static final ProjectFileService SERVICE = new ProjectFileService();

    private Path tempRoot;
    private File projectRoot;
    private BundleResolver resolver;
    private EditBundle bundle;

    @BeforeMethod
    public void setUp() throws IOException {
        tempRoot = Files.createTempDirectory("editbundle-imports");
        projectRoot = tempRoot.resolve("myproject").toFile();
        final File repositoryRoot = tempRoot.resolve("repository").toFile();
        assertTrue(projectRoot.mkdirs());
        assertTrue(repositoryRoot.mkdirs());
        write("myproject/.wood/project.json", "{\n  \"name\": \"myproject\",\n  \"roots\": [\n"
                + "    { \"name\": \"json\", \"type\": \"json\", \"path\": \"./json\" }\n"
                + "  ]\n}\n");
        resolver = new BundleImportResolver(repositoryRoot).forProject(projectRoot);
    }

    @AfterMethod
    public void tearDown() throws IOException {
        if (bundle != null) {
            bundle.close();
            bundle = null;
        }
        if (tempRoot != null) {
            try (var walk = Files.walk(tempRoot)) {
                for (Path child : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(child);
                }
            }
        }
    }

    /**
     * The core wiring: the import resolves, the imported bundle's main converts into its own
     * shared tree (answering to the bundle name), and the cross-bundle link base::7 resolves into
     * that tree.
     */
    @Test
    public void testResolverOpenConvertsImportedTreeAndResolvesLink() throws IOException, JsonParseException {
        newBundle("myproject/json/base", "base", null, "base.json",
                "{\"shared\": {\"_woodObjectId\": \"7\", \"text\": \"B\"}}");
        final File app = newBundle("myproject/json/app", "app",
                new BundleImport("base", null, "json/base", null), "app.json",
                "{\"_woodObjectId\": \"1\", \"ref\": {\"_woodLink\": \"base::7\"}}");

        bundle = EditBundle.open(new File(app, "app.json"), resolver);

        final EditTree importedTree = bundle.findBySynonym("base");
        assertNotNull(importedTree, "the imported main converted into its own shared tree");
        assertTrue(bundle.getWarnings().isEmpty(), "clean wiring: " + bundle.getWarnings());
        final EditNodeAbstract linkTarget = bundle.resolveLink("base::7");
        assertNotNull(linkTarget, "the cross-bundle link resolves into the imported tree");
        assertEquals(linkTarget.getObjektId(), "7", "the link resolves to the object with the Wood ID 7");
    }

    /**
     * Unresolved stays soft on the edit layer too: the session opens, the warning carries the
     * guidance, the link dangles (resolveLink returns null).
     */
    @Test
    public void testUnresolvedImportWarnsAndLinkDangles() throws IOException, JsonParseException {
        final File app = newBundle("myproject/json/app", "app",
                new BundleImport("ghost", null, null, "9.9"), "app.json",
                "{\"_woodObjectId\": \"1\", \"ref\": {\"_woodLink\": \"ghost::7\"}}");

        bundle = EditBundle.open(new File(app, "app.json"), resolver);

        assertNull(bundle.findBySynonym("ghost"), "nothing converted for the ghost");
        assertEquals(bundle.getWarnings().size(), 1);
        assertTrue(bundle.getWarnings().get(0).contains("Unresolved import 'ghost'"),
                bundle.getWarnings().get(0));
        assertNull(bundle.resolveLink("ghost::7"), "the dangling link resolves to nothing");
    }

    /**
     * The legacy lane is untouched: without a resolver no imports are read, the imported file
     * stays out of the session, the link dangles - byte-identical to the pre-import behavior.
     */
    @Test
    public void testLegacyOpenWithoutResolverIgnoresImports() throws IOException, JsonParseException {
        newBundle("myproject/json/base", "base", null, "base.json",
                "{\"shared\": {\"_woodObjectId\": \"7\", \"text\": \"B\"}}");
        final File app = newBundle("myproject/json/app", "app",
                new BundleImport("base", null, "json/base", null), "app.json",
                "{\"_woodObjectId\": \"1\", \"ref\": {\"_woodLink\": \"base::7\"}}");

        bundle = EditBundle.open(new File(app, "app.json"));

        assertNull(bundle.findBySynonym("base"), "no resolver - no wiring, no imported tree");
        assertTrue(bundle.getWarnings().isEmpty(), "the legacy lane reads no imports at all");
        assertNull(bundle.resolveLink("base::7"));
    }

    //
    // helpers
    //

    private File newBundle(String relativePath, String name, BundleImport importEntry,
            String mainFile, String mainContent) throws IOException {
        final File folder = tempRoot.resolve(relativePath).toFile();
        assertTrue(folder.mkdirs(), "fixture folder: " + relativePath);
        write(relativePath + "/" + mainFile, mainContent);
        final BundleDescriptor descriptor = new BundleDescriptor(name, mainFile);
        if (importEntry != null) {
            descriptor.getImports().add(importEntry);
        }
        try {
            SERVICE.saveBundleDescriptor(folder, descriptor);
        } catch (Exception e) {
            throw new IOException("fixture failed: " + e.getMessage(), e);
        }
        return folder;
    }

    private void write(String relative, String content) throws IOException {
        final Path file = tempRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

}
