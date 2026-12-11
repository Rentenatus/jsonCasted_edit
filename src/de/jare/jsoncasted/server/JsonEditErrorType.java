/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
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
