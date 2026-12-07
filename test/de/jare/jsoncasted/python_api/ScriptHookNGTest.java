/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.python_api;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.testng.Assert;
import org.testng.annotations.Test;

import de.jare.jsoncasted.editor.TreeEditorModel;
import de.jare.jsoncasted.editor.command.SetNodeValueCommand;
import de.jare.jsoncasted.editor.core.EditNode;
import de.jare.jsoncasted.editor.core.EditNodeAbstract;
import de.jare.jsoncasted.editor.core.EditTree;
import de.jare.jsoncasted.editor.core.EditTreeWriter;
import de.jare.jsoncasted.editor.core.JsonTreeConverter;
import de.jare.jsoncasted.server.rest.RestJson;

/**
 * Tests for the {@code _woodScript} hook (concept §5): meta-key round trip through
 * import/save, debounced firing on CMD_EXECUTED, edit application as one undo step,
 * reentrancy/depth guards, and the JSON-Lines subprocess bridge (fake process — no
 * python needed) including crash survival.
 */
public class ScriptHookNGTest {

    private static final String JSON_WITH_SCRIPT =
            "{\n  \"_woodScript\": { \"scripts\": [ { \"file\": \"hooks/x.py\", \"debounceMs\": 50 } ] },\n"
            + "  \"name\": \"alpha\",\n  \"count\": 1\n}\n";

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

    private static TreeEditorModel editorOf(String json) throws Exception {
        EditTree tree = JsonTreeConverter.fromJsonString(json, "test");
        return new TreeEditorModel(tree);
    }

    @Test
    public void woodScriptMetaKeyRoundTrip() throws Exception {
        EditTree tree = JsonTreeConverter.fromJsonString(JSON_WITH_SCRIPT, "test");
        Assert.assertNotNull(tree.getWoodScriptNode(), "_woodScript must be captured on the tree");
        // filtered from the editable children
        Assert.assertNull(findByName(tree.getRoot(), "_woodScript"), "_woodScript must not be an editable child");
        // written back on save
        String written = EditTreeWriter.toJsonString(tree);
        Assert.assertTrue(written.contains("\"_woodScript\""), written);
        Assert.assertTrue(written.contains("hooks/x.py"), written);
        // and survives a reload
        EditTree reparsed = JsonTreeConverter.fromJsonString(written, "test");
        Assert.assertNotNull(reparsed.getWoodScriptNode());
        List<PythonScript> scripts = PythonScript.fromTree(reparsed);
        Assert.assertEquals(scripts.size(), 1);
        Assert.assertEquals(scripts.get(0).file(), "hooks/x.py");
        Assert.assertEquals(scripts.get(0).on(), List.of("edit"), "default on=[edit]");
        Assert.assertEquals(scripts.get(0).debounceMs(), 50);
        Assert.assertEquals(scripts.get(0).timeoutMs(), PythonScript.DEFAULT_TIMEOUT_MS);
        Assert.assertTrue(scripts.get(0).enabled());
    }

    @Test
    public void hookFiresDebouncedOnEditAndAppliesEditsAsOneCommand() throws Exception {
        TreeEditorModel editor = editorOf("{\n  \"name\": \"alpha\",\n  \"count\": 1\n}\n");
        EditNodeAbstract nameNode = findByName(editor.getTree().getRoot(), "name");
        EditNodeAbstract countNode = findByName(editor.getTree().getRoot(), "count");
        Assert.assertNotNull(nameNode);
        Assert.assertNotNull(countNode);

        List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
        CountDownLatch fired = new CountDownLatch(1);
        List<String> status = new CopyOnWriteArrayList<>();
        ScriptRunner runner = (request, timeoutMs) -> {
            requests.add(request);
            fired.countDown();
            return Map.of("edits", List.of(Map.of("nodeId", nameNode.getEditId(), "value", "beta")), "log", "ok");
        };
        ScriptHook hook = new ScriptHook(editor,
                List.of(new PythonScript("hooks/x.py", 1, true, List.of("edit"), 50, 2000)),
                runner, status::add);
        editor.addListener(hook);
        try {
            int undoBefore = editor.undoSize();
            editor.executeCommand(new SetNodeValueCommand(countNode, "2"));
            Assert.assertTrue(fired.await(3, TimeUnit.SECONDS), "hook must fire after CMD_EXECUTED");
            Thread.sleep(300); // let any (wrong) re-trigger happen

            Assert.assertEquals(requests.size(), 1, "exactly one script run expected, no feedback loop: " + requests.size());
            Assert.assertEquals(requests.get(0).get("type"), "onEdit");
            Assert.assertEquals(requests.get(0).get("script"), "hooks/x.py");
            Assert.assertTrue(String.valueOf(requests.get(0).get("tree")).contains("alpha"));
            // treeView carries the edit ids so scripts can address nodes in their edits
            String treeView = String.valueOf(requests.get(0).get("treeView"));
            Assert.assertTrue(treeView.contains("id=" + nameNode.getEditId()), treeView);

            // script edit applied, as ONE undo step (the composite), not one per edit
            Assert.assertEquals(nameNode.getValue(), "beta", "script edit must be applied");
            Assert.assertEquals(editor.undoSize(), undoBefore + 2,
                    "user edit + one composite script command on the undo stack");
            Assert.assertTrue(status.stream().anyMatch(s -> s.contains("applied 1 edit(s)")), String.valueOf(status));
        } finally {
            hook.shutdown();
        }
    }

