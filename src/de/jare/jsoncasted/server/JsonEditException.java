/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server;

/**
 * Domain error of the JSON edit server (analogous to rewisp's RewispException):
 * typed, frontend-agnostic, renderable by both MCP and UI.
 *
 * <p>For {@link JsonEditErrorType#PARSE_ERROR} the exception additionally carries a
 * {@link #parseError()} with line/column (parsed from the JsonParseException message,
 * format "[line:col] message") — the frontend can show it as analysis, not just as failure.</p>
 */
public class JsonEditException extends RuntimeException {

    /** Structured parse error position (1-based line, 0-based column; -1 when unknown). */
    public record ParseErrorInfo(int line, int column, String message) {
    }

    private final JsonEditErrorType type;
    private final ParseErrorInfo parseError;

    public JsonEditException(JsonEditErrorType type, String message) {
        this(type, message, null);
    }

    public JsonEditException(JsonEditErrorType type, String message, ParseErrorInfo parseError) {
        super(message);
        this.type = type;
        this.parseError = parseError;
    }

    public JsonEditErrorType type() {
        return type;
    }

    /** Structured position for PARSE_ERROR, {@code null} otherwise. */
    public ParseErrorInfo parseError() {
        return parseError;
    }
}
