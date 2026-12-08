/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Tests for {@link BundleDuplicator}: the plan lists the main file first (always copied) plus all
 * provider resources with -copy suggestions; duplicate copies the selected files, rewrites
 * _woodLink prefixes and _woodProviders synonym/filename pairs inside the copies, opens the new
 * bundle on the new main file - and leaves the source session untouched.
 *
 * <p>Note: the temp dir prefix must not contain "bundle" - a path containing that word puts the
 * parse bundle into namespaced mode and the bare-synonym lookups fail.</p>
 *
 * @author Janusch Rentenatus
 */
public class BundleDuplicatorNGTest {

    private static Path tempDir;

    @BeforeClass
    public static void createTempDir() throws IOException {
        tempDir = Files.createTempDirectory("zzz");
    }

    @AfterClass
    public static void removeTempDir() throws IOException {
        if (tempDir != null) {
            try (var walk = Files.walk(tempDir)) {
                for (Path child : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(child);
                }
            }
        }
    }

    private static String write(Path dir, String name, String content) throws IOException {
        final Path file = dir.resolve(name);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file.toFile().getCanonicalPath().replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String provider(String synonym, String path) {
        return "{\"synonym\": \"" + synonym + "\", \"filename\": \"" + path + "\"}";
    }

    private static String box(String... lines) {
        return "\"_woodProviders\": [" + String.join(", ", lines) + "]";
    }

    /** P.json with providers subA (A.json, links dep::5) and subE (E.json); dep = B.json with id 5. */
    private static Path writeBundle(Path dir) throws IOException {
        final String b = write(dir, "B.json", "{\"shared\": {\"_woodObjectId\": \"5\", \"text\": \"B\"}}");
        final String a = write(dir, "A.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        final String e = write(dir, "E.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        write(dir, "P.json", "{" + box(provider("subA", a), provider("subE", e)) + ", \"anything\": 1}");
        return dir.resolve("P.json").toFile().getCanonicalFile().toPath();
    }

    private static List<String> providerSynonyms(EditNodeAbstract node) {
        final List<String> result = new ArrayList<>();
        collectProviders(node, result);
        return result;
    }

    private static void collectProviders(EditNodeAbstract node, List<String> out) {
        if ("_woodProviders".equals(node.getName())) {
            for (int i = 0; i < node.getChildCount(); i++) {
                final EditNodeAbstract p = node.getChildAt(i);
                for (int j = 0; j < p.getChildCount(); j++) {
                    if ("synonym".equals(p.getChildAt(j).getName())) {
                        out.add(p.getChildAt(j).getValue());
                    }
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectProviders(node.getChildAt(i), out);
        }
    }

    private static String firstLinkValue(EditNodeAbstract node) {
        if ("_woodLink".equals(node.getName())) {
            return node.getValue();
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            final String hit = firstLinkValue(node.getChildAt(i));
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    @Test
    public void planListsMainFirstThenProvidersWithCopySuggestions() throws Exception {
        final Path dir = Files.createTempDirectory(tempDir, "plan");
        final Path main = writeBundle(dir);
        final EditBundle bundle = EditBundle.open(main.toFile());
        try {
            final List<BundleDuplicator.Entry> plan = BundleDuplicator.plan(bundle);
            assertEquals(plan.size(), 4, "main + dep + subA + subE");
            assertTrue(plan.get(0).main(), "main first");
            assertTrue(plan.get(0).copy(), "main always copied");
            assertEquals(plan.get(0).sourcePath(), main.toAbsolutePath().toString());
            assertTrue(plan.get(0).newPath().endsWith("P-copy.json"), plan.get(0).newPath());
            assertEquals(plan.get(1).synonym(), "dep", "topological order: dependencies first");
            assertEquals(plan.get(1).newName(), "dep-copy");
            assertTrue(plan.get(1).newPath().endsWith("B-copy.json"), plan.get(1).newPath());
            assertEquals(plan.get(2).synonym(), "subA");
            assertEquals(plan.get(3).synonym(), "subE");
        } finally {
            bundle.close();
        }
    }

    @Test
    public void duplicateCopiesFilesRewritesReferencesAndOpensNewBundle() throws Exception {
        final Path dir = Files.createTempDirectory(tempDir, "dup");
        final Path main = writeBundle(dir);
        final Path targetDir = Files.createTempDirectory(tempDir, "dup-target");
        final EditBundle source = EditBundle.open(main.toFile());
        try {
            final List<BundleDuplicator.Entry> plan = BundleDuplicator.plan(source);
            final List<BundleDuplicator.Entry> edited = new ArrayList<>();
            for (BundleDuplicator.Entry e : plan) {
                final String newName = e.main() ? e.synonym() : e.synonym() + "2";
                final String base = new java.io.File(e.sourcePath()).getName();
                final String newPath = targetDir.resolve(e.main() ? base : base + "2")
                        .toFile().getCanonicalPath();
                edited.add(new BundleDuplicator.Entry(e.synonym(), e.main(), e.sourcePath(),
                        newName, newPath, true));
            }
            final EditBundle copy = BundleDuplicator.duplicate(source, edited);
            try {
                for (BundleDuplicator.Entry e : edited) {
                    assertTrue(new java.io.File(e.newPath()).isFile(), "copied: " + e.newPath());
                }
                assertNotNull(copy.findBySynonym("dep2"));
                assertNotNull(copy.findBySynonym("subA2"));
                assertNotNull(copy.findBySynonym("subE2"));
                assertNotNull(copy.resolveLink("dep2::5"), "cross link rerouted to the new dep synonym");
                // the copied main file lists the new provider synonyms (raw text - the edit tree
                // filters _woodProviders out of the node tree)
                final String copiedMain = Files.readString(Path.of(edited.get(0).newPath()));
                assertTrue(copiedMain.contains("\"subA2\"") && copiedMain.contains("\"subE2\""),
                        copiedMain);
                // file-level: the copied A links with the new prefix, the source file is untouched
                final String copiedA = Files.readString(Path.of(edited.stream()
                        .filter(e -> e.newName().equals("subA2")).findFirst().orElseThrow().newPath()));
                assertTrue(copiedA.contains("dep2::5"), copiedA);
                final String sourceA = Files.readString(Path.of(source.findBySynonym("subA").getOriginFile()));
                assertTrue(sourceA.contains("dep::5"), sourceA);
                assertNotNull(source.resolveLink("dep::5"), "source still resolves the old link");
            } finally {
                copy.close();
            }
        } finally {
            source.close();
        }
    }

    @Test
    public void duplicateWithoutMainCopyIsRejected() throws Exception {
        final Path dir = Files.createTempDirectory(tempDir, "nomain");
        final Path main = writeBundle(dir);
        final EditBundle source = EditBundle.open(main.toFile());
        try {
            final List<BundleDuplicator.Entry> plan = BundleDuplicator.plan(source);
            final List<BundleDuplicator.Entry> noMain = new ArrayList<>();
            for (BundleDuplicator.Entry e : plan) {
                noMain.add(new BundleDuplicator.Entry(e.synonym(), e.main(), e.sourcePath(),
                        e.newName(), e.newPath(), !e.main()));
            }
            assertThrows(IllegalArgumentException.class, () -> BundleDuplicator.duplicate(source, noMain));
        } finally {
            source.close();
        }
    }
}
