/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import de.jare.jsoncasted.server.JsonEditDriver;
import de.jare.jsoncasted.server.JsonEditErrorType;
import de.jare.jsoncasted.server.JsonEditServer;

/**
 * HTTP frontend for a {@link JsonEditDriver} (concept §3): JDK {@link HttpServer} bound
 * explicitly to {@code 127.0.0.1} on an ephemeral port, one virtual thread per request
 * (JDK 21), {@link RestAuth} (bearer token + host allowlist) in front of {@link RestRoutes}.
 *
 * <p>Zero additional dependencies — JSON via {@link RestJson}, transport via
 * {@code com.sun.net.httpserver}.</p>
 *
 * <pre>
 * JsonEditServer driver = new JsonEditServer(List.of(Path.of("D:/data")));
 * try (RestServer server = new RestServer(driver)) {
 *     server.start();
 *     // curl -H "Authorization: Bearer " + server.token()
 *     //      http://127.0.0.1:&lt;server.port()&gt;/sessions
 * }
 * </pre>
 *
 * The token comes from system property {@code jsoncasted.rest.token} or env
 * {@code JSONCASTED_REST_TOKEN} when set, otherwise a random one is generated per start
 * (read via {@link #token()}).
 */
public class RestServer implements AutoCloseable {

    private final RestAuth auth;
    private final RestRoutes routes;
    private HttpServer http;

    public RestServer(JsonEditDriver driver) {
        this(driver, resolveToken());
    }

    public RestServer(JsonEditDriver driver, String token) {
        this.auth = new RestAuth(token);
        this.routes = new RestRoutes(driver);
    }

    /** Token precedence: system property {@code jsoncasted.rest.token} → env {@code JSONCASTED_REST_TOKEN} → random. */
    public static String resolveToken() {
        String t = System.getProperty("jsoncasted.rest.token");
        if (t == null || t.isBlank()) {
            t = System.getenv("JSONCASTED_REST_TOKEN");
        }
        if (t == null || t.isBlank()) {
            t = RestAuth.generateToken();
        }
        return t;
    }

    /** Binds 127.0.0.1:0 and starts dispatching; idempotent. */
    public synchronized void start() throws IOException {
        if (http != null) {
            return;
        }
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", this::dispatch);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.start();
    }

    /** The ephemeral port (after {@link #start()}). */
    public int port() {
        if (http == null) {
            throw new IllegalStateException("server not started");
        }
        return http.getAddress().getPort();
    }

    public String token() {
        return auth.token();
    }

    public RestRoutes routes() {
        return routes;
    }

    public void stop() {
        HttpServer h;
        synchronized (this) {
            h = http;
            http = null;
        }
        if (h != null) {
            h.stop(0);
        }
    }

    @Override
    public void close() {
        stop();
    }

    // ==================== HttpExchange adapter ====================

    private void dispatch(HttpExchange ex) throws IOException {
        RestResponse res;
        try {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            RestAuth.AuthResult authResult = auth.check(
                    ex.getRequestHeaders().getFirst("Authorization"),
                    ex.getRequestHeaders().getFirst("Host"));
            res = authResult.ok()
                    ? routes.handle(ex.getRequestMethod(), ex.getRequestURI().getRawPath(),
                            RestRoutes.parseQuery(ex.getRequestURI().getRawQuery()), body)
                    : RestErrorMapper.authError(authResult.status(), authResult.reason());
        } catch (Throwable t) {
            res = RestErrorMapper.error(JsonEditErrorType.COMMAND_FAILED,
                    "internal error: " + t.getClass().getSimpleName()
                            + (t.getMessage() != null ? ": " + t.getMessage() : ""));
        }
        byte[] bytes = res.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(res.status(), bytes.length);
        try {
            ex.getResponseBody().write(bytes);
        } finally {
            ex.close();
        }
    }

    // ==================== standalone launcher ====================

    /**
     * Standalone mode: {@code java … RestServer [allowedRoot …]} — serves a
     * {@link JsonEditServer} over the given allowed roots (empty = all local paths).
     * Prints the port and token once, then serves until killed.
     */
    public static void main(String[] args) throws Exception {
        List<Path> roots = new java.util.ArrayList<>();
        for (String a : args) {
            roots.add(Path.of(a));
        }
        RestServer server = new RestServer(new JsonEditServer(roots));
        server.start();
        System.out.println("jsoncasted-edit REST server listening on http://127.0.0.1:"
                + server.port() + " (token: " + server.token() + ")");
        new CountDownLatch(1).await();
    }
}
