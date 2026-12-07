/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.jare.jsoncasted.server.JsonEditDriver;
import de.jare.jsoncasted.server.JsonEditDriver.NodeInfo;
import de.jare.jsoncasted.server.JsonEditDriver.SearchResult;
import de.jare.jsoncasted.server.JsonEditDriver.SessionInfo;
import de.jare.jsoncasted.server.JsonEditErrorType;
import de.jare.jsoncasted.server.JsonEditException;

/**
 * Routing table of the REST API: maps the 12 {@link JsonEditDriver} operations 1:1 to
 * HTTP endpoints (concept §3.2):
 *
 * <pre>
 * POST   /sessions                                  {"path": …, "model": …?} → 201 SessionInfo
 * GET    /sessions                                  → 200 [SessionInfo]
 * DELETE /sessions/{id}                             → 200 {"closed": id}
 * GET    /sessions/{id}/tree[?nodeId=]              → 200 {"session": …, "tree": "…"}
 * GET    /sessions/{id}/node/{nodeId}               → 200 NodeInfo
 * GET    /sessions/{id}/find?name=…                 → 200 NodeInfo
 * GET    /sessions/{id}/search?q=…                  → 200 SearchResult
 * POST   /sessions/{id}/validate                    → 200 {"session": …, "validation": "…"}
 * POST   /sessions/{id}/edit       {"nodeId":…, "value":…} → 200 {"action":"UPDATED",…}
 * POST   /sessions/{id}/undo | /redo                → 200 {"action":"UNDONE"|"REDONE",…}
 * GET    /sessions/{id}/diff                        → 200 {"session": …, "diff": "…"}
 * POST   /sessions/{id}/save                        → 200 {"saved": true, "session": …}
 * GET    /health                                    → 200 {"status":"ok"}
 * </pre>
 *
 * The core is {@link #handle(String, String, Map, String)} — a pure function
 * (method, raw path, query params, body) → {@link RestResponse} — so handler tests run
 * without opening a port. {@link RestServer} adapts it to {@code HttpExchange}.
 * All bodies are JSON; {@link JsonEditException}s are mapped by {@link RestErrorMapper}.
 */
public class RestRoutes {

    private final JsonEditDriver driver;

    public RestRoutes(JsonEditDriver driver) {
        this.driver = driver;
    }

    // ==================== pure routing core ====================

    public RestResponse handle(String method, String rawPath, Map<String, String> query, String body) {
        try {
            List<String> seg = splitPath(rawPath);
            if (seg.isEmpty()) {
                return routeNotFound(method, rawPath);
            }
            return switch (seg.get(0)) {
                case "health" -> RestResponse.ok(Map.of("status", "ok"));
                case "sessions" -> sessions(method, seg, query, body);
                default -> routeNotFound(method, rawPath);
            };
        } catch (JsonEditException e) {
            return RestErrorMapper.fromException(e);
        } catch (MethodNotAllowedException e) {
            return new RestResponse(405, RestErrorMapper.errorBody("INVALID_PARAMS", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return RestErrorMapper.error(JsonEditErrorType.INVALID_PARAMS,
                    e.getMessage() == null ? "invalid request" : e.getMessage());
        }
    }

    private RestResponse sessions(String method, List<String> seg, Map<String, String> query, String body) {
        if (seg.size() == 1) {
            return switch (method) {
                case "POST" -> createSession(body);
                case "GET" -> RestResponse.ok(sessionListJson());
                default -> methodNotAllowed(method, "/sessions");
            };
        }
        String id = seg.get(1);
        if (seg.size() == 2) {
            if ("DELETE".equals(method)) {
                driver.close(id);
                return RestResponse.ok(Map.of("closed", id));
            }
            return methodNotAllowed(method, "/sessions/{id}");
        }
        String op = seg.get(2);
        return switch (op) {
            case "tree" -> {
                requireMethod(method, "GET", "/sessions/{id}/tree");
                Long nodeId = optLong(query, "nodeId");
                String tree = nodeId == null ? driver.tree(id) : driver.tree(id, nodeId);
                yield RestResponse.ok(Map.of("session", id, "tree", tree));
            }
            case "node" -> {
                requireMethod(method, "GET", "/sessions/{id}/node/{nodeId}");
                if (seg.size() != 4) {
                    throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS,
                            "usage: GET /sessions/{id}/node/{nodeId}");
                }
                yield RestResponse.ok(nodeJson(driver.getNode(id, parseLong(seg.get(3), "nodeId"))));
            }
            case "find" -> {
                requireMethod(method, "GET", "/sessions/{id}/find?name=");
                yield RestResponse.ok(nodeJson(driver.findByName(id, requiredQuery(query, "name"))));
            }
            case "search" -> {
                requireMethod(method, "GET", "/sessions/{id}/search?q=");
                yield RestResponse.ok(searchJson(driver.search(id, requiredQuery(query, "q"))));
            }
            case "validate" -> {
                requireMethod(method, "POST", "/sessions/{id}/validate");
                yield RestResponse.ok(Map.of("session", id, "validation", driver.validate(id)));
            }
            case "edit" -> {
                requireMethod(method, "POST", "/sessions/{id}/edit");
                Map<String, Object> obj = RestJson.asObject(RestJson.parse(body), "edit body");
                long nodeId = RestJson.asLong(required(obj, "nodeId"), "nodeId");
                String value = RestJson.asString(required(obj, "value"), "value");
                driver.setValue(id, nodeId, value);
                yield RestResponse.ok(Map.of("action", "UPDATED", "session", id,
                        "nodeId", nodeId, "undoable", true));
            }
            case "undo" -> {
                requireMethod(method, "POST", "/sessions/{id}/undo");
                driver.undo(id);
                yield RestResponse.ok(Map.of("action", "UNDONE", "session", id));
            }
            case "redo" -> {
                requireMethod(method, "POST", "/sessions/{id}/redo");
                driver.redo(id);
                yield RestResponse.ok(Map.of("action", "REDONE", "session", id));
            }
            case "diff" -> {
                requireMethod(method, "GET", "/sessions/{id}/diff");
                yield RestResponse.ok(Map.of("session", id, "diff", driver.diff(id)));
            }
            case "save" -> {
                requireMethod(method, "POST", "/sessions/{id}/save");
                driver.save(id);
                yield RestResponse.ok(Map.of("saved", true, "session", id));
            }
            default -> routeNotFound(method, "/sessions/{id}/" + op);
        };
    }

    private static RestResponse routeNotFound(String method, String path) {
        return new RestResponse(404, RestErrorMapper.errorBody("INVALID_PARAMS",
                "unknown route: " + method + " " + path + " (try GET /health)"));
    }

    private RestResponse createSession(String body) {
        Map<String, Object> obj = RestJson.asObject(RestJson.parse(body), "session body");
        String path = RestJson.asString(required(obj, "path"), "path");
        Object model = obj.get("model");
        String session = model == null
                ? driver.load(path)
                : driver.loadWithModel(path, RestJson.asString(model, "model"));
        SessionInfo info = driver.listSessions().stream()
                .filter(s -> s.name().equals(session))
                .findFirst()
                .orElseThrow(() -> new JsonEditException(JsonEditErrorType.SESSION_NOT_FOUND,
                        "session created but not listed: " + session));
        return RestResponse.created(sessionJson(info));
    }

    // ==================== JSON rendering of driver records ====================

    private static Map<String, Object> sessionJson(SessionInfo s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.name());
        m.put("name", s.name());
        m.put("path", s.path());
        m.put("nodes", s.nodes());
        m.put("modelLoaded", s.modelLoaded());
        return m;
    }

