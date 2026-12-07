/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server.rest;

import java.util.LinkedHashMap;
import java.util.Map;

import de.jare.jsoncasted.server.JsonEditErrorType;
import de.jare.jsoncasted.server.JsonEditException;

/**
 * Maps the backend error model ({@link JsonEditException} / {@link JsonEditErrorType}) to
 * HTTP: status per type plus a uniform JSON body
 * {@code {"error": {"type": …, "message": …, "line": …, "col": …}}} — line/col only for
 * {@link JsonEditErrorType#PARSE_ERROR} (concept §3.2).
 */
public final class RestErrorMapper {

    private RestErrorMapper() {
    }

    public static int statusFor(JsonEditErrorType type) {
        return switch (type) {
            case INVALID_PARAMS -> 400;
            case SECURITY_ERROR -> 403;
            case SESSION_NOT_FOUND, NODE_NOT_FOUND -> 404;
            case LIMIT_EXCEEDED -> 413;
            case PARSE_ERROR -> 422;
            case IO_ERROR, COMMAND_FAILED -> 500;
        };
    }

    public static RestResponse fromException(JsonEditException e) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("type", e.type().name());
        err.put("message", e.getMessage());
        JsonEditException.ParseErrorInfo pe = e.parseError();
        if (pe != null) {
            err.put("line", pe.line());
            err.put("col", pe.column());
        }
        return new RestResponse(statusFor(e.type()), RestJson.write(Map.of("error", err)));
    }

    public static RestResponse error(JsonEditErrorType type, String message) {
        return new RestResponse(statusFor(type), errorBody(type.name(), message));
    }

    /** Auth failures keep their own status (401 bad token / 403 bad host) with a JSON body. */
    public static RestResponse authError(int status, String reason) {
        return new RestResponse(status, errorBody("SECURITY_ERROR", reason));
    }

    public static String errorBody(String type, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("type", type);
        err.put("message", message);
        return RestJson.write(Map.of("error", err));
    }
}
