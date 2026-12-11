/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import de.jare.jsoncasted.server.JsonEditServer;

/**
 * Integration tests for {@link RestServer} on a real ephemeral port
 * (127.0.0.1 only): auth rejection (401), DNS-rebinding host check (403 via raw socket —
 * {@link HttpClient} forbids setting {@code Host}), and a full session flow over HTTP.
 */
public class RestServerIntegrationTestNG {

    private static final String TOKEN = "test-token";

    private Path dir;
    private RestServer server;
    private HttpClient client;
    private String base;

    @BeforeMethod
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("jce-rest-it");
        server = new RestServer(new JsonEditServer(List.of(dir)), TOKEN);
        server.start();
        base = "http://127.0.0.1:" + server.port();
        client = HttpClient.newHttpClient();
    }

    @AfterMethod
    public void tearDown() {
        server.stop();
    }

    private HttpRequest.Builder authed(String path) {
        return HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN);
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest req) throws Exception {
        return client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** Raw HTTP/1.1 request over a socket (lets us set an arbitrary Host header). */
    private static String rawRequest(int port, String hostHeader, String authHeader) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            String req = "GET /sessions HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + (authHeader == null ? "" : "Authorization: " + authHeader + "\r\n")
                    + "Connection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.UTF_8));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void rejectsMissingOrWrongToken() throws Exception {
        HttpResponse<String> r = send(client, HttpRequest.newBuilder(URI.create(base + "/sessions")).GET().build());
        Assert.assertEquals(r.statusCode(), 401, r.body());
        Assert.assertTrue(r.body().contains("SECURITY_ERROR"), r.body());

        // fresh builder: header() appends, so authed(...) + header(...) would send both tokens
        r = send(client, HttpRequest.newBuilder(URI.create(base + "/sessions"))
                .header("Authorization", "Bearer nope").GET().build());
        Assert.assertEquals(r.statusCode(), 401, r.body());
    }

    @Test
    public void rejectsForeignHostHeaderButAcceptsLoopback() throws Exception {
        String resp = rawRequest(server.port(), "evil.example.com", "Bearer " + TOKEN);
        Assert.assertTrue(resp.startsWith("HTTP/1.1 403"), resp);
        Assert.assertTrue(resp.contains("host not allowed"), resp);

        resp = rawRequest(server.port(), "localhost:" + server.port(), "Bearer " + TOKEN);
        Assert.assertTrue(resp.startsWith("HTTP/1.1 200"), resp);
    }

    @Test
    public void fullFlowOverHttp() throws Exception {
        Path f = dir.resolve("sample.json");
        Files.writeString(f, "{\n  \"name\": \"alpha\",\n  \"count\": 1\n}\n", StandardCharsets.UTF_8);
        String jsonPath = f.toString().replace("\\", "\\\\");

        HttpResponse<String> r = send(client, authed("/sessions")
                .POST(HttpRequest.BodyPublishers.ofString("{\"path\": \"" + jsonPath + "\"}")).build());
        Assert.assertEquals(r.statusCode(), 201, r.body());
        String id = (String) RestJson.asObject(RestJson.parse(r.body()), "b").get("id");
        Assert.assertEquals(id, "sample.json");

        r = send(client, authed("/sessions").GET().build());
        Assert.assertEquals(r.statusCode(), 200);
        Assert.assertEquals(RestJson.asList(RestJson.parse(r.body()), "s").size(), 1);

        r = send(client, authed("/sessions/" + id + "/tree").GET().build());
        Assert.assertEquals(r.statusCode(), 200);
        Assert.assertTrue(r.body().contains("name"), r.body());

        r = send(client, authed("/sessions/" + id + "/find?name=name").GET().build());
        Assert.assertEquals(r.statusCode(), 200);
        long nodeId = RestJson.asLong(RestJson.asObject(RestJson.parse(r.body()), "b").get("id"), "id");

        r = send(client, authed("/sessions/" + id + "/edit")
                .POST(HttpRequest.BodyPublishers.ofString("{\"nodeId\": " + nodeId + ", \"value\": \"beta\"}")).build());
        Assert.assertEquals(r.statusCode(), 200, r.body());
        Assert.assertTrue(r.body().contains("UPDATED"), r.body());

        r = send(client, authed("/sessions/" + id + "/diff").GET().build());
        Assert.assertEquals(r.statusCode(), 200);
        Assert.assertTrue(r.body().contains("beta"), r.body());

        r = send(client, authed("/sessions/" + id + "/save").POST(HttpRequest.BodyPublishers.ofString("")).build());
        Assert.assertEquals(r.statusCode(), 200, r.body());
        Assert.assertTrue(Files.readString(f, StandardCharsets.UTF_8).contains("beta"));

        r = send(client, authed("/sessions/" + id).DELETE().build());
        Assert.assertEquals(r.statusCode(), 200, r.body());

        r = send(client, authed("/sessions/" + id + "/tree").GET().build());
        Assert.assertEquals(r.statusCode(), 404, r.body());
    }

    @Test
    public void parseErrorOverHttpIs422WithLine() throws Exception {
        Path bad = dir.resolve("bad.json");
        // parser is lenient ({"a": } parses); unterminated input throws JsonParseException
        Files.writeString(bad, "{\n  \"a\": 1\n", StandardCharsets.UTF_8);
        String jsonPath = bad.toString().replace("\\", "\\\\");
        HttpResponse<String> r = send(client, authed("/sessions")
                .POST(HttpRequest.BodyPublishers.ofString("{\"path\": \"" + jsonPath + "\"}")).build());
        Assert.assertEquals(r.statusCode(), 422, r.body());
        Assert.assertTrue(r.body().contains("PARSE_ERROR"), r.body());
        Map<String, Object> err = RestJson.asObject(
                RestJson.asObject(RestJson.parse(r.body()), "b").get("error"), "e");
        Assert.assertTrue(err.containsKey("line"), r.body());
    }
}
