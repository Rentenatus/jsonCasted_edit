/*
 * Copyright (c) 2025, Janusch Rentenatus. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0 which
 * accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 */
package de.jare.jsoncasted.editor.events;

import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.jare.jsoncasted.editor.command.CommandResult;
import de.jare.jsoncasted.editor.command.EditCommand;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.SimpleEntry;
import de.jare.debug.JsonDebugLevel;
import de.jare.jsoncasted.io.AtomicFileWrite;
import de.jare.jsoncasted.io.parserservice.JsonParserService;
import de.jare.jsoncasted.lang.JsonNode;

/**
 * Records every executed, undone and redone {@link EditCommand} of a {@link HistoryManager}
 * as a JSON-serializable change record (audit journal / change model).
 *
 * <p>The recorder listens on the history and keeps a bounded ring buffer (default
 * {@link #DEFAULT_CAPACITY}) of {@link ChangeRecord}s. Each record carries a timestamp,
 * the change type ({@code CMD_EXECUTED}/{@code CMD_UNDONE}/{@code CMD_REDONE}), the command
 * class, the human readable description, the {@link de.jare.jsoncasted.editor.command.CommandAction}
 * and the affected edit-node ids. The live {@link EditCommand} reference is transient and
 * never serialized.</p>
 *
 * <p>Persistence: {@link #writeTo(Path)} writes the journal atomically via
 * {@link AtomicFileWrite}; {@link #load(Path, HistoryManager)} reads the metadata back
 * (without live command references).</p>
 *
 * <p>Replay: {@link #replayOn(EditTree)} re-executes the recorded {@code CMD_EXECUTED}
 * commands on the given tree through a fresh {@link HistoryManager}. Commands rebind their
 * affected nodes via {@code EditTree.findNodeByIdAndRange(entry)} at execute time, so replay
 * works on the same tree (e.g. after undo) and, best effort, on a freshly imported tree of
 * the same file within the same session. Note: edit ids come from a global
 * {@link de.jare.jsoncasted.editor.core.IdGenerator} counter, so ids are NOT stable across
 * separate imports in one JVM - cross-tree replay is therefore best effort, same-tree replay
 * is exact.</p>
 *
 * @author Janusch Rentenatus
 */
public class ChangeRecorder implements HistoryListener {

    /** Default ring-buffer capacity for recorded changes. */
    public static final int DEFAULT_CAPACITY = 1000;

    private final HistoryManager history;
    private final int capacity;
    private final Deque<ChangeRecord> records = new ArrayDeque<>();

    private int lastReplayApplied;
    private int lastReplaySkipped;

    /**
     * Creates a recorder with the default capacity and attaches it to the given history.
     *
     * @param history the history to listen on (may be {@code null} for a detached recorder)
     */
    public ChangeRecorder(HistoryManager history) {
        this(history, DEFAULT_CAPACITY);
    }

    /**
     * Creates a recorder with the given ring capacity and attaches it to the given history.
     *
     * @param history the history to listen on (may be {@code null} for a detached recorder)
     * @param capacity maximum number of retained records (oldest are evicted), minimum 1
     */
    public ChangeRecorder(HistoryManager history, int capacity) {
        this.history = history;
        this.capacity = Math.max(1, capacity);
        if (history != null) {
            history.addListener(this);
        }
    }

    /** Detaches this recorder from its history. */
    public void detach() {
        if (history != null) {
            history.removeListener(this);
        }
    }

    @Override
    public void onAction(HistoryEvent event) {
        final HistoryEvent.ChangeType type = event.getChangeType();
        if (type == HistoryEvent.ChangeType.CMD_EXECUTED
                || type == HistoryEvent.ChangeType.CMD_UNDONE
                || type == HistoryEvent.ChangeType.CMD_REDONE) {
            add(ChangeRecord.of(event));
        }
    }

    @Override
    public void onClear(HistoryEvent event) {
        records.clear();
    }

    private void add(ChangeRecord record) {
        records.addLast(record);
        while (records.size() > capacity) {
            records.pollFirst();
        }
    }

    /**
     * @return the retained records, oldest first
     */
    public List<ChangeRecord> getRecords() {
        return List.copyOf(records);
    }

    /**
     * @return number of retained records
     */
    public int size() {
        return records.size();
    }

    /**
     * @return the history this recorder is attached to (may be {@code null})
     */
    public HistoryManager getHistory() {
        return history;
    }

    /**
     * @return number of commands applied by the last {@link #replayOn(EditTree)} call
     */
    public int getLastReplayApplied() {
        return lastReplayApplied;
    }

    /**
     * @return number of commands skipped by the last {@link #replayOn(EditTree)} call
     */
    public int getLastReplaySkipped() {
        return lastReplaySkipped;
    }

    /**
     * Serializes the retained records to a JSON object: {@code {"records":[...]}}.
     *
     * @return the journal as a {@link JsonNode}
     */
    public JsonNode toJsonNode() {
        final JsonNode root = JsonNode.objectNode();
        final JsonNode arr = JsonNode.arrayNode();
        for (ChangeRecord r : records) {
            arr.add(r.toJson());
        }
        root.put("records", arr);
        return root;
    }

    /**
     * Writes the journal atomically to the given target file (temp file + move).
     *
     * @param target journal file path
     * @throws IOException if writing fails
     */
    public void writeTo(Path target) throws IOException {
        AtomicFileWrite.writeNode(target, toJsonNode());
    }

