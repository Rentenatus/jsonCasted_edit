"""Security probes against the live RestServer: raw-socket Host/Authorization checks,
path containment, response hygiene."""
import json
import re
import socket
import urllib.request

import pytest


def _raw(port, request_text):
    with socket.create_connection(("127.0.0.1", port), timeout=5) as s:
        s.sendall(request_text.encode())
        chunks = []
        while True:
            b = s.recv(65536)
            if not b:
                break
            chunks.append(b)
        return b"".join(chunks).decode("utf-8", "replace")


class TestRawSocket:
    def test_dns_rebinding_host_403(self, rest):
        client, _ = rest
        port = int(client.base.rsplit(":", 1)[1])
        r = _raw(port, f"GET /sessions HTTP/1.1\r\nHost: evil.example.com\r\n"
                       f"Authorization: Bearer {client.token}\r\nConnection: close\r\n\r\n")
        assert r.startswith("HTTP/1.1 403")
        assert "host not allowed" in r

    def test_no_token_401(self, rest):
        client, _ = rest
        port = int(client.base.rsplit(":", 1)[1])
        r = _raw(port, f"GET /sessions HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nConnection: close\r\n\r\n")
        assert r.startswith("HTTP/1.1 401")

    def test_bad_json_body_400(self, rest):
        client, _ = rest
        port = int(client.base.rsplit(":", 1)[1])
        r = _raw(port, f"POST /sessions HTTP/1.1\r\nHost: localhost\r\n"
                       f"Authorization: Bearer {client.token}\r\nContent-Type: application/json\r\n"
                       f"Content-Length: 2\r\nConnection: close\r\n\r\n" + "{}"[:-1] + "{")
        assert r.startswith("HTTP/1.1 400")

    def test_unknown_route_404(self, rest):
        client, _ = rest
        port = int(client.base.rsplit(":", 1)[1])
        r = _raw(port, f"GET /nope HTTP/1.1\r\nHost: localhost\r\n"
                       f"Authorization: Bearer {client.token}\r\nConnection: close\r\n\r\n")
        assert r.startswith("HTTP/1.1 404")


class TestContainment:
    @pytest.mark.parametrize("path", [
        "C:/Windows/win.ini",
        "/etc/passwd",
    ])
    def test_outside_roots_403(self, rest, path):
        from jce_api import RestError
        client, _ = rest
        with pytest.raises(RestError) as exc:
            client.load(path)
        assert exc.value.status == 403

    def test_traversal_403(self, rest, tmp_path):
        from jce_api import RestError
        client, data_dir = rest
        secret = data_dir.parent / "secret.txt"
        secret.write_text('{"secret": true}', encoding="utf-8")
        with pytest.raises(RestError) as exc:
            client.load(str(data_dir / ".." / "secret.txt"))
        assert exc.value.status == 403


class TestResponseHygiene:
    def test_headers_and_json_body(self, rest):
        client, _ = rest
        req = urllib.request.Request(client.base + "/health")
        req.add_header("Authorization", "Bearer " + client.token)
        with urllib.request.urlopen(req, timeout=5) as resp:
            assert resp.headers.get("Content-Type", "").startswith("application/json")
            assert resp.headers.get("X-Content-Type-Options") == "nosniff"
            assert json.loads(resp.read().decode()) == {"status": "ok"}