    private List<Object> sessionListJson() {
        List<Object> out = new ArrayList<>();
        for (SessionInfo s : driver.listSessions()) {
            out.add(sessionJson(s));
        }
        return out;
    }

    private static Map<String, Object> nodeJson(NodeInfo n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.id());
        m.put("name", n.name());
        m.put("value", n.value());
        return m;
    }

    private static Map<String, Object> searchJson(SearchResult r) {
        List<Object> hits = new ArrayList<>();
        for (var h : r.hits()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.id());
            m.put("path", h.path());
            m.put("name", h.name());
            m.put("value", h.value());
            hits.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hits", hits);
        m.put("scanned", r.scanned());
        m.put("truncated", r.truncated());
        return m;
    }

    // ==================== request helpers ====================

    private static Object required(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (v == null) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "missing field '" + key + "' in body");
        }
        return v;
    }

    private static String requiredQuery(Map<String, String> query, String key) {
        String v = query.get(key);
        if (v == null || v.isBlank()) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "missing query parameter '" + key + "'");
        }
        return v;
    }

    private static Long optLong(Map<String, String> query, String key) {
        String v = query.get(key);
        if (v == null || v.isBlank()) {
            return null;
        }
        return parseLong(v, key);
    }

    private static long parseLong(String v, String what) {
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, what + " must be a number: '" + v + "'");
        }
    }

    private static void requireMethod(String method, String expected, String route) {
        if (!expected.equals(method)) {
            throw new MethodNotAllowedException(expected, route);
        }
    }

    private static RestResponse methodNotAllowed(String method, String route) {
        return new RestResponse(405, RestErrorMapper.errorBody("INVALID_PARAMS",
                "method " + method + " not allowed on " + route));
    }

    /** Internal signal for 405 — mapped to a RestResponse in handle(). */
    private static final class MethodNotAllowedException extends RuntimeException {

        MethodNotAllowedException(String expected, String route) {
            super("method not allowed on " + route + " (expected " + expected + ")");
        }
    }

    // ==================== path / query decoding ====================

    /** Splits a raw path into percent-decoded segments (empty segments dropped). */
    public static List<String> splitPath(String rawPath) {
        List<String> out = new ArrayList<>();
        if (rawPath == null) {
            return out;
        }
        for (String part : rawPath.split("/")) {
            if (!part.isEmpty()) {
                out.add(decodePathSegment(part));
            }
        }
        return out;
    }

    /** Parses a raw query string into decoded name→value pairs ('+' = space, as in forms). */
    public static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return out;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(name, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return out;
    }

    /** Path segments keep '+' literal (RFC 3986); only %XX is decoded. */
    private static String decodePathSegment(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }
}
