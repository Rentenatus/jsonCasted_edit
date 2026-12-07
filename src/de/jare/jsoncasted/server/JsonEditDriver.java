/*
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.server;

import java.util.List;

/**
 * Frontend-agnostic driver for JSON editing (analogous to rewisp's {@code RewispDriver}).
 * Implementations must not depend on MCP or UI libraries — this package is the backend
 * layer; adapters (MCP tools in rewisp, Swing GUI here) sit on top.
 *
 * <p>Step 1 operations: load, tree, get/set by node id, undo/redo, diff, save, close.
 * Nodes are addressed by their stable edit id (id+range anchored); see {@link #tree} for discovery.</p>
 */
public interface JsonEditDriver {

    /** Session overview. */
    record SessionInfo(String name, String path, int nodes, boolean modelLoaded) {
    }

    /** Node detail. */
    record NodeInfo(long id, String name, String value) {
    }

    /** One search hit: node id, JSON-ish path, member name, value. */
    record SearchHit(long id, String path, String name, String value) {
    }

    /** Search outcome: the (possibly capped) hits plus scan statistics. */
    record SearchResult(List<SearchHit> hits, int scanned, boolean truncated) {
    }

    /**
     * Resource limits of the edit server (protect against huge files/trees and deep nesting).
     * {@link #defaults()} uses the system properties {@code jsoncasted.maxFileBytes},
     * {@code jsoncasted.maxSessions}, {@code jsoncasted.maxTreeLines}, {@code jsoncasted.maxDepth},
     * {@code jsoncasted.maxSearchHits}, {@code jsoncasted.maxDiagnostics} when set.
     */
    record Limits(long maxFileBytes, int maxSessions, int maxTreeLines, int maxDepth,
                  int maxSearchHits, int maxDiagnostics) {
        public static Limits defaults() {
            return new Limits(
                    sysLong("jsoncasted.maxFileBytes", 10L * 1024 * 1024),
                    sysInt("jsoncasted.maxSessions", 20),
                    sysInt("jsoncasted.maxTreeLines", 2000),
                    sysInt("jsoncasted.maxDepth", 64),
                    sysInt("jsoncasted.maxSearchHits", 500),
                    sysInt("jsoncasted.maxDiagnostics", 200));
        }

        private static long sysLong(String key, long dflt) {
            String v = System.getProperty(key);
            if (v == null || v.isBlank()) return dflt;
            try {
                return Long.parseLong(v.trim());
            } catch (NumberFormatException e) {
                return dflt;
            }
        }

        private static int sysInt(String key, int dflt) {
            return (int) sysLong(key, dflt);
        }
    }

    /**
     * Loads a JSON file as a new session. The path must lie within the configured allowed
     * roots (SECURITY_ERROR otherwise; empty roots = all local paths allowed).
     *
     * @return the session name
     */
    String load(String path);

    /**
     * Like {@link #load(String)}, but additionally loads a model descriptor (description file)
     * via {@code JsonTreeConverter.loadDescrAndConvertRessourceToEditTree} — enables typed
     * validation ({@link #validate}) and wood metadata on save.
     */
    String loadWithModel(String path, String descriptorFile);

    /** All open sessions. */
    List<SessionInfo> listSessions();

    /** Tree rendering of a session (ids + names) for node discovery. */
    String tree(String session);

    /** Subtree rendering starting at the given node id (partial tree print). */
    String tree(String session, long nodeId);

    /** Node detail by edit id. */
    NodeInfo getNode(String session, long nodeId);

    /** First node (depth-first) with the given member name; for path-style addressing. */
    NodeInfo findByName(String session, String name);

    /**
     * Content search over all nodes of the session (depth-limited): matches on member name or
     * value (plain contains). The hit list is capped at {@code limits.maxSearchHits}.
     */
    SearchResult search(String session, String query);

    /**
     * Validates the session's tree (model descriptor when loaded, core validators otherwise)
     * via {@code EditValidationRunner}; returns the rendered diagnostics. Writes nothing.
     */
    String validate(String session);

    /** Sets the scalar value of a node (executes a SetNodeValueCommand). */
    void setValue(String session, long nodeId, String value);

    /** Undoes the last command of the session. */
    void undo(String session);

    /** Redoes the last undone command of the session. */
    void redo(String session);

    /**
     * Diff of the current tree against the text the session was loaded from (or last saved).
     * Writes nothing.
     */
    String diff(String session);

    /**
     * Saves the session byte-exactly (EditTreeWriter — unchanged regions stay byte-identical)
     * to its file, after a containment check.
     */
    void save(String session);

    /** Closes and discards a session (unsaved changes are lost). */
    void close(String session);
}
