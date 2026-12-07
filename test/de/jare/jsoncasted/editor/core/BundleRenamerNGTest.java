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
import java.util.Comparator;
import java.util.List;
import static org.testng.Assert.*;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Tests for {@link BundleRenamer}: renaming one provider item rewrites _woodLink prefixes and
 * _woodProviders synonym/filename in ALL bundle files on disk, moves the resource file when a new
 * path is given, and relabels the open session (findBySynonym/resolveLink under the new name, the
 * old name gone). The main item is refused; unknown or taken names are rejected.
 *
 * <p>Note: the temp dir prefix must not contain "bundle" (namespaced parse mode).</p>
 *
 * @author Janusch Rentenatus
 */
public class BundleRenamerNGTest {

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

    /** P.json with providers subA and subE (A.json/E.json, both link dep::5); dep = B.json with id 5. */
    private static Path writeBundle(Path dir) throws IOException {
        final String b = write(dir, "B.json", "{\"shared\": {\"_woodObjectId\": \"5\", \"text\": \"B\"}}");
        final String a = write(dir, "A.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        final String e = write(dir, "E.json", "{" + box(provider("dep", b))
                + ", \"ref\": {\"_woodLink\": \"dep::5\"}}");
        write(dir, "P.json", "{" + box(provider("subA", a), provider("subE", e)) + ", \"anything\": 1}");
        return dir.resolve("P.json").toFile().getCanonicalFile().toPath();
    }

    @Test
    public void renameRewritesAllFilesMovesFileAndRelabelsSession() throws Exception {
        final Path dir = tempDir;
        final Path main = writeBundle(dir);
        final EditBundle bundle = EditBundle.open(main.toFile());
        try {
            final String bPath = bundle.findBySynonym("dep").getOriginFile();
            final String newB = dir.resolve("B2.json").toFile().getCanonicalPath();

            BundleRenamer.rename(bundle, "dep", "dep2", newB);

            // file moved
            assertFalse(new java.io.File(bPath).exists(), "old file moved away");
            assertTrue(new java.io.File(newB).isFile(), "new file exists");
            // references rewritten in the other bundle files
            final String aText = Files.readString(dir.resolve("A.json"));
            assertTrue(aText.contains("\"dep2::5\""), aText);
            assertTrue(aText.contains("\"synonym\": \"dep2\""), aText);
            assertTrue(aText.contains(newB.replace("\\", "\\\\")), aText);
            final String pText = Files.readString(main);
            assertTrue(pText.contains("\"subA\""), "main's own provider untouched: " + pText);
            // session relabeled
            assertNull(bundle.findBySynonym("dep"), "old synonym gone");
            assertNotNull(bundle.findBySynonym("dep2"), "new synonym registered");
            assertNotNull(bundle.resolveLink("dep2::5"), "link resolves under the new name");
            assertEquals(bundle.findBySynonym("dep2").getProviderName(), "dep2");
        } finally {
            bundle.close();
        }
    }

    @Test
    public void renameWithoutNewPathKeepsFile() throws Exception {
        final Path dir = tempDir;
        final Path main = writeBundle(dir);
        final EditBundle bundle = EditBundle.open(main.toFile());
        try {
            final String bPath = bundle.findBySynonym("dep").getOriginFile();
            BundleRenamer.rename(bundle, "dep", "depX", null);
            assertTrue(new java.io.File(bPath).isFile(), "file kept in place");
            final String aText = Files.readString(dir.resolve("A.json"));
            assertTrue(aText.contains("\"depX::5\""), aText);
            assertNotNull(bundle.resolveLink("depX::5"));
        } finally {
            bundle.close();
        }
    }

    @Test
    public void renameRejectsMainUnknownAndTakenNames() throws Exception {
        final Path dir = tempDir;
        final Path main = writeBundle(dir);
        final EditBundle bundle = EditBundle.open(main.toFile());
        try {
            assertThrows("main refused", IllegalArgumentException.class, () -> BundleRenamer.rename(bundle, "self", "main2", null));
            assertThrows("unknown refused", IllegalArgumentException.class, () -> BundleRenamer.rename(bundle, "nope", "x", null));
            assertThrows("taken refused", IllegalArgumentException.class, () -> BundleRenamer.rename(bundle, "dep", "subA", null));
            assertThrows("blank refused", IllegalArgumentException.class, () -> BundleRenamer.rename(bundle, "dep", "  ", null));
            // file list: main + subA + subE + dep
            assertEquals(BundleRenamer.fileList(bundle).size(), 4, "main + subA + subE + dep");
        } finally {
            bundle.close();
        }
    }
}
