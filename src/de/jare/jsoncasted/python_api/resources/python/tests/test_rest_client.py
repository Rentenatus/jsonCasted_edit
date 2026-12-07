"""REST client suite: full session lifecycle, edit/undo/redo/diff/save, error mapping."""
import json
import urllib.error
import urllib.request

import pytest

from jce_api import RestClient, RestError, _q


class TestHealthAndAuth:
    def test_health(self, rest):
        client, _ = rest
        assert client.health() == {"status": "ok"}

    def test_wrong_token_rejected(self, rest):
        client, _ = rest
        port = client.base.rsplit(":", 1)[1]
        with pytest.raises(RestError) as exc:
            RestClient(port=int(port), token="wrong").sessions()
        assert exc.value.status == 401

    def test_missing_token_rejected(self, rest):
        client, _ = rest
        req = urllib.request.Request(client.base + "/sessions")
        with pytest.raises(urllib.error.HTTPError) as exc:
            urllib.request.urlopen(req, timeout=5)
        assert exc.value.code == 401


class TestSessionLifecycle:
    def test_full_flow(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        assert s == "config.json"

        sessions = client.sessions()
        assert len(sessions) == 1 and sessions[0]["id"] == "config.json"
        assert sessions[0]["nodes"] >= 4

        tree = client.tree(s)
        assert "name" in tree and "count" in tree

        node = client.find_by_name(s, "name")
        assert node["name"] == "name" and "alpha" in node["value"]
        assert client.get_node(s, node["id"])["id"] == node["id"]

        hits = client.search(s, "alpha")
        assert hits["truncated"] is False
        assert any(h["name"] == "name" for h in hits["hits"])
        assert hits["scanned"] >= 4

        assert "(no changes)" in client.diff(s)
        r = client.edit(s, node["id"], "beta")
        assert r["action"] == "UPDATED" and r["undoable"] is True
        assert "beta" in client.diff(s)

        client.undo(s)
        assert "(no changes)" in client.diff(s)
        client.redo(s)
        assert "beta" in client.diff(s)

        assert "error(s)" in client.validate(s)
        assert "name" in client.tree(s, node["id"])

        client.save(s)
        saved = (data_dir / "config.json").read_text(encoding="utf-8")
        assert "beta" in saved and "alpha" not in saved
        assert "(no changes)" in client.diff(s)

        client.close(s)
        assert client.sessions() == []
        with pytest.raises(RestError) as exc:
            client.tree(s)
        assert exc.value.status == 404


class TestErrorMapping:
    def test_unknown_session_404(self, rest):
        client, _ = rest
        with pytest.raises(RestError) as exc:
            client.tree("nope")
        assert exc.value.status == 404 and "SESSION_NOT_FOUND" in str(exc.value)

    def test_unknown_node_404(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        with pytest.raises(RestError) as exc:
            client.get_node(s, 999999)
        assert exc.value.status == 404 and "NODE_NOT_FOUND" in str(exc.value)

    def test_parse_error_422_with_line(self, rest):
        client, data_dir = rest
        with pytest.raises(RestError) as exc:
            client.load(str(data_dir / "broken.json"))
        assert exc.value.status == 422
        body = json.dumps(exc.value.body)
        assert "PARSE_ERROR" in body and "line" in body

    def test_containment_403(self, rest):
        client, _ = rest
        with pytest.raises(RestError) as exc:
            client.load("C:/Windows/win.ini")
        assert exc.value.status == 403 and "SECURITY_ERROR" in str(exc.value)

    def test_missing_field_400(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        status, body = client._req("POST", f"/sessions/{_q(s)}/edit", {"value": "x"})
        assert status == 400 and body["error"]["type"] == "INVALID_PARAMS"

    def test_malformed_body_400(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        # raw malformed body via urllib
        req = urllib.request.Request(f"{client.base}/sessions/{_q(s)}/edit", data=b"{oops",
                                     method="POST")
        req.add_header("Authorization", "Bearer " + client.token)
        with pytest.raises(urllib.error.HTTPError) as exc:
            urllib.request.urlopen(req, timeout=5)
        assert exc.value.code == 400

    def test_unknown_route_404(self, rest):
        client, _ = rest
        status, body = client._req("GET", "/bogus")
        assert status == 404

    def test_wrong_method_405(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        status, _ = client._req("DELETE", f"/sessions/{_q(s)}/tree")
        assert status == 405


class TestRestError:
    def test_rest_error_str_carries_type_and_message(self):
        e = RestError(422, {"error": {"type": "PARSE_ERROR", "message": "bad json", "line": 3}})
        assert e.status == 422
        assert "PARSE_ERROR" in str(e) and "bad json" in str(e)

    def test_non_json_http_error_body_falls_back(self, rest, monkeypatch):
        """_req: HTTPError mit nicht-JSON-Body -> generischer HTTP-Fehlereintrag."""
        import urllib.error
        import urllib.request

        client, _ = rest

        def fake_urlopen(req, timeout=None):
            raise urllib.error.HTTPError(req.full_url, 502, "Bad Gateway", {}, io_bytes(b"<html>502</html>"))

        def io_bytes(b):
            import io
            return io.BytesIO(b)

        monkeypatch.setattr(urllib.request, "urlopen", fake_urlopen)
        status, body = client._req("GET", "/health")
        assert status == 502
        assert body["error"]["type"] == "HTTP" and "502" in body["error"]["message"]

    def test_duplicate_session_id_with_hash_is_addressable(self, rest):
        """Second load of the same file gets id 'config.json#2' — the client must
        percent-encode the '#', otherwise the URL fragment eats it (regression)."""
        client, data_dir = rest
        s1 = client.load(str(data_dir / "config.json"))
        s2 = client.load(str(data_dir / "config.json"))
        assert s2 != s1 and s2.startswith("config.json#")
        node = client.find_by_name(s2, "count")
        r = client.edit(s2, node["id"], "99")
        assert r["action"] == "UPDATED"
        assert client.get_node(s2, node["id"])["value"] == "99"
        client.close(s1)
        client.close(s2)
