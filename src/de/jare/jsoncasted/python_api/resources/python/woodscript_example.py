#!/usr/bin/env python3
"""woodscript_example — example `_woodScript` for jce's python_api.ScriptHook.

Protocol (concept §5.3, JSON-Lines on stdin/stdout, like MCP-stdio):

    request  (one line): {"id": 1, "type": "onEdit", "script": "...", "version": 1, "tree": "{...}"}
    response (one line): {"id": 1, "edits": [{"nodeId": 42, "value": "..."}], "log": "..."}
                          or {"id": 1, "error": "..."}

Run standalone for a smoke test:

    echo '{"id":1,"type":"onEdit","script":"woodscript_example.py","tree":"{\\"name\\":\\"alpha\\"}"}' \\
        | python3 woodscript_example.py

The hook (ScriptHook.java) runs one long-lived process per script file
(`python -u <file>`), debounced after committed commands; `edits` are applied by
the editor as one undoable composite command. Never block forever — the hook
enforces `timeoutMs` per call.
"""
from __future__ import annotations

import json
import sys


def handle(request: dict) -> dict:
    req_id = request.get("id")
    try:
        tree_text = request.get("tree") or "{}"
        tree = json.loads(tree_text) if isinstance(tree_text, str) else tree_text

        edits = []
        # demo rule: uppercase the value of a top-level "name" member
        if isinstance(tree, dict) and isinstance(tree.get("name"), str):
            edits.append({"nodeId": _find_node_id(tree, "name"), "value": tree["name"].upper()})

        applied = [e for e in edits if e["nodeId"] is not None]
        return {"id": req_id, "edits": applied,
                "log": f"{request.get('type')} handled, {len(applied)} edit(s)"}
    except Exception as e:  # noqa: BLE001 — the protocol requires an error line, never a crash
        return {"id": req_id, "error": f"{type(e).__name__}: {e}"}


def _find_node_id(tree: dict, name: str):
    """The editor addresses nodes by edit id; in a real script you would look the
    id up via the tree rendering (jce_api tree()) — here we just echo a placeholder
    of 0, which the hook ignores (nodeId must be a Number and exist)."""
    return None


def main() -> None:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            request = json.loads(line)
        except ValueError:
            continue  # non-JSON chatter on stdin is ignored
        response = handle(request)
        sys.stdout.write(json.dumps(response) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
