/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.python_api;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import de.jare.jsoncasted.server.rest.RestJson;

/**
 * Runs woodScripts in a Python subprocess over a JSON-Lines protocol on stdin/stdout
 * (concept §5.4; Blender's {@code blender -b -P} is the one-shot analogue):
 *
 * <pre>
 * request  (one line on stdin):  {"id": 1, "type": "onEdit", "script": "hooks/x.py", "tree": "{...}"}
 * response (one line on stdout): {"id": 1, "edits": [...], "log": "..."}   or   {"id": 1, "error": "..."}
 * </pre>
 *
 * The bridge keeps a worker pool of 1 long-lived process per bridge, matches responses by id
 * (a reader thread feeds a pending-future map), restarts the process once when it died, and
 * never lets a crash kill the editor — callers get an {@link IOException} instead. All
 * blocking happens on the caller's thread with a timeout, never on the EDT.
 *
 * <p>For tests, inject a {@link ProcessFactory} that returns a fake {@link Process}.</p>
 */
public class PythonProcessBridge implements ScriptRunner, AutoCloseable {

    /** Builds the subprocess; the default runs {@code python -u <script>}. */
    @FunctionalInterface
    public interface ProcessFactory {
        Process start(List<String> command) throws IOException;
    }

    private final List<String> baseCommand; // e.g. ["python", "-u"]
    private final ProcessFactory processFactory;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, BlockingQueue<Map<String, Object>>> pending = new ConcurrentHashMap<>();
    private final Object processLock = new Object();

    private volatile Process process;
    private volatile BufferedWriter out;
    private volatile Thread readerThread;
    private volatile boolean dead = false;

    /** A bridge that runs scripts with {@code python -u <file>}. */
    public PythonProcessBridge() {
        this(List.of("python", "-u"), defaultFactory());
    }

    /** A bridge with a custom base command (e.g. a venv python: {@code [venvPython, "-u"]}). */
    public PythonProcessBridge(List<String> baseCommand) {
        this(baseCommand, defaultFactory());
    }

    public PythonProcessBridge(List<String> baseCommand, ProcessFactory processFactory) {
        this.baseCommand = List.copyOf(baseCommand);
        this.processFactory = processFactory;
    }

    private static ProcessFactory defaultFactory() {
        return command -> new ProcessBuilder(command)
                .redirectErrorStream(false)
                .start();
    }

    /**
     * Sends one request line and waits for the matching response line (timeout
     * {@code timeoutMs}). Restarts the process once when it died in between.
     */
    @Override
    public Map<String, Object> call(Map<String, Object> request, long timeoutMs) throws Exception {
        long id = ids.incrementAndGet();
        Map<String, Object> req = new java.util.LinkedHashMap<>(request);
        req.put("id", id);
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return callOnce(req, id, timeoutMs);
            } catch (IOException e) {
                last = e;
                restart(); // process died between calls — one restart, then give up
            }
        }
        throw last != null ? last : new IOException("script call failed");
    }

    private Map<String, Object> callOnce(Map<String, Object> req, long id, long timeoutMs) throws Exception {
        BlockingQueue<Map<String, Object>> queue = new LinkedBlockingQueue<>(1);
        pending.put(id, queue);
        try {
            synchronized (processLock) {
                ensureRunning(req);
                out.write(RestJson.write(req));
                out.write('\n');
                out.flush();
            }
            Map<String, Object> resp = queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (resp == null) {
                throw new IOException("script timeout after " + timeoutMs + " ms (id=" + id + ")");
            }
            Object err = resp.get("error");
            if (err != null) {
                throw new IOException("script error: " + err);
            }
            return resp;
        } finally {
            pending.remove(id);
        }
    }

    private void ensureRunning(Map<String, Object> req) throws IOException {
        if (process != null && process.isAlive() && !dead) {
            return;
        }
        List<String> command = new java.util.ArrayList<>(baseCommand);
        Object script = req.get("script");
        if (script instanceof String s) {
            command.add(s);
        }
        process = processFactory.start(command);
        out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        dead = false;
        readerThread = new Thread(() -> readLoop(process), "woodscript-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void readLoop(Process p) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> msg = RestJson.asObject(RestJson.parse(line), "script response");
                    Object idObj = msg.get("id");
                    if (idObj instanceof Number n) {
                        BlockingQueue<Map<String, Object>> q = pending.get(n.longValue());
                        if (q != null) {
                            q.offer(msg);
                        }
                    }
                } catch (IllegalArgumentException e) {
                    // a non-JSON line (script print) — ignored, the protocol stays JSON-lines clean
                }
            }
        } catch (IOException e) {
            // stream closed
        }
        dead = true; // EOF: the process is gone
    }

    /** Kills the current process; the next call starts a fresh one. */
    public void restart() {
        synchronized (processLock) {
            dead = true;
            if (process != null) {
                process.destroyForcibly();
                process = null;
                out = null;
            }
        }
    }

    public boolean isAlive() {
        return process != null && process.isAlive() && !dead;
    }

    @Override
    public void close() {
        restart();
    }
}
