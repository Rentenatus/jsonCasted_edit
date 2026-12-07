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

import de.jare.jsonconfig.def.JsonConfigDefinition;

/**
 * Tests for the step-2 server operations: subtree print ({@code tree(session, nodeId)}),
 * content search, model-descriptor load ({@code loadWithModel}) and {@code validate}.
 */
public class JsonEditServerExtrasTestNG {

    private Path dir;
    private JsonEditServer server;

    @BeforeMethod
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("jce-server-extras");
        server = new JsonEditServer(List.of(dir));
    }

    private Path writeJson(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.writeString(f, content, StandardCharsets.UTF_8);
        return f;
    }

    @Test
    public void subtreePrint_showsOnlyThatSubtree() throws Exception {
        Path f = writeJson("sample.json", "{\n  \"name\": \"alpha\",\n  \"count\": 1\n}\n");
        String session = server.load(f.toString());
        long nameId = server.findByName(session, "name").id();

        String subtree = server.tree(session, nameId);
        Assert.assertTrue(subtree.contains("name"), subtree);
        Assert.assertFalse(subtree.contains("count"), "subtree must not contain sibling members: " + subtree);

        String whole = server.tree(session);
        Assert.assertTrue(whole.contains("count"), whole);

        try {
            server.tree(session, 424242L);
            Assert.fail("expected NODE_NOT_FOUND");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.NODE_NOT_FOUND);
        }
    }

    @Test
    public void search_findsAllMatchesWithIdAndPath() throws Exception {
        Path f = writeJson("sample.json",
                "{\n  \"name\": \"alpha\",\n  \"count\": 1,\n  \"nested\": { \"name\": \"alphabet\" }\n}\n");
        String session = server.load(f.toString());

        JsonEditDriver.SearchResult result = server.search(session, "alpha");
        List<JsonEditDriver.SearchHit> hits = result.hits();
        Assert.assertEquals(hits.size(), 2, "both 'name' members contain alpha: " + hits);
        Assert.assertFalse(result.truncated());
        for (JsonEditDriver.SearchHit h : hits) {
            Assert.assertTrue(h.path().contains("name"), h.path());
            Assert.assertTrue(h.value().contains("alpha"), h.value());
        }
        // the hit for the top-level "name" carries its own id
        long topNameId = server.findByName(session, "name").id();
        Assert.assertTrue(hits.stream().anyMatch(h -> h.id() == topNameId), hits.toString());

        Assert.assertTrue(server.search(session, "count").hits().size() >= 1);
        Assert.assertTrue(server.search(session, "zzz-not-there").hits().isEmpty());
    }

    @Test
    public void loadWithModel_loadsDescriptor_andValidateUsesIt() throws Exception {
        // seed descriptor, wie im Core-Test (DescriptionRoundTripNGTest) erzeugt
        Path desc = dir.resolve("seedDescription.json");
        JsonConfigDefinition.getInstance().getDescriptor().saveAs(desc.toString());
        Assert.assertTrue(Files.size(desc) > 0);

        Path f = writeJson("config.json", "{\n  \"mainLogging\": { \"level\": \"10\", \"path\": \"./\" }\n}\n");
        String session = server.loadWithModel(f.toString(), desc.toString());

        List<JsonEditDriver.SessionInfo> sessions = server.listSessions();
        Assert.assertEquals(sessions.size(), 1);
        Assert.assertTrue(sessions.get(0).modelLoaded(), "descriptor must be attached: " + sessions.get(0));

        String validation = server.validate(session);
        Assert.assertTrue(validation.contains("model descriptor"), validation);
    }

    @Test
    public void validate_withoutModel_runsCoreValidators() throws Exception {
        Path f = writeJson("plain.json", "{\"x\": 1}\n");
        String session = server.load(f.toString());
        String validation = server.validate(session);
        Assert.assertTrue(validation.contains("core validators only"), validation);
        Assert.assertTrue(validation.contains("error(s)"), validation);
    }
}
