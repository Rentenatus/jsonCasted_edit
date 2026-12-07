"""End-to-end _woodScript hook test via JPype: this pytest process hosts the JVM,
loads a hooked JSON file into a real jce TreeEditorModel, attaches the real
ScriptHook with a real PythonProcessBridge (subprocess = this python running
assets/hooks/upper_name.py), executes a user edit — and the script's edit lands
as one composite undo step."""
import sys
import time

import pytest

jpype = pytest.importorskip("jpype")


@pytest.fixture(scope="module")
def hook_run(jvm, hooked_file, tmp_path_factory):
    from jpype import JClass

    JFile = JClass("java.io.File")
    JList = JClass("java.util.ArrayList")
    JsonTreeConverter = JClass("de.jare.jsoncasted.editor.core.JsonTreeConverter")
    TreeEditorModel = JClass("de.jare.jsoncasted.editor.TreeEditorModel")
    SetNodeValueCommand = JClass("de.jare.jsoncasted.editor.command.SetNodeValueCommand")
    PythonProcessBridge = JClass("de.jare.jsoncasted.python_api.PythonProcessBridge")
    ScriptHook = JClass("de.jare.jsoncasted.python_api.ScriptHook")

    @jpype.JImplements("java.util.function.Consumer")
    class StatusCollector:
        def __init__(self):
            self.lines = []

        @jpype.JOverride
        def accept(self, s):
            self.lines.append(str(s))

    tree = JsonTreeConverter.fromJsonFile(JFile(str(hooked_file)))
    assert tree.getWoodScriptNode() is not None, "_woodScript must be captured on import"
    editor = TreeEditorModel(tree)

    status = StatusCollector()
    cmd = JList()
    cmd.add(sys.executable)
    cmd.add("-u")
    bridge = PythonProcessBridge(cmd)
    hook = ScriptHook.attach(editor, bridge, status)
    try:
        root = tree.getRoot()

        def find(name, node=None):
            node = node if node is not None else root
            for i in range(node.getChildCount()):
                c = node.getChildAt(i)
                if str(c.getName()) == name:
                    return c
                r = find(name, c)
                if r is not None:
                    return r
            return None

        name_node = find("name")
        count_node = find("count")
        assert str(name_node.getValue()) == "alpha"
        undo_before = editor.undoSize()

        editor.executeCommand(SetNodeValueCommand(count_node, "42"))
        deadline = time.time() + 10
        while time.time() < deadline and not any("applied 1 edit(s)" in l for l in status.lines):
            time.sleep(0.1)

        yield {
            "name": str(find("name").getValue()),
            "count": str(find("count").getValue()),
            "undo_size": editor.undoSize(),
            "undo_before": undo_before,
            "status": list(status.lines),
            "bridge_alive": bridge.isAlive(),
        }
    finally:
        hook.shutdown()
        bridge.close()


def test_script_edit_applied_as_one_composite_undo(hook_run):
    assert hook_run["count"] == "42"                    # user edit
    assert hook_run["name"] == "ALPHA"                  # script edit applied
    assert hook_run["undo_size"] == hook_run["undo_before"] + 2  # user edit + 1 composite
    assert any("applied 1 edit(s)" in l and "ALPHA" in l for l in hook_run["status"])
    assert hook_run["bridge_alive"]
