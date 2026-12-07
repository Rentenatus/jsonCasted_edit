"""Limits, truncation and concurrency against the live RestServer."""
import json
import threading

import pytest

from jce_api import RestError, _q


class TestLimits:
    def test_session_limit_413(self, rest):
        client, data_dir = rest
        opened = []
        try:
            for i in range(25):
                p = data_dir / f"s{i}.json"
                p.write_text('{"n": %d, "tag": "x%d"}\n' % (i, i), encoding="utf-8")
                opened.append(client.load(str(p)))
            pytest.fail("21st session should have been rejected")
        except RestError as e:
            assert e.status == 413 and "LIMIT_EXCEEDED" in str(e)
        assert len(client.sessions()) == 20
        for s in opened[:20]:
            client.close(s)

    def test_file_size_limit_413(self, rest):
        client, data_dir = rest
        big = data_dir / "big.json"
        big.write_text('{"pad": "' + "y" * (11 * 1024 * 1024) + '"}', encoding="utf-8")
        with pytest.raises(RestError) as exc:
            client.load(str(big))
        assert exc.value.status == 413 and "LIMIT_EXCEEDED" in str(exc.value)

    def test_search_truncation(self, rest):
        client, data_dir = rest
        many = data_dir / "many_hits.json"
        many.write_text(json.dumps({f"k{i}": "needle" for i in range(600)}), encoding="utf-8")
        s = client.load(str(many))
        r = client.search(s, "needle")
        assert len(r["hits"]) == 500
        assert r["truncated"] is True
        assert r["scanned"] == 601
        client.close(s)


class TestConcurrency:
    def test_parallel_edits_consistent(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        node = client.find_by_name(s, "count")
        errors = []

        def worker(w):
            try:
                for i in range(25):
                    client.edit(s, node["id"], str(w * 1000 + i))
            except Exception as e:  # noqa: BLE001
                errors.append(e)

        threads = [threading.Thread(target=worker, args=(w,)) for w in range(8)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        assert not errors, str(errors[:2])
        final = client.get_node(s, node["id"])["value"]
        assert final.isdigit() and int(final) < 8000
        assert "count" in client.diff(s)
        client.close(s)

    def test_undo_storm_bottoms_out(self, rest):
        client, data_dir = rest
        s = client.load(str(data_dir / "config.json"))
        node = client.find_by_name(s, "count")
        client.edit(s, node["id"], "7")
        for _ in range(300):
            status, _ = client._req("POST", f"/sessions/{_q(s)}/undo")
            if status != 200:
                break
        status, body = client._req("POST", f"/sessions/{_q(s)}/undo")
        assert status == 500 and body["error"]["type"] == "COMMAND_FAILED"
        client.close(s)
