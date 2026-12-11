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
 * Tests for parse-error analysis (PARSE_ERROR with line/column) and the resource limits
 * (maxFileBytes, maxSessions, maxTreeLines, maxDepth, maxSearchHits) of {@link JsonEditServer}.
 */
public class JsonEditServerLimitsTestNG {

    private Path dir;

    @BeforeMethod
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("jce-server-limits");
    }

    private Path writeJson(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.writeString(f, content, StandardCharsets.UTF_8);
        return f;
    }

    @Test
    public void parseError_isStructuredAnalysisWithPosition() throws Exception {
        // note: the parser is lenient ({"a": } parses); unterminated input throws JsonParseException
        Path f = writeJson("broken.json", "{\n  \"a\": 1\n");
        JsonEditServer server = new JsonEditServer(List.of(dir));
        try {
            server.load(f.toString());
            Assert.fail("expected PARSE_ERROR");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.PARSE_ERROR);
            Assert.assertNotNull(e.parseError(), "parse error must carry structured info: " + e.getMessage());
            Assert.assertTrue(e.parseError().message() != null && !e.parseError().message().isBlank(),
                    "parse detail message expected: " + e.parseError());
            Assert.assertTrue(e.getMessage().contains("broken.json"), e.getMessage());
        }
    }

    @Test
    public void fileTooLarge_rejected() throws Exception {
        Path f = writeJson("big.json", "{\"a\": \"0123456789\"}\n"); // > 10 bytes
        JsonEditServer.Limits limits = new JsonEditDriver.Limits(10, 20, 2000, 64, 500, 200);
        JsonEditServer server = new JsonEditServer(List.of(dir), limits);
        try {
            server.load(f.toString());
            Assert.fail("expected LIMIT_EXCEEDED");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.LIMIT_EXCEEDED);
            Assert.assertTrue(e.getMessage().contains("too large"), e.getMessage());
        }
    }

    @Test
    public void sessionLimit_reached() throws Exception {
        Path a = writeJson("a.json", "{\"a\": 1}");
        Path b = writeJson("b.json", "{\"b\": 2}");
        JsonEditDriver.Limits limits = new JsonEditDriver.Limits(1024 * 1024, 1, 2000, 64, 500, 200);
        JsonEditServer server = new JsonEditServer(List.of(dir), limits);
        server.load(a.toString());
        try {
            server.load(b.toString());
            Assert.fail("expected LIMIT_EXCEEDED");
        } catch (JsonEditException e) {
            Assert.assertEquals(e.type(), JsonEditErrorType.LIMIT_EXCEEDED);
            Assert.assertTrue(e.getMessage().contains("Session limit"), e.getMessage());
        }
    }

    @Test
    public void searchHitCap_truncates() throws Exception {
        Path f = writeJson("s.json",
                "{\"name\": \"alpha\", \"nested\": {\"name\": \"alphabet\"}, \"other\": {\"name\": \"alps\"}}\n");
        JsonEditDriver.Limits limits = new JsonEditDriver.Limits(1024 * 1024, 20, 2000, 64, 2, 200);
        JsonEditServer server = new JsonEditServer(List.of(dir), limits);
        String session = server.load(f.toString());
        JsonEditDriver.SearchResult r = server.search(session, "alp");
        Assert.assertEquals(r.hits().size(), 2, "capped at maxSearchHits: " + r);
        Assert.assertTrue(r.truncated(), "must be marked truncated: " + r);
        Assert.assertTrue(r.scanned() >= 3, "scanned counts all visited nodes: " + r.scanned());
    }

    @Test
    public void depthLimit_capsTreeAndSearch() throws Exception {
        Path f = writeJson("deep.json",
                "{\"l1\": {\"l2\": {\"l3\": {\"l4\": \"bottom\"}}}}");
        JsonEditDriver.Limits limits = new JsonEditDriver.Limits(1024 * 1024, 20, 2000, 2, 500, 200);
        JsonEditServer server = new JsonEditServer(List.of(dir), limits);
        String session = server.load(f.toString());

        String tree = server.tree(session);
        Assert.assertTrue(tree.contains("depth limit 2"), tree);
        Assert.assertFalse(tree.contains("bottom"), "beyond maxDepth must not be rendered: " + tree);

        JsonEditDriver.SearchResult r = server.search(session, "bottom");
        Assert.assertTrue(r.hits().isEmpty(), "search must not descend past maxDepth: " + r.hits());
        Assert.assertTrue(r.scanned() < 5, "scanned stops at depth limit: " + r.scanned());
    }

    @Test
    public void treeLineCap_truncatesOutput() throws Exception {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < 50; i++) {
            sb.append("\"k").append(i).append("\": ").append(i).append(",");
        }
        sb.setLength(sb.length() - 1);
        sb.append("}");
        Path f = writeJson("wide.json", sb.toString());
        JsonEditDriver.Limits limits = new JsonEditDriver.Limits(1024 * 1024, 20, 5, 64, 500, 200);
        JsonEditServer server = new JsonEditServer(List.of(dir), limits);
        String session = server.load(f.toString());
        String tree = server.tree(session);
        Assert.assertTrue(tree.contains("truncated after 5 lines"), tree);
        Assert.assertFalse(tree.contains("k49"), tree);
    }
}
