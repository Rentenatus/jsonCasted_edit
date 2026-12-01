/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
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
    record SessionInfo(String name, String path, int nodes) {
    }

    /** Node detail. */
    record NodeInfo(long id, String name, String value) {
    }

    /**
     * Loads a JSON file as a new session. The path must lie within the configured allowed
     * roots (SECURITY_ERROR otherwise; empty roots = all local paths allowed).
     *
     * @return the session name
     */
    String load(String path);

    /** All open sessions. */
    List<SessionInfo> listSessions();

    /** Tree rendering of a session (ids + names) for node discovery. */
    String tree(String session);

    /** Node detail by edit id. */
    NodeInfo getNode(String session, long nodeId);

    /** First node (depth-first) with the given member name; for path-style addressing. */
    NodeInfo findByName(String session, String name);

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
