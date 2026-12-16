/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available
 * under the terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import de.jare.jsoncasted.io.JsonParseException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * The session clamp of docs/concepts/JSON_BUNDLE.md (jsonCasted) (docs/working/PLAN_JsonBundle.md (jsonCasted) phase 3): EditBundle converts every
 * resource of ONE JsonBundle load exactly once into an EditTree - B exists as a single EditTree shared by
 * the A and E sides. Fixtures: the A/E/B constellation of the registry tests (temp files).
 *
 * @author Janusch Rentenatus
 */
public class EditBundleNGTest {

    private static Path tempDir;

    @BeforeClass
    public static void createTempDir() throws IOException {
        tempDir = Files.createTempDirectory("editbundle-session");
    }

    @AfterClass
    public static void removeTempDir() throws IOException {
        if (tempDir != null) {
            try (var walk = Files.walk(tempDir)) {
                for (Path child : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(child);
                }
            }
        }
    }

    private static String write(String name, String content) throws IOException {
        final Path file = tempDir.resolve(name);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file.toAbsolutePath().toString();
    }

    private static String escaped(String path) {
        return path.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String box(String... lines) {
        return "\"_woodProviders\": [" + String.join(", ", lines) + "]";
    }

    private static String provider(String synonym, String path) {
        return "{\"synonym\": \"" + synonym + "\", \"filename\": \"" + escaped(path) + "\"}";
    }

    /**
     * The classic constellation: A and E both reference B under the same synonym dep; the main P references
     * A and E.
     */
    private void buildSharedFixture() throws IOException {
        final String b = write("B.json", "{\"shared\": {\"_woodObjectId\": \"5\", \"text\": \"B\"}}");
        final String a = write("A.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        final String e = write("E.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        write("P.json", "{" + box(provider("subA", a), provider("subE", e)) + ", \"anything\": 1}");
    }

    @Test
    public void openConvertsEachResourceExactlyOnce() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());

        assertNotNull(bundle.getMainTree(), "the main tree exists");
        assertEquals(bundle.getSortedSynonyms().size(), 4, "self, subA, subE, dep");
        assertNotNull(bundle.findBySynonym("subA"), "A converted once, findable");
        assertNotNull(bundle.findBySynonym("dep"), "B converted once, findable");
        bundle.close();
    }

