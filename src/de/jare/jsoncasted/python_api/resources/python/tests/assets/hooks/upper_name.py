#!/usr/bin/env python3
"""Sandbox woodScript: uppercases the value of the 'name' member.
Finds the node id in the hook request's treeView (id=... annotated rendering)."""
import json
import re

try:
    import json5
    _loads = json5.loads
except ImportError:
    _loads = json.loads  # strict JSON only without json5
import sys

def handle(req):
    rid = req.get("id")
    try:
        node_id = None
        for line in req.get("treeView", "").splitlines():
            mm = re.search(r"name\s*=\s*name\b.*?id=(\d+)", line)
            if mm:
                node_id = int(mm.group(1))
                break
        tree = req.get("tree")
        tree = _loads(tree) if isinstance(tree, str) else (tree or {})  # jce writer may emit wood-JSON (unquoted keys)
        val = tree.get("name")
        if node_id is None or not isinstance(val, str):
            return {"id": rid, "edits": [], "log": "no name node found"}
        return {"id": rid, "edits": [{"nodeId": node_id, "value": val.upper()}],
                "log": f"uppercased name {val!r} -> {val.upper()!r} (nodeId={node_id})"}
    except Exception as e:
        return {"id": rid, "error": f"{type(e).__name__}: {e}"}

for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    try:
        req = json.loads(line)
    except ValueError:
        continue
    sys.stdout.write(json.dumps(handle(req)) + "\n")
    sys.stdout.flush()
