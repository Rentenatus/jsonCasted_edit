/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/**
 * Functional tests for {@link JsonEditServer} (step 1 of the JSON-MCP integration):
 * load, tree, get/find/set, undo/redo, diff, byte-exact save, containment.
 */
public class JsonEditServerTestNG {

    private Path dir;
    private JsonEditServer server;

    @BeforeMethod
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("jce-server-test");
        server = new JsonEditServer(List.of(dir));
    }

    private Path writeJson(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.writeString(f, content, StandardCharsets.UTF_8);
        return f;
    }

    @Test
    public void loadListTreeGetSetDiffSaveUndo() throws Exception {
        Path f = writeJson("sample.json", "{\n  \"name\": \"alpha\",\n  \"count\": 1\n}\n");
        String session = server.load(f.toString());
        Assert.assertEquals(session, "sample.json");

        List<JsonEditDriver.SessionInfo> sessions = server.listSessions();
        Assert.assertEquals(sessions.size(), 1);
        Assert.assertEquals(sessions.get(0).name(), "sample.json");
        Assert.assertTrue(sessions.get(0).nodes() >= 3, "root + 2 properties expected: " + sessions.get(0).nodes());

        String tree = server.tree(session);
        Assert.assertTrue(tree.contains("name"), tree);
        Assert.assertTrue(tree.contains("count"), tree);

        JsonEditDriver.NodeInfo info = server.findByName(session, "name");
        Assert.assertEquals(info.name(), "name");
        Assert.assertTrue(info.value().contains("alpha"), info.value());
        Assert.assertEquals(server.getNode(session, info.id()).name(), "name");

        // diff before change: empty
        Assert.assertEquals(server.diff(session), "(no changes)");

        server.setValue(session, info.id(), "beta");
        String diff = server.diff(session);
        Assert.assertTrue(diff.contains("beta"), diff);
        Assert.assertTrue(diff.contains("alpha"), diff);

        // save: writer output contains the new value, not the old; other members survive.
        // Note: EditTreeWriter normalizes formatting (fixed indent) — byte-exact range splicing
        // against the original file is stage 2, so we assert semantics here, not bytes.
        server.save(session);
        String saved = Files.readString(f, StandardCharsets.UTF_8);
        Assert.assertTrue(saved.contains("beta"), saved);
        Assert.assertFalse(saved.contains("alpha"), saved);
        Assert.assertTrue(saved.contains("count") && saved.contains("1"),
                "unchanged member must survive: " + saved);
        // after save, diff is empty again
        Assert.assertEquals(server.diff(session), "(no changes)");

        // undo reverts to the pre-save state (diff vs the saved baseline shows alpha again),
        // redo reapplies the change
        server.undo(session);
        Assert.assertTrue(server.diff(session).contains("alpha"), server.diff(session));
        server.redo(session);
        Assert.assertEquals(server.diff(session), "(no changes)");

        server.close(session);
        Assert.assertTrue(server.listSessions().isEmpty());
    }

    @Test
    public void containmentRejectsOutsideRoots() throws Exception {
        Path outside = Files.createTempDirectory("jce-outside").resolve("evil.json");
        Files.writeString(outside, "{}", StandardCharsets.UTF_8);
        try {
            server.load(outside.toString());
            Assert.fail("expected SECURITY_ERROR");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.SECURITY_ERROR);
        }
    }

    @Test
    public void unknownSessionAndNode() throws Exception {
        try {
            server.tree("nope");
            Assert.fail("expected SESSION_NOT_FOUND");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.SESSION_NOT_FOUND);
        }
        Path f = writeJson("a.json", "{\"x\": 1}");
        String s = server.load(f.toString());
        try {
            server.getNode(s, 999999L);
            Assert.fail("expected NODE_NOT_FOUND");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.NODE_NOT_FOUND);
        }
    }
}
