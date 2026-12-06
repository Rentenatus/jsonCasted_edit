/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.server;

/**
 * Error types of the JSON edit server. Both frontends (MCP adapter in rewisp, Swing GUI)
 * render these uniformly.
 */
public enum JsonEditErrorType {
    INVALID_PARAMS,
    PARSE_ERROR,
    LIMIT_EXCEEDED,
    SESSION_NOT_FOUND,
    NODE_NOT_FOUND,
    SECURITY_ERROR,
    IO_ERROR,
    COMMAND_FAILED
}
