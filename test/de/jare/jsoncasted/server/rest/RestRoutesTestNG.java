/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import de.jare.jsoncasted.server.JsonEditServer;
import de.jare.jsonconfig.def.JsonConfigDefinition;

/**
 * Handler-level tests for {@link RestRoutes} (no port opened — the pure
 * {@code handle(method, path, query, body)} function), plus unit tests for
 * {@link RestAuth} and {@link RestJson}. Covers the full route table and the
 * error mapping (concept §3.2/§3.3).
 */
public class RestRoutesTestNG {

    private Path dir;
    private JsonEditServer server;
    private RestRoutes routes;

    @BeforeMethod
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("jce-rest-routes");
        server = new JsonEditServer(List.of(dir));
        routes = new RestRoutes(server);
    }

    private Path writeJson(String name, String content) throws Exception {
        Path f = dir.resolve(name);
        Files.writeString(f, content, StandardCharsets.UTF_8);
        return f;
    }

    /** Escapes a Windows path for embedding into a JSON string literal. */
    private static String esc(Path p) {
        return p.toString().replace("\\", "\\\\");
    }

    private static RestResponse call(RestRoutes routes, String method, String path) {
        return routes.handle(method, path, Map.of(), "");
    }

    private static RestResponse call(RestRoutes routes, String method, String path,
                                     Map<String, String> query, String body) {
        return routes.handle(method, path, query, body);
    }

    private static Map<String, Object> body(RestResponse r) {
        return RestJson.asObject(RestJson.parse(r.body()), "response body");
    }

    private static String createSession(RestRoutes routes, Path f) {
        RestResponse r = call(routes, "POST", "/sessions", Map.of(),
                "{\"path\": \"" + esc(f) + "\"}");
        Assert.assertEquals(r.status(), 201, r.body());
        return (String) body(r).get("id");
    }

    @Test
    public void health() {
        RestResponse r = call(routes, "GET", "/health");
        Assert.assertEquals(r.status(), 200);
        Assert.assertEquals(body(r).get("status"), "ok");
    }

    @Test
    public void fullSessionLifecycleOverRoutes() throws Exception {
        Path f = writeJson("sample.json", "{\n  \"name\": \"alpha\",\n  \"count\": 1\n}\n");
        String id = createSession(routes, f);
        Assert.assertEquals(id, "sample.json");

        RestResponse list = call(routes, "GET", "/sessions");
        Assert.assertEquals(list.status(), 200);
        Assert.assertEquals(RestJson.asList(RestJson.parse(list.body()), "sessions").size(), 1);

        RestResponse tree = call(routes, "GET", "/sessions/" + id + "/tree");
        Assert.assertEquals(tree.status(), 200);
        Assert.assertTrue(tree.body().contains("name"), tree.body());

        RestResponse find = call(routes, "GET", "/sessions/" + id + "/find", Map.of("name", "name"), "");
        Assert.assertEquals(find.status(), 200);
        long nodeId = RestJson.asLong(body(find).get("id"), "id");

        RestResponse node = call(routes, "GET", "/sessions/" + id + "/node/" + nodeId);
        Assert.assertEquals(node.status(), 200);
        Assert.assertEquals(body(node).get("name"), "name");

        // subtree via query param
        RestResponse sub = call(routes, "GET", "/sessions/" + id + "/tree",
                Map.of("nodeId", String.valueOf(nodeId)), "");
        Assert.assertEquals(sub.status(), 200);
        Assert.assertTrue(sub.body().contains("name"), sub.body());

        RestResponse search = call(routes, "GET", "/sessions/" + id + "/search", Map.of("q", "alpha"), "");
        Assert.assertEquals(search.status(), 200);
        Assert.assertTrue(search.body().contains("\"truncated\":false"), search.body());

        Assert.assertTrue(call(routes, "GET", "/sessions/" + id + "/diff").body().contains("(no changes)"));

        RestResponse edit = call(routes, "POST", "/sessions/" + id + "/edit", Map.of(),
                "{\"nodeId\": " + nodeId + ", \"value\": \"beta\"}");
        Assert.assertEquals(edit.status(), 200, edit.body());
        Assert.assertTrue(edit.body().contains("UPDATED"), edit.body());
        Assert.assertTrue(call(routes, "GET", "/sessions/" + id + "/diff").body().contains("beta"));

        Assert.assertEquals(call(routes, "POST", "/sessions/" + id + "/undo").status(), 200);
        Assert.assertTrue(call(routes, "GET", "/sessions/" + id + "/diff").body().contains("(no changes)"));
        Assert.assertEquals(call(routes, "POST", "/sessions/" + id + "/redo").status(), 200);
        Assert.assertTrue(call(routes, "GET", "/sessions/" + id + "/diff").body().contains("beta"));

        RestResponse validate = call(routes, "POST", "/sessions/" + id + "/validate");
        Assert.assertEquals(validate.status(), 200);
        Assert.assertTrue(validate.body().contains("error(s)"), validate.body());

        Assert.assertEquals(call(routes, "POST", "/sessions/" + id + "/save").status(), 200);
        Assert.assertTrue(Files.readString(f, StandardCharsets.UTF_8).contains("beta"));

        Assert.assertEquals(call(routes, "DELETE", "/sessions/" + id).status(), 200);
        Assert.assertEquals(RestJson.asList(RestJson.parse(call(routes, "GET", "/sessions").body()), "s").size(), 0);
    }

    @Test
    public void loadWithModelViaModelField() throws Exception {
        Path desc = dir.resolve("seedDescription.json");
        JsonConfigDefinition.getInstance().getDescriptor().saveAs(desc.toString());
        Assert.assertTrue(Files.size(desc) > 0);
        Path f = writeJson("config.json", "{\n  \"mainLogging\": { \"level\": \"10\", \"path\": \"./\" }\n}\n");

        RestResponse r = call(routes, "POST", "/sessions", Map.of(),
                "{\"path\": \"" + esc(f) + "\", \"model\": \"" + esc(desc) + "\"}");
        Assert.assertEquals(r.status(), 201, r.body());
        Assert.assertEquals(body(r).get("modelLoaded"), Boolean.TRUE);

        RestResponse v = call(routes, "POST", "/sessions/config.json/validate");
        Assert.assertEquals(v.status(), 200);
        Assert.assertTrue(v.body().contains("model descriptor"), v.body());
    }

    @Test
    public void errorMapping() throws Exception {
        // unknown session → 404 SESSION_NOT_FOUND
        RestResponse r = call(routes, "GET", "/sessions/nope/diff");
        Assert.assertEquals(r.status(), 404);
        Assert.assertTrue(r.body().contains("SESSION_NOT_FOUND"), r.body());

        Path f = writeJson("a.json", "{\"x\": 1}");
        String id = createSession(routes, f);

        // unknown node → 404 NODE_NOT_FOUND
        r = call(routes, "GET", "/sessions/" + id + "/node/9999");
        Assert.assertEquals(r.status(), 404);
        Assert.assertTrue(r.body().contains("NODE_NOT_FOUND"), r.body());

        // edit without nodeId → 400 INVALID_PARAMS
        r = call(routes, "POST", "/sessions/" + id + "/edit", Map.of(), "{\"value\": \"x\"}");
        Assert.assertEquals(r.status(), 400);
        Assert.assertTrue(r.body().contains("INVALID_PARAMS"), r.body());

        // malformed JSON body → 400
        r = call(routes, "POST", "/sessions/" + id + "/edit", Map.of(), "{oops");
        Assert.assertEquals(r.status(), 400, r.body());

        // unknown route → 404, unknown operation → 404
        Assert.assertEquals(call(routes, "GET", "/bogus").status(), 404);
        Assert.assertEquals(call(routes, "GET", "/sessions/" + id + "/bogus").status(), 404);

        // wrong method → 405
        Assert.assertEquals(call(routes, "DELETE", "/sessions/" + id + "/tree").status(), 405);
        Assert.assertEquals(call(routes, "PUT", "/sessions").status(), 405);

        // containment → 403 SECURITY_ERROR
        Path outsideDir = Files.createTempDirectory("jce-rest-outside");
        Path outside = outsideDir.resolve("evil.json");
        Files.writeString(outside, "{}", StandardCharsets.UTF_8);
        r = call(routes, "POST", "/sessions", Map.of(), "{\"path\": \"" + esc(outside) + "\"}");
        Assert.assertEquals(r.status(), 403);
        Assert.assertTrue(r.body().contains("SECURITY_ERROR"), r.body());

        // parse error → 422 with line/col (parser is lenient; unterminated input throws)
        Path bad = writeJson("bad.json", "{\n  \"a\": 1\n");
        r = call(routes, "POST", "/sessions", Map.of(), "{\"path\": \"" + esc(bad) + "\"}");
        Assert.assertEquals(r.status(), 422, r.body());
        Assert.assertTrue(r.body().contains("PARSE_ERROR"), r.body());
        Map<String, Object> err = RestJson.asObject(body(r).get("error"), "error");
        Assert.assertTrue(err.containsKey("line"), r.body());
        Assert.assertTrue(err.containsKey("col"), r.body());
    }

    @Test
    public void sessionNameWithHashIsAddressableViaPercentEncoding() throws Exception {
        Path f = writeJson("dup.json", "{\"x\": 1}");
        String first = createSession(routes, f);
        String second = createSession(routes, f);
        Assert.assertEquals(first, "dup.json");
        Assert.assertEquals(second, "dup.json#2");
        // '#' must be sent percent-encoded in the path
        RestResponse r = call(routes, "DELETE", "/sessions/dup.json%232");
        Assert.assertEquals(r.status(), 200, r.body());
        Assert.assertTrue(r.body().contains("dup.json#2"), r.body());
    }

    @Test
    public void authChecks() {
        RestAuth auth = new RestAuth("secret");
        Assert.assertTrue(auth.check("Bearer secret", "127.0.0.1:8080").ok());
        Assert.assertTrue(auth.check("Bearer secret", "localhost").ok());
        Assert.assertTrue(auth.check("Bearer secret", "[::1]:9999").ok());
        Assert.assertTrue(auth.check("Bearer secret", "localhost:1234").ok());

        Assert.assertEquals(auth.check(null, "127.0.0.1").status(), 401);
        Assert.assertEquals(auth.check("Bearer wrong", "127.0.0.1").status(), 401);
        Assert.assertEquals(auth.check("secret", "127.0.0.1").status(), 401);

        Assert.assertEquals(auth.check("Bearer secret", "evil.example.com").status(), 403);
        Assert.assertEquals(auth.check("Bearer secret", "evil.example.com:80").status(), 403);
        Assert.assertEquals(auth.check("Bearer secret", null).status(), 403);

        Assert.assertEquals(RestAuth.generateToken().length(), 64);
        Assert.assertNotEquals(RestAuth.generateToken(), RestAuth.generateToken());
    }

    @Test
    public void restJsonRoundTrip() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "a\"b\nc\\d");
        m.put("l", 42L);
        m.put("d", 1.5d);
        m.put("b", true);
        m.put("n", null);
        m.put("list", List.of("x", 7L, Map.of("k", "v")));
        String written = RestJson.write(m);
        Assert.assertEquals(RestJson.parse(written), m);

        Assert.assertEquals(RestJson.asLong("42", "x"), 42L);
        Assert.assertEquals(RestJson.asLong(42L, "x"), 42L);

        expectIllegalArgument(() -> RestJson.parse("{oops"));
        expectIllegalArgument(() -> RestJson.parse(""));
        expectIllegalArgument(() -> RestJson.parse("{\"a\":1} trailing"));
        expectIllegalArgument(() -> RestJson.parse("[1,2"));
    }

    private static void expectIllegalArgument(Runnable r) {
        try {
            r.run();
            Assert.fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
