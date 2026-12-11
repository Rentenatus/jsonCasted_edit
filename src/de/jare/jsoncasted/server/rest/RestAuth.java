/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Set;

/**
 * Security baseline for the localhost REST server (concept §3.3):
 *
 * <ul>
 *   <li><b>Bearer token</b> — random per start (or from system property
 *       {@code jsoncasted.rest.token} / env {@code JSONCASTED_REST_TOKEN}); compared
 *       constant-time. Even on 127.0.0.1 this stops other local processes and drive-by
 *       browser requests from using the API.</li>
 *   <li><b>Host-header allowlist</b> ({@code localhost}, {@code 127.0.0.1}, {@code [::1]},
 *       {@code ::1}, any port) — DNS-rebinding protection (CVE-2025-24010 class): a remote
 *       page cannot make the browser send a hostile {@code Host} header that we would
 *       otherwise accept.</li>
 * </ul>
 *
 * No cookie sessions → nothing CSRF-able. TLS is out of scope (localhost only; remote
 * access via ssh tunnel).
 */
public final class RestAuth {

    /** Outcome of an auth check: ok, or the HTTP status + reason to answer with. */
    public record AuthResult(boolean ok, int status, String reason) {

        public static AuthResult pass() {
            return new AuthResult(true, 200, null);
        }

        public static AuthResult fail(int status, String reason) {
            return new AuthResult(false, status, reason);
        }
    }

    private static final Set<String> ALLOWED_HOSTS =
            Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    private final String token;

    public RestAuth(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("REST token must not be blank");
        }
        this.token = token;
    }

    public String token() {
        return token;
    }

    /** Random 256-bit token as hex (used when no token is configured). */
    public static String generateToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * Checks the {@code Authorization} and {@code Host} headers of a request.
     *
     * @return {@link AuthResult} with {@link AuthResult#ok()} true when both pass, else 401 (token) / 403 (host)
     */
    public AuthResult check(String authorization, String host) {
        AuthResult hostResult = checkHost(host);
        if (!hostResult.ok()) {
            return hostResult;
        }
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return AuthResult.fail(401, "missing bearer token (Authorization: Bearer <token>)");
        }
        String presented = authorization.substring("Bearer ".length());
        if (!MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) {
            return AuthResult.fail(401, "invalid bearer token");
        }
        return AuthResult.pass();
    }

    /** Host allowlist: {@code host[:port]} or {@code [v6][:port]} must be a loopback name. */
    public AuthResult checkHost(String host) {
        if (host == null || host.isBlank()) {
            return AuthResult.fail(403, "missing Host header");
        }
        String h = host.trim();
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            h = close >= 0 ? h.substring(0, close + 1) : h;
        } else {
            int colon = h.lastIndexOf(':');
            if (colon > 0) {
                h = h.substring(0, colon);
            }
        }
        if (ALLOWED_HOSTS.contains(h.toLowerCase(Locale.ROOT))) {
            return AuthResult.pass();
        }
        return AuthResult.fail(403, "host not allowed: " + host);
    }
}
