/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.python_api;

import java.util.Map;

/**
 * Transport for running a woodScript: given a request (always containing {@code "script"} =
 * the script file plus the event payload), returns the script's response map — expected shape:
 *
 * <pre>
 * { "edits": [ {"nodeId": 42, "value": "..."} ], "log": "..." }
 * </pre>
 *
 * Implementations: {@link PythonProcessBridge} (JSON-Lines subprocess), or a lambda in tests.
 */
@FunctionalInterface
public interface ScriptRunner {

    Map<String, Object> call(Map<String, Object> request, long timeoutMs) throws Exception;
}
