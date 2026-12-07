"""jce_api — Python client for jsonCasted_edit (jce).

Two modes (docs/konzepts/CONCEPT_REST_Python_API.md §4):

  A) JPype in-process — Python hosts the JVM and calls JsonEditServer directly
     (analog `pip install bpy`: the wheel pins a JVM/jce version pair).
  B) REST — Python talks HTTP to jce's `server/rest` (127.0.0.1, bearer token).
     Standard for external/CI clients; no JPype needed.

Mode A example::

    import jce_api
    jce = jce_api.JceApi.connect(classpath=["jsoncasted-edit.jar", "jsoncasted.jar"])
    s = jce.load("D:/data/config.json")
    print(jce.tree(s))
    node = jce.find_by_name(s, "name")
    jce.set_value(s, node["id"], "beta")
    print(jce.diff(s))
    jce.save(s)

Mode B example (jce running `RestServer.main` on port 8791)::

    rest = jce_api.RestClient(port=8791, token="<token from server stdout>")
    s = rest.load("D:/data/config.json")
    print(rest.tree(s))
    node = rest.find_by_name(s, "name")
    rest.edit(s, node["id"], "beta")
    rest.save(s)

Version pinning: JPype wheel ↔ Python version, jce jar ↔ this module. Keep them in
one requirements/lock file together with the jce jar version.
"""
from __future__ import annotations

import json
import urllib.error
import urllib.parse
import urllib.request

__all__ = ["JceApi", "RestClient", "RestError"]


def _q(segment: str) -> str:
    """Percent-encodes one path segment (session ids may contain '#', '.', ...)."""
    return urllib.parse.quote(str(segment), safe="")


# ---------------------------------------------------------------------------
# Mode A: JPype in-process (Python hosts the JVM)
# ---------------------------------------------------------------------------

class JceApi:
    """Thin facade over de.jare.jsoncasted.server.JsonEditServer (via JPype).

    Only for trusted Python tools — JPype gives no sandbox isolation (concept §4.1).
    """

    def __init__(self, server):
        self._s = server

    @classmethod
    def connect(cls, classpath, allowed_roots=()):
        """Starts the JVM (once) with the given jars and opens a JsonEditServer.

        classpath: iterable of jar paths (jce + jc). allowed_roots: directories
        sessions may load/save from; empty = all local paths (same semantics as
        the REST server).
        """
        import jpype
        from jpype import JClass

        if not jpype.isJVMStarted():
            jpype.startJVM(classpath=[str(c) for c in classpath])
        JsonEditServer = JClass("de.jare.jsoncasted.server.JsonEditServer")
        JArrayList = JClass("java.util.ArrayList")
        JPath = JClass("java.nio.file.Path")
        roots = JArrayList()
        for r in allowed_roots:
            roots.add(JPath.of(str(r)))
        return cls(JsonEditServer(roots))

    # -- sessions -----------------------------------------------------------
    def load(self, path: str) -> str:
        return str(self._s.load(str(path)))

    def load_with_model(self, path: str, descriptor_file: str) -> str:
        return str(self._s.loadWithModel(str(path), str(descriptor_file)))

    def sessions(self):
        return [
            {"id": str(i.name()), "path": str(i.path()),
             "nodes": int(i.nodes()), "modelLoaded": bool(i.modelLoaded())}
            for i in self._s.listSessions()
        ]

    def close(self, session: str) -> None:
        self._s.close(session)

    # -- navigation ---------------------------------------------------------
    def tree(self, session: str, node_id: int | None = None) -> str:
        return str(self._s.tree(session) if node_id is None
                   else self._s.tree(session, int(node_id)))

    @staticmethod
    def _node_info(i) -> dict:
        return {"id": int(i.id()), "name": str(i.name()), "value": str(i.value())}

    def get_node(self, session: str, node_id: int) -> dict:
        return self._node_info(self._s.getNode(session, int(node_id)))

    def find_by_name(self, session: str, name: str) -> dict:
        return self._node_info(self._s.findByName(session, str(name)))

    def search(self, session: str, query: str) -> dict:
        r = self._s.search(session, str(query))
        hits = [{"id": int(h.id()), "path": str(h.path()),
                 "name": str(h.name()), "value": str(h.value())} for h in r.hits()]
        return {"hits": hits, "scanned": int(r.scanned()), "truncated": bool(r.truncated())}

    # -- edit / history -----------------------------------------------------
    def validate(self, session: str) -> str:
        return str(self._s.validate(session))

    def set_value(self, session: str, node_id: int, value: str) -> None:
        self._s.setValue(session, int(node_id), None if value is None else str(value))

    def undo(self, session: str) -> None:
        self._s.undo(session)

    def redo(self, session: str) -> None:
        self._s.redo(session)

    def diff(self, session: str) -> str:
        return str(self._s.diff(session))

    def save(self, session: str) -> None:
        self._s.save(session)