    @Test(dependsOnMethods = "openConvertsEachResourceExactlyOnce")
    public void bIsOneEditTreeForBothConsumers() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());

        final EditTree bTree = bundle.findBySynonym("dep");
        assertNotNull(bTree, "B's tree exists");
        final File bFile = new File(bTree.getOriginFile());
        assertSame(bundle.findByPath(bFile.getCanonicalPath()), bTree,
                "B == B' on the session side too - one EditTree shared by A and E");
        bundle.close();
    }

    /**
     * Acceptance test of CONCEPT_ModelEditor.md §5 "bundle sessions drop layer 1": after open, no tree
     * holds the parse DOM (sidecar base only), yet the session truth is complete - synonyms, the
     * dependents graph, cross-tab link resolution and saving all work on the edit layer alone. The
     * base DOM is only re-parsed lazily when a merge asks for it (the allowed getBaseSnapshot path).
     */
    @Test(dependsOnMethods = "bIsOneEditTreeForBothConsumers")
    public void sessionDropsLayerOneButKeepsSessionTruth() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());

        for (final EditTree tree : new EditTree[]{bundle.getMainTree(),
            bundle.findBySynonym("subA"), bundle.findBySynonym("subE"),
            bundle.findBySynonym("dep")}) {
            assertFalse(tree.hasInMemoryBaseSnapshot(),
                    "layer 1 dropped: no parse DOM held in heap after open");
            assertNotNull(tree.getOriginFile(), "the origin file is known on the edit layer");
            assertTrue(tree.hasBaseSnapshot(), "the sidecar base exists for a later 3-way merge");
            assertFalse(tree.isEdited(), "the fresh conversion is CLEAN");
            assertTrue(tree.isCurrent(), "and CURRENT - the adopted fingerprint matches the file");
        }

        assertEquals(bundle.getSortedSynonyms().size(), 4, "self, subA, subE, dep - captured at open");
        assertTrue(bundle.getDependents("dep").contains("subA")
                && bundle.getDependents("dep").contains("subE"), "dependents graph captured: A and E reference dep");
        assertTrue(bundle.getDependents("subA").contains("self"), "the main references subA");

        final EditNodeAbstract hit = bundle.resolveLink("dep::5");
        assertNotNull(hit, "cross-tab link resolution works without the parse layer");
        assertSame(bundle.findBySynonym("dep").getLinkingSet().getUnmodifiableObjectIdMap().get("dep::5"), hit);

        // the merge path is still there: lazy re-parse of the sidecar on demand only
        final EditTree bTree = bundle.findBySynonym("dep");
        assertNotNull(bTree.getBaseSnapshot(), "merge base materializes lazily from the sidecar");
        assertEquals(new File(bTree.getBaseSnapshot().getResourceFile()).getCanonicalPath(),
                new File(bTree.getOriginFile()).getCanonicalPath(), "the re-parsed base reports the ORIGIN file");

        // saving works on the edit layer alone
        final File out = tempDir.resolve("P-saved.json").toFile();
        EditTreeWriter.toJsonFile(out, bundle.getMainTree());
        assertTrue(out.isFile() && out.length() > 0, "the main tree saves from the edit layer alone");
        bundle.close();
    }

    @Test(dependsOnMethods = "sessionDropsLayerOneButKeepsSessionTruth")
    public void editOnOneTreeIsTheEditTextsOwnState() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());

        for (final EditTree tree : new EditTree[]{bundle.getMainTree(),
            bundle.findBySynonym("subA"), bundle.findBySynonym("subE"),
            bundle.findBySynonym("dep")}) {
            assertFalse(tree.isEdited(), "nothing touched - CLEAN");
            assertTrue(tree.isCurrent(), "no file changed - CURRENT");
        }
        bundle.close();
    }

    @Test(dependsOnMethods = "editOnOneTreeIsTheEditTextsOwnState")
    public void closedSessionRefusesAccess() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());
        bundle.close();

        try {
            bundle.findBySynonym("dep");
            fail("a closed session must refuse registry access");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("closed"));
        }
    }

    @Test(dependsOnMethods = "closedSessionRefusesAccess")
    public void crossTabLinkResolutionFindsTheSharedNode() throws IOException, JsonParseException {
        buildSharedFixture();
        final EditBundle bundle = EditBundle.open(tempDir.resolve("P.json").toFile());

        // the A side resolves dep::5 - which lives in B's SHARED tree
        final EditNodeAbstract hit = bundle.resolveLink("dep::5");
        assertNotNull(hit, "the bundle-wide resolution must find the wood id across the tree border");
        final EditTree bTree = bundle.findBySynonym("dep");
        assertSame(bTree.getLinkingSet().getUnmodifiableObjectIdMap().get("dep::5"), hit,
                "the hit IS B's tree's registered identity - the shared instance, not a copy");

        // misses stay misses
        assertNull(bundle.resolveLink("nosuch::1"), "unknown links resolve to null");
        bundle.close();
    }

    /**
     * A sub resource without its own _woodModel is parsed with the bundle's model (the main's
     * descriptor) - every sub of the bundle opens typed like the main, not "without semantics".
     */
    @Test
    public void subResourceWithoutOwnModelAdoptsBundleModel() throws Exception {
        final String model = write("model.json",
                "{\"modelName\":\"M\",\"rootNodeCast\":\"Person\",\"describedTypes\":{\"Person\":{\"typeName\":\"Person\",\"fields\":[]}}}");
        write("main.json", "{\"_woodModel\":{\"fileName\":\"" + escaped(model) + "\"},"
                + "\"_woodProviders\":[{\"synonym\":\"sub\",\"filename\":\"sub.json\"}]}");
        write("sub.json", "{\"a\": 1}");

        final EditBundle bundle = EditBundle.open(tempDir.resolve("main.json").toFile());
        try {
            final EditTree main = bundle.getMainTree();
            final EditTree sub = bundle.findBySynonym("sub");
            assertNotNull(main.getJsonModelDescriptor(), "the main carries the model");
            assertNotNull(sub, "sub resource registered");
            assertSame(sub.getJsonModelDescriptor(), main.getJsonModelDescriptor(),
                    "the sub without own _woodModel is parsed with the bundle's model");
            assertEquals(sub.getJsonModelDescriptor().getModelName(), "M");
        } finally {
            bundle.close();
        }
    }

    /**
     * A sub JSON opened DIRECTLY (fromJsonFile, no bundle session) still gets semantics: the file
     * sits in a bundle folder, so the bundle's model (the main's _woodModel description) is adopted.
     */
    @Test
    public void directlyOpenedSubFileAdoptsEnclosingBundleModel() throws Exception {
        final String model = write("model.json",
                "{\"modelName\":\"M\",\"rootNodeCast\":\"Person\",\"describedTypes\":{\"Person\":{\"typeName\":\"Person\",\"fields\":[]}}}");
        write("main.json", "{\"_woodModel\":{\"fileName\":\"" + escaped(model) + "\"},"
                + "\"_woodProviders\":[{\"synonym\":\"sub\",\"filename\":\"sub.json\"}]}");
        final String sub = write("sub.json", "{\"a\": 1}");
        // the bundle descriptor makes the folder a bundle
        final de.jare.jsoncasted.project.ProjectFileService service =
                new de.jare.jsoncasted.project.ProjectFileService();
        service.saveBundleDescriptor(tempDir.toFile(),
                new de.jare.jsoncasted.project.BundleDescriptor("testbundle", "main.json"));

        final EditTree tree = JsonTreeConverter.fromJsonFile(new java.io.File(sub));
        assertNotNull(tree.getJsonModelDescriptor(),
                "a file inside a bundle folder is parsed with the bundle's model even opened directly");
        assertEquals(tree.getJsonModelDescriptor().getModelName(), "M");
        assertEquals(((EditNodeObject) tree.getRoot()).getCastName(), "Person",
                "the adopted model also types the root like a _woodModel declared in the file itself");
        assertNotNull(tree.getRootType(), "root type is wired for the parser's root fallback");
    }

    @Test
    public void subOpenedAsSessionMainAdoptsBundleModel() throws Exception {
        final java.nio.file.Path dir = java.nio.file.Files.createDirectory(tempDir.resolve("b2"));
        final String model = dir.resolve("model.json").toAbsolutePath().toString();
        Files.write(dir.resolve("model.json"),
                "{\"modelName\":\"M2\",\"rootNodeCast\":\"Person\",\"describedTypes\":{\"Person\":{\"typeName\":\"Person\",\"fields\":[]}}}"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("main.json"),
                ("{\"_woodModel\":{\"fileName\":\"" + escaped(model) + "\"},"
                        + "\"_woodProviders\":[{\"synonym\":\"sub\",\"filename\":\"sub.json\"}]}")
                        .getBytes(StandardCharsets.UTF_8));
        final String sub = dir.resolve("sub.json").toAbsolutePath().toString();
        Files.write(dir.resolve("sub.json"), "{\"a\": 1}".getBytes(StandardCharsets.UTF_8));
        final de.jare.jsoncasted.project.ProjectFileService service =
                new de.jare.jsoncasted.project.ProjectFileService();
        service.saveBundleDescriptor(dir.toFile(),
                new de.jare.jsoncasted.project.BundleDescriptor("b2", "main.json"));

        final EditBundle bundle = EditBundle.open(new File(sub));
        try {
            assertEquals(bundle.getMainTree().getOriginFile(), new File(sub).getAbsolutePath());
            assertNotNull(bundle.getMainTree().getJsonModelDescriptor(),
                    "a sub opened as the session main is parsed with the bundle's model");
            assertEquals(bundle.getMainTree().getJsonModelDescriptor().getModelName(), "M2");
            assertEquals(((EditNodeObject) bundle.getMainTree().getRoot()).getCastName(), "Person",
                    "the adopted bundle model also types the root of a sub opened as session main");
            assertNotNull(bundle.getMainTree().getRootType(), "root type is wired");
        } finally {
            bundle.close();
        }
    }
}