    @Test
    public void debounceCoalescesBurstOfEdits() throws Exception {
        TreeEditorModel editor = editorOf("{\n  \"a\": 1,\n  \"b\": 2,\n  \"c\": 3\n}\n");
        EditNodeAbstract a = findByName(editor.getTree().getRoot(), "a");
        EditNodeAbstract b = findByName(editor.getTree().getRoot(), "b");
        EditNodeAbstract c = findByName(editor.getTree().getRoot(), "c");

        AtomicInteger calls = new AtomicInteger();
        CountDownLatch fired = new CountDownLatch(1);
        ScriptRunner runner = (request, timeoutMs) -> {
            calls.incrementAndGet();
            fired.countDown();
            return Map.of("edits", List.of());
        };
        ScriptHook hook = new ScriptHook(editor,
                List.of(new PythonScript("hooks/burst.py", 1, true, List.of("edit"), 120, 2000)),
                runner, s -> { });
        editor.addListener(hook);
        try {
            editor.executeCommand(new SetNodeValueCommand(a, "10"));
            editor.executeCommand(new SetNodeValueCommand(b, "20"));
            editor.executeCommand(new SetNodeValueCommand(c, "30"));
            Assert.assertTrue(fired.await(3, TimeUnit.SECONDS));
            Thread.sleep(400); // debounce window well past
            Assert.assertEquals(calls.get(), 1, "a burst of 3 edits must coalesce into one script run");
        } finally {
            hook.shutdown();
        }
    }

    @Test
    public void depthLimitBlocksScheduling() throws Exception {
        TreeEditorModel editor = editorOf("{\n  \"a\": 1\n}\n");
        EditNodeAbstract a = findByName(editor.getTree().getRoot(), "a");
        AtomicInteger calls = new AtomicInteger();
        ScriptHook hook = new ScriptHook(editor,
                List.of(new PythonScript("hooks/depth.py", 1, true, List.of("edit"), 20, 1000)),
                (request, timeoutMs) -> {
                    calls.incrementAndGet();
                    return Map.of("edits", List.of());
                }, s -> { });
        editor.addListener(hook);
        try {
            Field depthField = ScriptHook.class.getDeclaredField("depth");
            depthField.setAccessible(true);
            AtomicInteger depth = (AtomicInteger) depthField.get(hook);
            depth.set(ScriptHook.MAX_DEPTH);
            editor.executeCommand(new SetNodeValueCommand(a, "99"));
            Thread.sleep(300);
            Assert.assertEquals(calls.get(), 0, "depth limit must block script scheduling");
        } finally {
            hook.shutdown();
        }
    }

    // ==================== PythonProcessBridge with a fake process ====================

    /** Minimal Process over piped streams; responder mode answers JSON-lines requests, crash mode EOFs at once. */
    private static final class FakeProcess extends Process {

        private final PipedInputStream stdoutRead = new PipedInputStream();
        private final PipedOutputStream stdoutWrite;
        private final PipedOutputStream stdinWrite;
        private volatile boolean alive = true;

        FakeProcess(boolean crash) throws IOException {
            PipedInputStream stdinRead = new PipedInputStream();
            stdinWrite = new PipedOutputStream(stdinRead);
            stdoutWrite = new PipedOutputStream(stdoutRead);
            if (crash) {
                stdoutWrite.close(); // reader sees EOF immediately -> dead
                alive = false;
            } else {
                Thread responder = new Thread(() -> {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(stdinRead, StandardCharsets.UTF_8));
                         BufferedWriter w = new BufferedWriter(new OutputStreamWriter(stdoutWrite, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            Map<String, Object> req = RestJson.asObject(RestJson.parse(line), "req");
                            long id = RestJson.asLong(req.get("id"), "id");
                            w.write(RestJson.write(Map.of("id", id, "edits", List.of(), "log", "ok")));
                            w.write('\n');
                            w.flush();
                        }
                    } catch (Exception ignored) {
                        // pipe closed
                    }
                    alive = false;
                });
                responder.setDaemon(true);
                responder.start();
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return stdinWrite;
        }

        @Override
        public InputStream getInputStream() {
            return stdoutRead;
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
        }

        @Override
        public Process destroyForcibly() {
            alive = false;
            return this;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }

    @Test
    public void bridgeRoundTripsJsonLinesOverSubprocess() throws Exception {
        try (PythonProcessBridge bridge = new PythonProcessBridge(List.of("python", "-u"),
                command -> new FakeProcess(false))) {
            Map<String, Object> resp = bridge.call(
                    Map.of("type", "onEdit", "script", "hooks/x.py", "tree", "{}"), 2000);
            Assert.assertEquals(resp.get("log"), "ok");
            Assert.assertTrue(bridge.isAlive());
        }
    }

    @Test
    public void bridgeSurvivesSubprocessCrash() throws Exception {
        try (PythonProcessBridge bridge = new PythonProcessBridge(List.of("python", "-u"),
                command -> new FakeProcess(true))) {
            try {
                bridge.call(Map.of("type", "onEdit", "script", "hooks/x.py"), 200);
                Assert.fail("expected an IOException after the crash");
            } catch (Exception e) {
                Assert.assertTrue(e instanceof IOException, "expected IOException, got " + e);
            }
            Assert.assertFalse(bridge.isAlive(), "crashed process must be marked dead");
            // the bridge itself is still usable (restart on next call) — no exception escapes call() as a crash
        }
    }
}
