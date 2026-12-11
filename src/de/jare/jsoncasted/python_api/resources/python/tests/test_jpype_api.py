"""JceApi (Modus A, JPype) — in-process gegen die echte jce JsonEditServer.
Deckt die JPype-Fassade in jce_api.py ab (connect, load, sessions, tree, nodes,
search, edit/undo/redo/diff/save/validate, close)."""
import pytest

jpype = pytest.importorskip("jpype")

from jce_api import JceApi


@pytest.fixture(scope="module")
def jce(jvm, jce_classpath, rest_server):
    client, data_dir = rest_server
    api = JceApi.connect(classpath=jce_classpath.split(__import__("os").pathsep),
                         allowed_roots=[str(data_dir)])
    return api, data_dir


def test_full_flow(jvm, jce_classpath, rest_server, tmp_path):
    client, data_dir = rest_server
    # frische Fixture (andere Tests saven evtl. hinein)
    (data_dir / "config.json").write_text(
        '{\n  "name": "alpha",\n  "count": 1,\n'
        '  "mainLogging": { "level": "10", "path": "./" },\n'
        '  "comments": ["a", "b"]\n}\n', encoding="utf-8")
    import os
    api = JceApi.connect(classpath=jce_classpath.split(os.pathsep),
                         allowed_roots=[str(data_dir)])

    s = api.load(str(data_dir / "config.json"))
    assert s == "config.json"
    sessions = api.sessions()
    assert len(sessions) == 1 and sessions[0]["nodes"] >= 4

    tree = api.tree(s)
    assert "name" in tree

    node = api.find_by_name(s, "name")
    assert node["name"] == "name" and "alpha" in node["value"]
    assert api.get_node(s, node["id"])["id"] == node["id"]
    assert api.tree(s, node["id"])  # subtree

    hits = api.search(s, "alpha")
    assert hits["truncated"] is False and any(h["name"] == "name" for h in hits["hits"])

    assert "(no changes)" in api.diff(s)
    api.set_value(s, node["id"], "gamma")
    assert "gamma" in api.diff(s)
    api.undo(s)
    assert "(no changes)" in api.diff(s)
    api.redo(s)
    assert "gamma" in api.diff(s)

    api.save(s)
    assert "gamma" in (data_dir / "config.json").read_text(encoding="utf-8")
    assert "error(s)" in api.validate(s)

    api.close(s)
    assert api.sessions() == []

    # load_with_model: python-exportierte Description in-process laden + validieren
    import jce_model_export as exp
    from pydantic import BaseModel

    class Cfg(BaseModel):
        name: str
        count: int

    descr_file = data_dir / "py_descr.json"
    exp.write_description(exp.export_description(Cfg, model_name="PyCfg"), str(descr_file))
    s2 = api.load_with_model(str(data_dir / "config.json"), str(descr_file))
    assert api.sessions()[-1]["modelLoaded"] is True
    assert "PyCfg" in api.validate(s2)
    api.close(s2)


def test_connect_starts_jvm_when_not_started(jvm, monkeypatch):
    """Branch in JceApi.connect: jpype.startJVM(...) when the JVM is not running yet."""
    calls = {}
    monkeypatch.setattr(jpype, "isJVMStarted", lambda: False)
    monkeypatch.setattr(jpype, "startJVM", lambda **kw: calls.update(kw))
    api = JceApi.connect(classpath=["some.jar"], allowed_roots=[])
    assert calls.get("classpath") == ["some.jar"]
    assert api is not None
