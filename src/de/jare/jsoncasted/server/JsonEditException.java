/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.server;

/**
 * Domain error of the JSON edit server (analogous to rewisp's RewispException):
 * typed, frontend-agnostic, renderable by both MCP and UI.
 */
public class JsonEditException extends RuntimeException {

    private final JsonEditErrorType type;

    public JsonEditException(JsonEditErrorType type, String message) {
        super(message);
        this.type = type;
    }

    public JsonEditErrorType type() {
        return type;
    }
}
