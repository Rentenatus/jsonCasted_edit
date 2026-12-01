/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.jare.jsoncasted.editor.TreeEditorModel;
import de.jare.jsoncasted.editor.command.SetNodeValueCommand;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.EditTreeWriter;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.editor.core.validation.EditNodeDiagnostic;
import de.jare.jsoncasted.editor.core.validation.EditValidationRunner;

/**
 * Default {@link JsonEditDriver}: sessions over {@link TreeEditorModel}, containment against
 * allowed roots, byte-exact save via {@link EditTreeWriter}.
 *
 * <p>Thread-safety: like rewisp's ProjectLock model, mutating calls are expected to be
 * serialized by the caller (MCP layer) — this class synchronizes on itself per call.</p>
 */
public class JsonEditServer implements JsonEditDriver {

    private record Session(String name, Path path, String baseline, TreeEditorModel editor) {
    }

    private final List<Path> allowedRoots;
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    /**
     * @param allowedRoots directories JSON files may be loaded from / saved to; empty = all
     *                     local paths allowed (same semantics as rewisp's workspace.allowedRoots)
     */
    public JsonEditServer(List<Path> allowedRoots) {
        this.allowedRoots = allowedRoots == null
                ? List.of()
                : allowedRoots.stream().map(p -> p.toAbsolutePath().normalize()).toList();
    }

    @Override
    public synchronized String load(String path) {
        return doLoad(path, null);
    }

