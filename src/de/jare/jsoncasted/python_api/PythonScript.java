/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.python_api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.lang.JsonNode;

/**
 * One entry of the {@code _woodScript} section of a JSON file (concept §5):
 *
 * <pre>
 * "_woodScript": {
 *   "scripts": [
 *     { "file": "hooks/normalize.py", "version": 1, "enabled": true,
 *       "on": ["edit"], "debounceMs": 300, "timeoutMs": 5000 }
 *   ]
 * }
 * </pre>
 *
 * A single script object or a bare array is accepted as well. {@code on} names the history
 * events that trigger the script ({@code edit}/{@code undo}/{@code redo}); default is
 * {@code ["edit"]}. All fields except {@code file} have defaults, so a minimal entry is
 * just {@code {"file": "..."}}.
 */
public record PythonScript(String file, int version, boolean enabled, List<String> on,
                           int debounceMs, int timeoutMs) {

    public static final int DEFAULT_DEBOUNCE_MS = 300;
    public static final int DEFAULT_TIMEOUT_MS = 5000;
    public static final String DEFAULT_ON = "edit";

    public PythonScript {
        if (file == null || file.isBlank()) {
            throw new IllegalArgumentException("script file is required");
        }
        on = on == null || on.isEmpty() ? List.of(DEFAULT_ON) : List.copyOf(on);
    }

    /** Parses the {@code _woodScript} node (object with {@code scripts}, a single script object, or an array). */
    public static List<PythonScript> parse(JsonNode woodScriptNode) {
        if (woodScriptNode == null) {
            return List.of();
        }
        List<JsonNode> entries = new ArrayList<>();
        List<JsonNode> array = woodScriptNode.asArray();
        if (array != null) {
            entries.addAll(array);
        } else {
            Map<String, JsonNode> obj = woodScriptNode.asObjectValues();
            if (obj != null) {
                JsonNode scripts = obj.get("scripts");
                if (scripts != null && scripts.asArray() != null) {
                    entries.addAll(scripts.asArray());
                } else {
                    entries.add(woodScriptNode); // a single script object
                }
            }
        }
        List<PythonScript> out = new ArrayList<>();
        for (JsonNode e : entries) {
            PythonScript s = parseOne(e);
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    /** Reads the script list from a tree's captured {@code _woodScript} member. */
    public static List<PythonScript> fromTree(EditTree tree) {
        return tree == null ? List.of() : parse(tree.getWoodScriptNode());
    }

    private static PythonScript parseOne(JsonNode e) {
        Map<String, JsonNode> obj = e != null ? e.asObjectValues() : null;
        if (obj == null) {
            return null;
        }
        String file = text(obj.get("file"));
        if (file == null || file.isBlank()) {
            return null;
        }
        int version = (int) longVal(obj.get("version"), 1);
        boolean enabled = obj.get("enabled") == null || bool(obj.get("enabled"), true);
        List<String> on = new ArrayList<>();
        JsonNode onNode = obj.get("on");
        if (onNode != null && onNode.asArray() != null) {
            for (JsonNode o : onNode.asArray()) {
                String v = text(o);
                if (v != null && !v.isBlank()) {
                    on.add(v);
                }
            }
        }
        int debounceMs = (int) longVal(obj.get("debounceMs"), DEFAULT_DEBOUNCE_MS);
        int timeoutMs = (int) longVal(obj.get("timeoutMs"), DEFAULT_TIMEOUT_MS);
        return new PythonScript(file, version, enabled, on, debounceMs, timeoutMs);
    }

    private static String text(JsonNode n) {
        try {
            return n != null ? n.asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static long longVal(JsonNode n, long dflt) {
        try {
            Long v = n != null ? n.asLong() : null;
            return v != null ? v : dflt;
        } catch (Exception e) {
            try {
                Double d = n != null ? n.asNumber() : null;
                return d != null ? d.longValue() : dflt;
            } catch (Exception e2) {
                return dflt;
            }
        }
    }

    private static boolean bool(JsonNode n, boolean dflt) {
        try {
            Boolean b = n != null ? n.asBoolean() : null;
            return b != null ? b : dflt;
        } catch (Exception e) {
            return dflt;
        }
    }
}
