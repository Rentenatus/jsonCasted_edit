/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.python_api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import de.jare.jsoncasted.editor.TreeEditorModel;
import de.jare.jsoncasted.editor.command.CompositeEditCommand;
import de.jare.jsoncasted.editor.command.EditCommand;
import de.jare.jsoncasted.editor.command.SetNodeValueCommand;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditTreeWriter;
import de.jare.jsoncasted.editor.events.HistoryEvent;
import de.jare.jsoncasted.editor.events.HistoryListener;

/**
 * History listener that runs the {@code _woodScript} scripts of a tree after edits
 * (concept §5): on {@code CMD_EXECUTED/UNDONE/REDONE} the matching enabled scripts are
 * scheduled <b>debounced</b> (trailing edge, per script file, default 300 ms, max-wait 2 s)
 * and executed on a background scheduler — never on the EDT.
 *
 * <p>Guards against feedback loops: a reentrancy flag ignores events caused by the hook's
 * own edits, and a depth limit ({@link #MAX_DEPTH}) caps nested script rounds. Script edits
 * are applied as one {@link CompositeEditCommand} (single undo step, origin SCRIPT).</p>
 *
 * <p>Protocol: request {@code {id, type: "onEdit"|"onUndo"|"onRedo", script, version, tree}}
 * → response {@code {edits: [{nodeId, value}], log}} via the injected {@link ScriptRunner}
 * (production: {@link PythonProcessBridge}; tests: a lambda). Status and errors go to the
 * {@code statusSink}.</p>
 */
public class ScriptHook implements HistoryListener {

    /** Origin tag for script-caused commands (shown in the history, guards the hook). */
    public static final String ORIGIN_SCRIPT = "SCRIPT";

    public static final int MAX_DEPTH = 3;
    public static final long MAX_WAIT_MS = 2000;

    private final TreeEditorModel editor;
    private final List<PythonScript> scripts;
    private final ScriptRunner runner;
    private final Consumer<String> statusSink;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean inScript = new AtomicBoolean(false);
    private final AtomicInteger depth = new AtomicInteger(0);
    private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();
    private final Map<String, Long> firstPendingSince = new ConcurrentHashMap<>();

    public ScriptHook(TreeEditorModel editor, List<PythonScript> scripts,
                      ScriptRunner runner, Consumer<String> statusSink) {
        this.editor = editor;
        this.scripts = List.copyOf(scripts);
        this.runner = runner;
        this.statusSink = statusSink != null ? statusSink : s -> { };
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "woodscript-hook");
            t.setDaemon(true);
            return t;
        });
    }

    /** Reads the {@code _woodScript} section of the editor's tree and registers the hook. */
    public static ScriptHook attach(TreeEditorModel editor, ScriptRunner runner, Consumer<String> statusSink) {
        ScriptHook hook = new ScriptHook(editor, PythonScript.fromTree(editor.getTree()), runner, statusSink);
        editor.addListener(hook);
        return hook;
    }

    @Override
    public void onAction(HistoryEvent event) {
        String eventName = switch (event.getChangeType()) {
            case CMD_EXECUTED -> "edit";
            case CMD_UNDONE -> "undo";
            case CMD_REDONE -> "redo";
            default -> null;
        };
        if (eventName == null || inScript.get() || depth.get() >= MAX_DEPTH) {
            return;
        }
        for (PythonScript script : scripts) {
            if (script.enabled() && script.on().contains(eventName)) {
                schedule(script, eventName);
            }
        }
    }

    @Override
    public void onClear(HistoryEvent event) {
        // nothing — history clear does not trigger scripts
    }

    /** Trailing-edge debounce per script file; the max-wait caps how long edits can pile up. */
    private void schedule(PythonScript script, String eventName) {
        long now = System.currentTimeMillis();
        synchronized (pending) {
            ScheduledFuture<?> existing = pending.get(script.file());
            if (existing != null) {
                existing.cancel(false);
            }
            long first = firstPendingSince.computeIfAbsent(script.file(), k -> now);
            long delay = now - first >= MAX_WAIT_MS ? 0 : script.debounceMs();
            pending.put(script.file(), scheduler.schedule(
                    () -> run(script, eventName), delay, TimeUnit.MILLISECONDS));
        }
    }

    private void run(PythonScript script, String eventName) {
        synchronized (pending) {
            pending.remove(script.file());
            firstPendingSince.remove(script.file());
        }
        if (depth.incrementAndGet() > MAX_DEPTH) {
            depth.decrementAndGet();
            statusSink.accept("woodScript " + script.file() + ": skipped (depth limit " + MAX_DEPTH + ")");
            return;
        }
        try {
            inScript.set(true);
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("type", "on" + Character.toUpperCase(eventName.charAt(0)) + eventName.substring(1));
            request.put("script", script.file());
            request.put("version", script.version());
            request.put("tree", EditTreeWriter.toJsonString(editor.getTree()));
            // id-annotated rendering (formatNodeHeader carries id=...) so scripts can
            // address nodes by edit id in their "edits" response
            request.put("treeView", editor.toTreeString(editor.getTree().getRoot()));
            Map<String, Object> response = runner.call(request, script.timeoutMs());
            int applied = applyEdits(response);
            Object log = response != null ? response.get("log") : null;
            statusSink.accept("woodScript " + script.file() + ": applied " + applied + " edit(s)"
                    + (log != null ? " — " + log : ""));
        } catch (Exception e) {
            statusSink.accept("woodScript " + script.file() + " failed: " + e.getMessage());
        } finally {
            inScript.set(false);
            depth.decrementAndGet();
        }
    }

    /** Applies the response's {@code edits} as one composite command (single undo step). */
    private int applyEdits(Map<String, Object> response) {
        if (response == null) {
            return 0;
        }
        Object editsObj = response.get("edits");
        if (!(editsObj instanceof List<?> edits) || edits.isEmpty()) {
            return 0;
        }
        List<EditCommand> commands = new ArrayList<>();
        for (Object e : edits) {
            if (!(e instanceof Map<?, ?> m)) {
                continue;
            }
            Object nodeId = m.get("nodeId");
            Object value = m.get("value");
            if (!(nodeId instanceof Number n)) {
                continue;
            }
            EditNodeAbstract node = editor.getTree().findNodeById(n.longValue());
            if (node != null) {
                commands.add(new SetNodeValueCommand(node, value != null ? String.valueOf(value) : null));
            }
        }
        if (commands.isEmpty()) {
            return 0;
        }
        editor.executeCommand(new CompositeEditCommand("woodScript[" + ORIGIN_SCRIPT + "]", commands));
        return commands.size();
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