    @Override
    public synchronized String loadWithModel(String path, String descriptorFile) {
        if (descriptorFile == null || descriptorFile.isBlank()) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "descriptorFile is required");
        }
        return doLoad(path, descriptorFile);
    }

    private String doLoad(String path, String descriptorFile) {
        if (path == null || path.isBlank()) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "path is required");
        }
        Path file = Path.of(path).toAbsolutePath().normalize();
        checkContainment(file);
        if (!Files.isRegularFile(file)) {
            throw new JsonEditException(JsonEditErrorType.IO_ERROR, "Not a file: " + file);
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new JsonEditException(JsonEditErrorType.IO_ERROR, "Could not read " + file + ": " + e.getMessage());
        }
        TreeEditorModel editor;
        try {
            // eager parse into a full node hierarchy (id+range anchored), not a lazy raw-text root
            EditTree tree = JsonTreeConverter.fromJsonString(text, file.getFileName().toString());
            if (descriptorFile != null) {
                Path desc = Path.of(descriptorFile).toAbsolutePath().normalize();
                checkContainment(desc);
                if (!Files.isRegularFile(desc)) {
                    throw new JsonEditException(JsonEditErrorType.IO_ERROR, "Not a descriptor file: " + desc);
                }
                JsonTreeConverter.loadDescrAndConvertRessourceToEditTree(
                        tree, desc.getFileName().toString(), desc.toFile());
            }
            editor = new TreeEditorModel(tree);
        } catch (JsonEditException e) {
            throw e;
        } catch (Exception e) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS,
                    "Not valid JSON in " + file + ": " + e.getMessage());
        }
        String name = file.getFileName().toString();
        int i = 2;
        while (sessions.containsKey(name)) {
            name = file.getFileName() + "#" + (i++);
        }
        // Baseline = writer output at load time (second call — the first call settles the lazy
        // on-the-fly parse, so call twice and keep the stable one): diff() then shows only
        // edits since load/save. Note: EditTreeWriter normalizes formatting (fixed indent);
        // byte-exact range splicing against the original file is stage 2 (see docs/JSON-MCP-DESIGN.md in rewisp).
        EditTreeWriter.toJsonString(editor.getTree());
        String baseline = EditTreeWriter.toJsonString(editor.getTree());
        sessions.put(name, new Session(name, file, baseline, editor));
        return name;
    }

    @Override
    public synchronized List<SessionInfo> listSessions() {
        List<SessionInfo> out = new ArrayList<>();
        for (Session s : sessions.values()) {
            out.add(new SessionInfo(s.name(), s.path().toString(), countNodes(s.editor().getTree()),
                    s.editor().getTree().getJsonModelDescriptor() != null));
        }
        return out;
    }

    @Override
    public synchronized String tree(String session) {
        return session(session).editor().toTreeString();
    }

    @Override
    public synchronized String tree(String session, long nodeId) {
        EditTree tree = session(session).editor().getTree();
        if (tree.findNodeById(nodeId) == null) {
            throw new JsonEditException(JsonEditErrorType.NODE_NOT_FOUND,
                    "No node with id " + nodeId + " in session '" + session + "' (see tree() for ids)");
        }
        return session(session).editor().toTreeString(nodeId);
    }

    @Override
    public synchronized NodeInfo getNode(String session, long nodeId) {
        EditNodeAbstract node = session(session).editor().getTree().findNodeById(nodeId);
        if (node == null) {
            throw new JsonEditException(JsonEditErrorType.NODE_NOT_FOUND,
                    "No node with id " + nodeId + " in session '" + session + "' (see tree() for ids)");
        }
        return new NodeInfo(node.getEditId(), node.getName(), node.getValue());
    }

    @Override
    public synchronized NodeInfo findByName(String session, String name) {
        if (name == null || name.isBlank()) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "name is required");
        }
        EditNodeAbstract found = findByName(session(session).editor().getTree().getRoot(), name);
        if (found == null) {
            throw new JsonEditException(JsonEditErrorType.NODE_NOT_FOUND,
                    "No node named '" + name + "' in session '" + session + "' (see tree() for names)");
        }
        return new NodeInfo(found.getEditId(), found.getName(), found.getValue());
    }

    @Override
    public synchronized List<SearchHit> search(String session, String query) {
        if (query == null || query.isBlank()) {
            throw new JsonEditException(JsonEditErrorType.INVALID_PARAMS, "query is required");
        }
        List<SearchHit> hits = new ArrayList<>();
        walk(session(session).editor().getTree().getRoot(), query, hits, "");
        return hits;
    }

    @Override
    public synchronized String validate(String session) {
        EditTree tree = session(session).editor().getTree();
        var descriptor = tree.getJsonModelDescriptor();
        var result = new EditValidationRunner().validate(tree, descriptor);
        StringBuilder sb = new StringBuilder();
        sb.append(descriptor != null
                ? "Validation against model descriptor '" + descriptor.getModelName() + "'"
                : "Validation without model descriptor (core validators only)");
        sb.append(": ").append(result.getErrors().size()).append(" error(s), ")
          .append(result.getWarnings().size()).append(" warning(s), ")
          .append(result.getInfos().size()).append(" info(s)\n");
        for (var d : result.getErrors()) sb.append("  ERROR ").append(renderDiagnostic(d));
        for (var d : result.getWarnings()) sb.append("  WARN  ").append(renderDiagnostic(d));
        for (var d : result.getInfos()) sb.append("  INFO  ").append(renderDiagnostic(d));
        return sb.toString();
    }

    private static String renderDiagnostic(EditNodeDiagnostic d) {
        EditNode src = d.getSourceNode();
        String node = src != null ? " (node id=" + src.getEditId() + ", name=" + src.getName() + ")" : "";
        return d.getCode() + ": " + d.getMessage() + node + "\n";
    }

    /** Depth-first walk: every node whose name or value contains the query becomes a hit. */
    private static void walk(EditNodeAbstract node, String query, List<SearchHit> hits, String parentPath) {
        String path = parentPath.isEmpty() ? node.getName() : parentPath + "/" + node.getName();
        String name = node.getName();
        String value = node.getValue();
        if ((name != null && name.contains(query)) || (value != null && value.contains(query))) {
            hits.add(new SearchHit(node.getEditId(), path, name, value));
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            EditNode c = node.getChildAt(i);
            if (c instanceof EditNodeAbstract a) {
                walk(a, query, hits, path);
            }
        }
    }

    @Override
    public synchronized void setValue(String session, long nodeId, String value) {
        EditNodeAbstract node = session(session).editor().getTree().findNodeById(nodeId);
        if (node == null) {
            throw new JsonEditException(JsonEditErrorType.NODE_NOT_FOUND,
                    "No node with id " + nodeId + " in session '" + session + "'");
        }
        var result = session(session).editor().executeCommand(new SetNodeValueCommand(node, value));
        if (result == null) {
            throw new JsonEditException(JsonEditErrorType.COMMAND_FAILED,
                    "SetNodeValueCommand was not executed for node " + nodeId);
        }
    }

    @Override
    public synchronized void undo(String session) {
        var result = session(session).editor().undo();
        if (result == null) {
            throw new JsonEditException(JsonEditErrorType.COMMAND_FAILED, "Nothing to undo in session '" + session + "'");
        }
    }

    @Override
    public synchronized void redo(String session) {
        var result = session(session).editor().redo();
        if (result == null) {
            throw new JsonEditException(JsonEditErrorType.COMMAND_FAILED, "Nothing to redo in session '" + session + "'");
        }
    }

    @Override
    public synchronized String diff(String session) {
        Session s = session(session);
        String current = EditTreeWriter.toJsonString(s.editor().getTree());
        return simpleDiff(s.baseline(), current);
    }

    @Override
    public synchronized void save(String session) {
        Session s = session(session);
        checkContainment(s.path());
        // Serialize via toJsonString (toJsonFile mutates tree state as a side effect) and write
        // the exact string — baseline and file then agree byte-for-byte.
        EditTreeWriter.toJsonString(s.editor().getTree());
        String out = EditTreeWriter.toJsonString(s.editor().getTree());
        try {
            Files.writeString(s.path(), out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new JsonEditException(JsonEditErrorType.IO_ERROR, "Could not save " + s.path() + ": " + e.getMessage());
        }
        sessions.put(s.name(), new Session(s.name(), s.path(), out, s.editor()));
    }

    @Override
    public synchronized void close(String session) {
        if (sessions.remove(session) == null) {
            throw new JsonEditException(JsonEditErrorType.SESSION_NOT_FOUND, "Unknown session: " + session);
        }
    }

    // ==================== internals ====================

    private Session session(String name) {
        Session s = sessions.get(name);
        if (s == null) {
            throw new JsonEditException(JsonEditErrorType.SESSION_NOT_FOUND,
                    "Unknown session: " + name + " (open: " + sessions.keySet() + ")");
        }
        return s;
    }

    private void checkContainment(Path file) {
        if (allowedRoots.isEmpty()) {
            return;
        }
        Path f = file.toAbsolutePath().normalize();
        for (Path root : allowedRoots) {
            if (f.startsWith(root)) {
                return;
            }
        }
        throw new JsonEditException(JsonEditErrorType.SECURITY_ERROR,
                "Path outside the allowed roots: " + f + " (roots: " + allowedRoots + ")");
    }

    private static EditNodeAbstract findByName(EditNodeAbstract node, String name) {
        for (EditNode c : node.getChildren()) {
            if (c instanceof EditNodeAbstract a) {
                if (name.equals(a.getName())) {
                    return a;
                }
                EditNodeAbstract deep = findByName(a, name);
                if (deep != null) {
                    return deep;
                }
            }
        }
        return null;
    }

    private static int countNodes(EditTree tree) {
        return count(tree.getRoot());
    }

    private static int count(EditNodeAbstract node) {
        int n = 1;
        for (EditNode c : node.getChildren()) {
            if (c instanceof EditNodeAbstract a) {
                n += count(a);
            }
        }
        return n;
    }

    /**
     * Minimal line diff (common prefix/suffix trimmed, differing middle shown as - / + block).
     * Preview only — the byte-exact truth is EditTreeWriter output vs. the original file.
     */
    static String simpleDiff(String before, String after) {
        if (before.equals(after)) {
            return "(no changes)";
        }
        String[] b = before.split("\n", -1);
        String[] a = after.split("\n", -1);
        int prefix = 0;
        while (prefix < b.length && prefix < a.length && b[prefix].equals(a[prefix])) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < b.length - prefix && suffix < a.length - prefix
                && b[b.length - 1 - suffix].equals(a[a.length - 1 - suffix])) {
            suffix++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("--- original\n+++ current\n");
        for (int i = prefix; i < b.length - suffix; i++) {
            sb.append('-').append(b[i]).append('\n');
        }
        for (int i = prefix; i < a.length - suffix; i++) {
            sb.append('+').append(a[i]).append('\n');
        }
        return sb.toString();
    }
}
