"""woodScript protocol tests: the example hook as a JSON-Lines subprocess,
driven exactly like PythonProcessBridge drives it."""
import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

HOOK = Path(__file__).resolve().parent.parent / "woodscript_example.py"


@pytest.fixture()
def hook_proc():
    proc = subprocess.Popen([sys.executable, "-u", str(HOOK)],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    yield proc
    proc.stdin.close()
    proc.wait(timeout=5)


def _call(proc, req):
    proc.stdin.write(json.dumps(req) + "\n")
    proc.stdin.flush()
    line = proc.stdout.readline()
    assert line.strip(), "hook must answer every request line"
    return json.loads(line)


def test_id_echoed_and_log_present(hook_proc):
    r = _call(hook_proc, {"id": 1, "type": "onEdit", "script": str(HOOK),
                          "tree": json.dumps({"name": "alpha"})})
    assert r["id"] == 1
    assert "onEdit" in r["log"]
    assert isinstance(r["edits"], list)


def test_sequential_calls(hook_proc):
    assert _call(hook_proc, {"id": 2, "type": "onUndo", "tree": "{}"})["id"] == 2
    assert "onUndo" in _call(hook_proc, {"id": 3, "type": "onUndo", "tree": "{}"})["log"]


def test_bad_tree_yields_error_line_and_process_survives(hook_proc):
    r = _call(hook_proc, {"id": 4, "type": "onEdit", "tree": "{not json"})
    assert "error" in r
    assert hook_proc.poll() is None
    assert _call(hook_proc, {"id": 5, "type": "onEdit", "tree": "{}"})["id"] == 5


def test_clean_exit_on_eof():
    proc = subprocess.Popen([sys.executable, "-u", str(HOOK)],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    proc.stdin.close()
    assert proc.wait(timeout=5) == 0