    /**
     * Loads a journal file written by {@link #writeTo(Path)}. The returned recorder is
     * attached to the given history (may be {@code null}); loaded records carry metadata
     * only, their live command reference is {@code null} and they are skipped by replay.
     *
     * @param journal journal file path
     * @param history history to attach to (may be {@code null})
     * @return the loaded recorder
     * @throws IOException if reading or parsing fails
     */
    public static ChangeRecorder load(Path journal, HistoryManager history) throws IOException {
        final JsonNode root;
        try (FileReader reader = new FileReader(journal.toFile())) {
            root = JsonParserService.parse(reader, journal.toAbsolutePath().toString(), JsonDebugLevel.SIMPLE)
                    .getRoot();
        } catch (Exception e) {
            throw new IOException("cannot parse change journal " + journal + ": " + e.getMessage(), e);
        }
        final ChangeRecorder recorder = new ChangeRecorder(history);
        final JsonNode arr = field(root, "records");
        if (arr != null && arr.asArray() != null) {
            for (JsonNode entry : arr.asArray()) {
                recorder.add(ChangeRecord.fromJson(entry));
            }
        }
        return recorder;
    }

    /**
     * Best-effort replay of the recorded {@code CMD_EXECUTED} commands on the given tree
     * through a fresh {@link HistoryManager}. Records loaded from a journal (no live command)
     * and commands that fail are skipped. See class javadoc about edit-id stability.
     *
     * @param target the tree to apply the recorded commands on
     * @return number of commands successfully applied
     */
    public int replayOn(EditTree target) {
        final HistoryManager replayHistory = new HistoryManager(target);
        int applied = 0;
        int skipped = 0;
        for (ChangeRecord r : records) {
            if (!HistoryEvent.ChangeType.CMD_EXECUTED.name().equals(r.changeType) || r.command == null) {
                skipped++;
                continue;
            }
            try {
                replayHistory.execute(r.command);
                applied++;
            } catch (RuntimeException e) {
                skipped++;
            }
        }
        this.lastReplayApplied = applied;
        this.lastReplaySkipped = skipped;
        return applied;
    }

    /**
     * One recorded change: metadata of a history event plus the transient live command.
     */
    public static final class ChangeRecord {

        /** Wall-clock timestamp of the event (ms since epoch). */
        public final long timestamp;
        /** {@code CMD_EXECUTED}, {@code CMD_UNDONE} or {@code CMD_REDONE}. */
        public final String changeType;
        /** Simple class name of the command, e.g. {@code RenameNodeCommand}. */
        public final String commandType;
        /** Human readable description of the command. */
        public final String description;
        /** Action name of the result ({@code EXECUTE}/{@code UNDO}/{@code REDO}). */
        public final String action;
        /** Affected edit-node ids (from result nodes and template entries). */
        public final long[] affectedIds;
        /** Transient live command reference; never serialized, {@code null} after load. */
        final EditCommand command;

        private ChangeRecord(long timestamp, String changeType, String commandType, String description,
                String action, long[] affectedIds, EditCommand command) {
            this.timestamp = timestamp;
            this.changeType = changeType;
            this.commandType = commandType;
            this.description = description;
            this.action = action;
            this.affectedIds = affectedIds;
            this.command = command;
        }

        static ChangeRecord of(HistoryEvent event) {
            final EditCommand cmd = event.getCommand();
            final CommandResult result = event.getResult();
            final Set<Long> ids = new LinkedHashSet<>();
            if (result != null) {
                if (result.getAffectedNodes() != null) {
                    for (EditNodeAbstract n : result.getAffectedNodes()) {
                        if (n != null) {
                            ids.add(n.getEditId());
                        }
                    }
                }
                if (result.getTemplateEntries() != null) {
                    for (SimpleEntry e : result.getTemplateEntries()) {
                        if (e != null && e.nodeId >= 0) {
                            ids.add(e.nodeId);
                        }
                    }
                }
            }
            final long[] idArr = new long[ids.size()];
            int i = 0;
            for (Long id : ids) {
                idArr[i++] = id;
            }
            return new ChangeRecord(System.currentTimeMillis(), event.getChangeType().name(),
                    cmd != null ? cmd.getClass().getSimpleName() : "unknown",
                    event.getDescription(),
                    result != null && result.getAction() != null ? result.getAction().name() : "",
                    idArr, cmd);
        }

        JsonNode toJson() {
            final JsonNode node = JsonNode.objectNode();
            node.put("timestamp", JsonNode.longNode(timestamp));
            node.put("changeType", JsonNode.stringNode(changeType));
            node.put("commandType", JsonNode.stringNode(commandType));
            node.put("description", JsonNode.stringNode(description != null ? description : ""));
            node.put("action", JsonNode.stringNode(action != null ? action : ""));
            final JsonNode ids = JsonNode.arrayNode();
            for (long id : affectedIds) {
                ids.add(JsonNode.longNode(id));
            }
            node.put("affectedIds", ids);
            return node;
        }

        static ChangeRecord fromJson(JsonNode node) {
            final List<Long> ids = new ArrayList<>();
            final JsonNode idsNode = field(node, "affectedIds");
            if (idsNode != null && idsNode.asArray() != null) {
                for (JsonNode id : idsNode.asArray()) {
                    final Long v = id.asLong();
                    if (v != null) {
                        ids.add(v);
                    }
                }
            }
            final long[] idArr = new long[ids.size()];
            for (int i = 0; i < idArr.length; i++) {
                idArr[i] = ids.get(i);
            }
            final JsonNode ts = field(node, "timestamp");
            final Long tsVal = ts != null ? ts.asLong() : null;
            return new ChangeRecord(tsVal != null ? tsVal : 0L,
                    text(field(node, "changeType")), text(field(node, "commandType")),
                    text(field(node, "description")), text(field(node, "action")), idArr, null);
        }

    }

    private static JsonNode field(JsonNode node, String key) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return node.asObjectValues().get(key);
    }

    private static String text(JsonNode node) {
        return node != null ? node.asText() : "";
    }
}