# ---------------------------------------------------------------------------
# Mode B: REST client (urllib, zero dependencies)
# ---------------------------------------------------------------------------

class RestError(Exception):
    def __init__(self, status: int, body: dict):
        self.status = status
        self.body = body
        err = body.get("error", {})
        super().__init__(f"HTTP {status} {err.get('type', '')}: {err.get('message', body)}")


class RestClient:
    """Client for jce `server/rest` (concept §3.2 route table).

    The server binds 127.0.0.1 only and requires `Authorization: Bearer <token>`;
    print the token from the server's stdout at start (or set JSONCASTED_REST_TOKEN).
    """

    def __init__(self, port: int, token: str, host: str = "127.0.0.1"):
        self.base = f"http://{host}:{port}"
        self.token = token

    def _req(self, method: str, path: str, body: dict | None = None):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("Authorization", "Bearer " + self.token)
        if data is not None:
            req.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            payload = e.read().decode("utf-8")
            try:
                return e.code, json.loads(payload)
            except ValueError:
                return e.code, {"error": {"type": "HTTP", "message": payload}}

    @staticmethod
    def _check(status: int, body: dict, expected=(200, 201)) -> dict:
        if status not in expected:
            raise RestError(status, body)
        return body

    def health(self) -> dict:
        return self._check(*self._req("GET", "/health"))

    def load(self, path: str, model: str | None = None) -> str:
        body = {"path": str(path)}
        if model:
            body["model"] = str(model)
        return self._check(*self._req("POST", "/sessions", body))["id"]

    def sessions(self):
        return self._check(*self._req("GET", "/sessions"))

    def close(self, session: str) -> None:
        self._check(*self._req("DELETE", f"/sessions/{_q(session)}"))

    def tree(self, session: str, node_id: int | None = None) -> str:
        path = f"/sessions/{_q(session)}/tree" + (f"?nodeId={int(node_id)}" if node_id is not None else "")
        return self._check(*self._req("GET", path))["tree"]

    def get_node(self, session: str, node_id: int) -> dict:
        return self._check(*self._req("GET", f"/sessions/{_q(session)}/node/{int(node_id)}"))

    def find_by_name(self, session: str, name: str) -> dict:
        from urllib.parse import quote
        return self._check(*self._req("GET", f"/sessions/{_q(session)}/find?name={quote(str(name))}"))

    def search(self, session: str, query: str) -> dict:
        from urllib.parse import quote
        return self._check(*self._req("GET", f"/sessions/{_q(session)}/search?q={quote(str(query))}"))

    def validate(self, session: str) -> str:
        return self._check(*self._req("POST", f"/sessions/{_q(session)}/validate"))["validation"]

    def edit(self, session: str, node_id: int, value: str) -> dict:
        return self._check(*self._req("POST", f"/sessions/{_q(session)}/edit",
                                       {"nodeId": int(node_id), "value": value}))

    def undo(self, session: str) -> dict:
        return self._check(*self._req("POST", f"/sessions/{_q(session)}/undo"))

    def redo(self, session: str) -> dict:
        return self._check(*self._req("POST", f"/sessions/{_q(session)}/redo"))

    def diff(self, session: str) -> str:
        return self._check(*self._req("GET", f"/sessions/{_q(session)}/diff"))["diff"]

    def save(self, session: str) -> dict:
        return self._check(*self._req("POST", f"/sessions/{_q(session)}/save"))
