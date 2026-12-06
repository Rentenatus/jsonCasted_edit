/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.core;

import static org.testng.Assert.*;
import org.testng.annotations.Test;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tests for the sidecar merge base (CONCEPT_ModelEditor.md §1.1, P0 "drop the second DOM"): a plain
 * file import keeps no parsed DOM in heap - the base is a file copy (sidecar) that is re-parsed lazily
 * only when a 3-way merge/diff actually needs it. The currency axes (CURRENT/OUTDATED) work on the
 * fingerprint alone, a save refreshes the base without a re-parse, and closing releases the sidecar.
 *
 * @author Janusch Rentenatus
 */
public class LazyBaseSnapshotNGTest {

    private static File writeTempJson(String content) throws Exception {
        final File f = File.createTempFile("lazybase", ".json");
        f.deleteOnExit();
        Files.writeString(f.toPath(), content);
        return f;
    }

    /**
     * After a file import the tree has a base (sidecar on disk), the lazy materialization returns the
     * origin content - and the materialized resource reports the ORIGIN file, not the sidecar.
     */
    @Test
    public void testFileImportHasLazyBaseReportingOriginFile() throws Exception {
        final File f = writeTempJson("{\"b\":2,\"s\":\"x\"}");
        final EditTree tree = JsonTreeConverter.fromJsonFile(f);
        try {
            assertTrue(tree.hasBaseSnapshot(), "sidecar base exists after import");
            assertTrue(tree.isCurrent(), "CURRENT at import");
            final de.jare.jsoncasted.lang.JsonResource base = tree.getBaseSnapshot();
            assertNotNull(base, "lazy materialization from the sidecar works");
            assertEquals(base.getRoot().asObjectValues().get("b").asLong(), Long.valueOf(2L));
            assertEquals(base.getResourceFile(), f.getPath(), "the base reports the ORIGIN file, not the sidecar");
        } finally {
            tree.releaseBaseSnapshot();
        }
    }

    /**
     * An external change detaches the working copy (OUTDATED) via the fingerprint only; after a save
     * the base refresh needs no re-parse and the tree is CURRENT again.
     */
    @Test
    public void testExternalChangeAndSaveRefreshWithoutReparse() throws Exception {
        final File f = writeTempJson("{\"b\":2}");
        final EditTree tree = JsonTreeConverter.fromJsonFile(f);
        try {
            Files.writeString(f.toPath(), "{\"b\":3}"); // external change
            assertTrue(tree.isOutdated(), "external change -> OUTDATED");
            assertFalse(tree.isCurrent());

            // save path: write tree, then adopt the saved file as base - no parse of the saved file
            EditTreeWriter.toJsonFile(f, tree);
            tree.adoptSavedBaseFile(f);
            assertTrue(tree.isCurrent(), "after save the base refresh makes it CURRENT again");
            assertTrue(tree.hasBaseSnapshot());
            assertNotNull(tree.getBaseSnapshot(), "base still materializable lazily after save");
        } finally {
            tree.releaseBaseSnapshot();
        }
    }

    /**
     * Releasing the last reference deletes the sidecar file.
     */
    @Test
    public void testReleaseDeletesSidecarOnLastRef() throws Exception {
        final File f = writeTempJson("{\"a\":1}");
        final EditTree tree = JsonTreeConverter.fromJsonFile(f);
        final Path sidecar = de.jare.jsoncasted.project.BaseSnapshotFiles.sidecarFor(f);
        assertTrue(Files.exists(sidecar), "sidecar written at import: " + sidecar);
        tree.releaseBaseSnapshot();
        assertFalse(Files.exists(sidecar), "sidecar deleted when the last reference is released");
        assertFalse(tree.hasBaseSnapshot(), "no base after release");
    }

    /**
     * In-memory trees (no origin file) keep the parsed string resource as in-memory DOM base (no
     * sidecar) and stay CURRENT - unchanged behavior; release is a no-op then.
     */
    @Test
    public void testInMemoryTreeKeepsDomBaseAndStaysCurrent() throws Exception {
        final EditTree tree = JsonTreeConverter.fromJsonString("{\"a\":1}", "root");
        assertTrue(tree.hasBaseSnapshot(), "string import retains the DOM base");
        assertNotNull(tree.getBaseSnapshot());
        assertNull(tree.getOriginFile(), "no origin file for a string import");
        assertTrue(tree.isCurrent(), "in-memory trees cannot detach");
        tree.releaseBaseSnapshot(); // no sidecar - must be a no-op, not throw
        assertFalse(tree.hasBaseSnapshot());
    }
}
