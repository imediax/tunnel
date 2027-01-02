"""Integration and unit tests for Tunnel backend (db.py & app.py)."""

import base64
import http.client
import io
import json
import os
import socket
import sqlite3
import tempfile
import threading
import time
import unittest
from urllib import error as urllib_error
from urllib import request as urllib_request

import app as app_module
import db as db_module
import security as security_module
from db import ConcurrencyConflictError, FirestoreRoomDB, MAX_FIRESTORE_COMMIT_WRITES, SQLiteRoomDB, _hash_token


def _http_json(base_url, method, path, body=None, headers=None):
    hdrs = dict(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    req = urllib_request.Request(f"{base_url}{path}", data=data, headers=hdrs, method=method)
    try:
        with urllib_request.urlopen(req, timeout=5) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {}), dict(resp.headers)
    except urllib_error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            parsed = json.loads(raw) if raw else {}
        except Exception:
            parsed = {"raw": raw}
        return e.code, parsed, dict(e.headers)


class TestTunnelBackend(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self._tmp.name, "test_tunnel.db")
        self.db = SQLiteRoomDB(db_path=self.db_path)
        self.server = app_module.create_server("127.0.0.1", 0, self.db)
        port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self._tmp.cleanup()

    def test_health_config_and_static_routes(self):
        status, data, hdrs = _http_json(self.base_url, "GET", "/health")
        self.assertEqual(status, 200)
        self.assertEqual(data, {"status": "ok"})
        self.assertEqual(hdrs.get("X-Frame-Options"), "DENY")
        self.assertEqual(hdrs.get("Referrer-Policy"), "no-referrer")

        status, cfg, _ = _http_json(self.base_url, "GET", "/api/config")
        self.assertEqual(status, 200)
        self.assertEqual(cfg["protocol"], "tunnel-v1")

        # SPA route /r/<room_id> returns HTML
        req = urllib_request.Request(f"{self.base_url}/r/SomeValidRoomId1234", method="GET")
        with urllib_request.urlopen(req, timeout=5) as resp:
            self.assertEqual(resp.status, 200)
            html = resp.read().decode("utf-8")
            self.assertIn("Tunnel", html)

        # Direct static access to protected manifests/entry files blocked
        for blocked in ("/static/index.html", "/static/sw.js", "/static/assetlinks.json", "/static/manifest.webmanifest"):
            st, _, hdrs = _http_json(self.base_url, "GET", blocked)
            self.assertEqual(st, 404, f"Expected 404 for {blocked}")
            self.assertEqual(hdrs.get("X-Frame-Options"), "DENY")

        # Android App Links assetlinks.json contains ONLY release SHA-256
        status, links, link_hdrs = _http_json(self.base_url, "GET", "/.well-known/assetlinks.json")
        self.assertEqual(status, 200)
        self.assertIn("application/json", link_hdrs.get("Content-Type", ""))
        self.assertIsInstance(links, list)
        self.assertEqual(links[0]["target"]["package_name"], "com.imediax.tunnel")
        fps = links[0]["target"]["sha256_cert_fingerprints"]
        self.assertEqual(len(fps), 1)
        self.assertTrue(fps[0].startswith("3F:6C:EB:"))

    def test_full_pairing_messaging_ack_and_burn_lifecycle(self):
        host_fp = "a" * 64
        guest_pub = "BKpOsS3et3IDZsgtSYrWwWc0I9jmR41UD4ZmXb-T2HvVem--yjDl0v3u342-O0HQ3GGigG7dIeSbNY0tcRTZAEI"

        # 1. Host creates room
        st, created, _ = _http_json(
            self.base_url,
            "POST",
            "/api/rooms",
            {"ttl_seconds": 900, "host_pub_fp": host_fp, "passphrase_required": True},
        )
        self.assertEqual(st, 201)
        self.assertIn("server_time", created)
        room_id = created["room_id"]
        host_token = created["host_token"]
        join_token = created["join_token"]

        # 2. Unauthenticated or bad-token /meta fails with 404; valid X-Chat-Token succeeds
        st, _, _ = _http_json(self.base_url, "GET", f"/api/rooms/{room_id}/meta")
        self.assertEqual(st, 404)
        st, _, _ = _http_json(
            self.base_url,
            "GET",
            f"/api/rooms/{room_id}/meta",
            headers={"X-Chat-Token": "wrong-token-value-123456"},
        )
        self.assertEqual(st, 404)

        st, meta, _ = _http_json(
            self.base_url,
            "GET",
            f"/api/rooms/{room_id}/meta",
            headers={"X-Chat-Token": join_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(meta["status"], "waiting")
        self.assertEqual(meta["host_pub_fp"], host_fp)
        self.assertTrue(meta["passphrase_required"])
        self.assertIn("server_time", meta)

        # 3. Wrong join token rejected uniformly with 403; malformed P-256 pub rejected with 400
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/join",
            {"guest_pub": guest_pub},
            headers={"X-Chat-Token": "wrong-token"},
        )
        self.assertEqual(st, 403)
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/join",
            {"guest_pub": "A" * 87},
            headers={"X-Chat-Token": join_token},
        )
        self.assertEqual(st, 400)

        # 4. Guest joins with single-use join token
        st, joined, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/join",
            {"guest_pub": guest_pub},
            headers={"X-Chat-Token": join_token},
        )
        self.assertEqual(st, 200)
        self.assertIn("server_time", joined)
        guest_token = joined["guest_token"]

        # 5. Reusing join token fails uniformly with 403, and paired /meta no longer discloses room metadata
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/join",
            {"guest_pub": "BGZ1Vy5W_SGFyBS4sYn5VkW7Eby99zNhgBPtGIjZa8y4CD6r1oxeuLohA4FFFoZ_lHKsM-Yz-sOozg1fbnzTMuI"},
            headers={"X-Chat-Token": join_token},
        )
        self.assertEqual(st, 403)
        st, _, _ = _http_json(
            self.base_url,
            "GET",
            f"/api/rooms/{room_id}/meta",
            headers={"X-Chat-Token": join_token},
        )
        self.assertEqual(st, 404)

        # 6. Host polls and learns guest_pub
        st, poll_h, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/poll",
            {"ack_seq": 0},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(poll_h["status"], "paired")
        self.assertEqual(poll_h["guest_pub"], guest_pub)
        self.assertEqual(poll_h["messages"], [])

        # 7. Host sends message seq=1; out-of-order rejected; exact retry is idempotent 200; differing seq=1 is 409
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/messages",
            {"seq": 3, "ciphertext": "ZW5j", "iv": "tv1:" + "00" * 12},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 400)

        msg1_body = {"seq": 1, "ciphertext": "Y2lwaGVyMQ==", "iv": "tv1:" + "11" * 12}
        st, sent, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/messages",
            msg1_body,
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 201)
        self.assertEqual(sent["seq"], 1)
        self.assertIn("server_time", sent)

        st, retry_sent, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/messages",
            msg1_body,
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(retry_sent["seq"], 1)

        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/messages",
            {"seq": 1, "ciphertext": "ZHVw", "iv": "tv1:" + "11" * 12},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 409)

        # 8. Guest polls and receives msg 1; then acks msg 1 to burn it from server
        st, poll_g1, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/poll",
            {"ack_seq": 0},
            headers={"X-Chat-Token": guest_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(len(poll_g1["messages"]), 1)
        self.assertEqual(poll_g1["messages"][0]["ciphertext"], "Y2lwaGVyMQ==")

        st, poll_g2, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/poll",
            {"ack_seq": 1},
            headers={"X-Chat-Token": guest_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(poll_g2["messages"], [])
        self.assertEqual(poll_g2["my_ack_seq"], 1)

        # Verify DB actually deleted the acked message row
        with self.db._get_conn() as conn:
            cnt = conn.execute("SELECT COUNT(*) FROM chat_messages WHERE room_id = ?", (room_id,)).fetchone()[0]
            self.assertEqual(cnt, 0)

        # 9. Guest burns the room -> Host immediately gets 404 on next poll
        st, burned, _ = _http_json(
            self.base_url,
            "DELETE",
            f"/api/rooms/{room_id}",
            headers={"X-Chat-Token": guest_token},
        )
        self.assertEqual(st, 200)
        self.assertEqual(burned["status"], "burned")

        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/poll",
            {"ack_seq": 0},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 404)

    def test_path_traversal_blocked(self):
        st, _, _ = _http_json(self.base_url, "GET", "/static/../app.py")
        self.assertEqual(st, 403)

    def test_http_smuggling_content_type_and_id_validation(self):
        # Reserved Firestore ID rejected
        st, _, _ = _http_json(
            self.base_url,
            "GET",
            "/api/rooms/__reserved__/meta",
            headers={"X-Chat-Token": "tok"},
        )
        self.assertEqual(st, 400)

        # Non-JSON Content-Type rejected with 415
        req = urllib_request.Request(
            f"{self.base_url}/api/rooms",
            data=b'{"ttl_seconds":900,"host_pub_fp":"' + b"a" * 64 + b'"}',
            headers={"Content-Type": "text/plain"},
            method="POST",
        )
        try:
            urllib_request.urlopen(req, timeout=5)
            self.fail("Expected 415")
        except urllib_error.HTTPError as e:
            self.assertEqual(e.code, 415)

        # Transfer-Encoding and duplicate Content-Length rejected via raw socket
        host, port = self.server.server_address
        with socket.create_connection((host, port), timeout=5) as sock:
            sock.sendall(
                b"POST /api/rooms HTTP/1.1\r\n"
                b"Host: 127.0.0.1\r\n"
                b"Content-Type: application/json\r\n"
                b"Transfer-Encoding: chunked\r\n"
                b"\r\n0\r\n\r\n"
            )
            resp = sock.recv(4096).decode("utf-8", errors="replace")
            self.assertIn(" 501 ", resp)

        with socket.create_connection((host, port), timeout=5) as sock:
            sock.sendall(
                b"POST /api/rooms HTTP/1.1\r\n"
                b"Host: 127.0.0.1\r\n"
                b"Content-Type: application/json\r\n"
                b"Content-Length: 2\r\n"
                b"Content-Length: 2\r\n"
                b"\r\n{}"
            )
            resp = sock.recv(4096).decode("utf-8", errors="replace")
            self.assertIn(" 400 ", resp)

    def test_proxy_ip_aggregation_and_log_sanitization(self):
        # Duplicate X-Forwarded-For headers must be combined before right-to-left hop stripping
        class FakeHeaders:
            def get_all(self, name, failobj=None):
                if name.lower() == "x-forwarded-for":
                    return ["1.2.3.4, 198.51.100.7", "203.0.113.9, 10.0.0.2"]
                return failobj or []

        fake_handler = app_module.TunnelHandler.__new__(app_module.TunnelHandler)
        fake_handler.headers = FakeHeaders()
        fake_handler.client_address = ("127.0.0.1", 12345)

        orig_env = os.environ.get("TRUST_PROXY_HOPS")
        try:
            os.environ["TRUST_PROXY_HOPS"] = "2"
            ip = fake_handler._get_client_ip()
            self.assertEqual(ip, "203.0.113.9")
        finally:
            if orig_env is None:
                os.environ.pop("TRUST_PROXY_HOPS", None)
            else:
                os.environ["TRUST_PROXY_HOPS"] = orig_env

        # Log sanitization redacts room IDs, query params, and strips CWE-117 control chars
        captured = io.StringIO()
        orig_stderr = app_module.sys.stderr
        try:
            app_module.sys.stderr = captured
            dummy = app_module.TunnelHandler.__new__(app_module.TunnelHandler)
            dummy.log_message('"%s" %s', "GET /r/SecretRoom123?k=1 HTTP/1.1\r\nInjected", "200")
        finally:
            app_module.sys.stderr = orig_stderr
        logged = captured.getvalue()
        self.assertNotIn("SecretRoom123", logged)
        self.assertNotIn("k=1", logged)
        self.assertIn("/r/[REDACTED]", logged)
        self.assertIn("?[REDACTED]", logged)
        self.assertNotIn("\r", logged)
        self.assertIn("\\x0aInjected", logged)


class TestFirestoreBurnGuarantees(unittest.TestCase):
    def _make_store(self):
        return FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")

    def test_burn_retries_on_updatetime_conflict_and_deletes_racing_message(self):
        store = self._make_store()
        room_id = "RoomBurnRetry12345"
        token = "host-secret-token"
        future_exp = 9_999_999_999
        token_hash = _hash_token(token)

        docs = [
            {
                "name": store._room_doc_name(room_id),
                "updateTime": "2026-12-05T00:00:01Z",
                "fields": store._encode_fields(
                    {
                        "host_token_hash": token_hash,
                        "guest_token_hash": None,
                        "host_seq": 2,
                        "guest_seq": 0,
                        "host_ack_seq": 0,
                        "guest_ack_seq": 0,
                        "expires_at": future_exp,
                    }
                ),
            },
            {
                "name": store._room_doc_name(room_id),
                "updateTime": "2026-12-05T00:00:02Z",
                "fields": store._encode_fields(
                    {
                        "host_token_hash": token_hash,
                        "guest_token_hash": None,
                        "host_seq": 3,
                        "guest_seq": 0,
                        "host_ack_seq": 0,
                        "guest_ack_seq": 0,
                        "expires_at": future_exp,
                    }
                ),
            },
        ]
        commits = []

        def fake_get(_name):
            return docs.pop(0)

        def fake_commit(writes):
            commits.append(writes)
            if len(commits) == 1:
                raise urllib_error.HTTPError("http://test", 412, "Precondition Failed", {}, None)
            return {}

        store._get_doc_by_name = fake_get
        store._commit_writes = fake_commit

        result = store.burn_room(room_id, token)
        self.assertEqual(result, "ok")
        self.assertEqual(len(commits), 2)
        self.assertEqual(commits[0][-1]["currentDocument"], {"updateTime": "2026-12-05T00:00:01Z"})
        self.assertEqual(commits[1][-1]["currentDocument"], {"updateTime": "2026-12-05T00:00:02Z"})
        deleted_paths = {w["delete"] for w in commits[1]}
        self.assertIn(store._msg_doc_name(room_id, "host", 3), deleted_paths)

    def test_burn_propagates_backend_failure(self):
        store = self._make_store()
        room_id = "RoomBurnFail123456"
        token = "host-secret-token"
        store._get_doc_by_name = lambda _n: {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-05T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "host_token_hash": _hash_token(token),
                    "guest_token_hash": None,
                    "host_seq": 1,
                    "guest_seq": 0,
                    "host_ack_seq": 0,
                    "guest_ack_seq": 0,
                    "expires_at": 9_999_999_999,
                }
            ),
        }

        def fail_commit(_writes):
            raise urllib_error.HTTPError("http://test", 503, "Service Unavailable", {}, None)

        store._commit_writes = fail_commit
        with self.assertRaises(urllib_error.HTTPError):
            store.burn_room(room_id, token)

    def test_cas_exhaustion_raises_concurrency_conflict_across_all_methods(self):
        store = self._make_store()
        room_id = "RoomCasExhaust123"
        host_token = "host-cas-token"
        join_token = "join-cas-token"
        future_exp = 9_999_999_999

        waiting_doc = {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-05T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "status": "waiting",
                    "host_token_hash": _hash_token(host_token),
                    "join_token_hash": _hash_token(join_token),
                    "guest_token_hash": None,
                    "host_seq": 0,
                    "guest_seq": 0,
                    "host_ack_seq": 0,
                    "guest_ack_seq": 0,
                    "expires_at": future_exp,
                }
            ),
        }
        store._get_doc_by_name = lambda _n: dict(waiting_doc)
        store._batch_get_docs = lambda names: {}
        store._commit_writes = lambda _w: (_ for _ in ()).throw(
            urllib_error.HTTPError("http://test", 412, "Precondition Failed", {}, None)
        )

        with self.assertRaises(ConcurrencyConflictError):
            store.join_room(room_id, join_token, "B" * 87)
        with self.assertRaises(ConcurrencyConflictError):
            store.burn_room(room_id, host_token)

        paired_doc = {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-05T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "status": "paired",
                    "host_token_hash": _hash_token(host_token),
                    "guest_token_hash": _hash_token("guest-cas"),
                    "host_seq": 0,
                    "guest_seq": 1,
                    "host_ack_seq": 0,
                    "guest_ack_seq": 0,
                    "expires_at": future_exp,
                }
            ),
        }
        store._get_doc_by_name = lambda _n: dict(paired_doc)
        with self.assertRaises(ConcurrencyConflictError):
            store.send_message(room_id, host_token, 1, "ZW5j", "tv1:" + "00" * 12)
        with self.assertRaises(ConcurrencyConflictError):
            store.poll_room(room_id, host_token, 1)

    def test_delete_chunks_large_write_batches(self):
        store = self._make_store()
        batches = []
        store._commit_writes = lambda writes: batches.append(writes)
        store._delete_room_and_messages(
            "RoomHugeDelete1234",
            {"host_seq": 300, "guest_seq": 300, "host_ack_seq": 0, "guest_ack_seq": 0},
            raise_on_error=True,
        )
        # 1 room doc + 300 host msgs + 300 guest msgs = 601 writes -> 2 chunks (450 + 151)
        self.assertEqual(len(batches), 2)
        self.assertEqual(len(batches[0]), MAX_FIRESTORE_COMMIT_WRITES)
        self.assertEqual(len(batches[1]), 601 - MAX_FIRESTORE_COMMIT_WRITES)


class TestSecurityAndHardening(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self._tmp.name, "test_hardening.db")
        self.db = SQLiteRoomDB(db_path=self.db_path)
        self.server = app_module.create_server("127.0.0.1", 0, self.db)
        port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self._tmp.cleanup()

    def test_blocked_static_canonicalization_enforced(self):
        for path in (
            "/static/./index.html",
            "/static/sub/../index.html",
            "/static/./sw.js",
            "/static/sub/../assetlinks.json",
            "/static/INDEX.HTML",
            "/static//manifest.webmanifest",
        ):
            st, _, hdrs = _http_json(self.base_url, "GET", path)
            self.assertEqual(st, 404, f"Expected 404 for {path}")
            self.assertEqual(hdrs.get("Cache-Control"), "no-store")

    def test_strict_json_types_and_content_length_and_constants(self):
        host_fp = "b" * 64
        # Boolean and float rejected for ttl_seconds; string rejected for passphrase_required
        for bad_body in (
            {"ttl_seconds": True, "host_pub_fp": host_fp},
            {"ttl_seconds": 900.9, "host_pub_fp": host_fp},
            {"ttl_seconds": "900", "host_pub_fp": host_fp},
            {"ttl_seconds": 900, "host_pub_fp": host_fp, "passphrase_required": "false"},
        ):
            st, _, _ = _http_json(self.base_url, "POST", "/api/rooms", bad_body)
            self.assertEqual(st, 400, f"Expected 400 for {bad_body}")

        # Valid room creation succeeds
        st, created, _ = _http_json(
            self.base_url,
            "POST",
            "/api/rooms",
            {"ttl_seconds": 900, "host_pub_fp": host_fp, "passphrase_required": False},
        )
        self.assertEqual(st, 201)
        room_id = created["room_id"]
        host_token = created["host_token"]

        # Bool/float rejected for seq and ack_seq
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/messages",
            {"seq": True, "ciphertext": "ZW5j", "iv": "tv1:" + "00" * 12},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 400)
        st, _, _ = _http_json(
            self.base_url,
            "POST",
            f"/api/rooms/{room_id}/poll",
            {"ack_seq": 1.5},
            headers={"X-Chat-Token": host_token},
        )
        self.assertEqual(st, 400)

        # Lenient Content-Length values (+2, 2_0, unicode digit) and NaN JSON rejected
        self.assertIsNone(security_module.parse_content_length("+2"))
        self.assertIsNone(security_module.parse_content_length("1_0"))
        self.assertIsNone(security_module.parse_content_length("\u0662"))
        self.assertEqual(security_module.parse_content_length("42"), 42)

        host, port = self.server.server_address
        for raw_cl in (b"+2", b"0_2"):
            with socket.create_connection((host, port), timeout=5) as sock:
                sock.sendall(
                    b"POST /api/rooms HTTP/1.1\r\n"
                    b"Host: 127.0.0.1\r\n"
                    b"Content-Type: application/json\r\n"
                    b"Content-Length: " + raw_cl + b"\r\n"
                    b"\r\n{}"
                )
                resp = sock.recv(4096).decode("utf-8", errors="replace")
                self.assertIn(" 400 ", resp)

        with socket.create_connection((host, port), timeout=5) as sock:
            nan_body = b'{"ttl_seconds": NaN}'
            sock.sendall(
                b"POST /api/rooms HTTP/1.1\r\n"
                b"Host: 127.0.0.1\r\n"
                b"Content-Type: application/json\r\n"
                + f"Content-Length: {len(nan_body)}\r\n\r\n".encode("ascii")
                + nan_body
            )
            resp = sock.recv(4096).decode("utf-8", errors="replace")
            self.assertIn(" 400 ", resp)

    def test_p256_curve_and_canonical_encoding_and_token_header(self):
        valid_pub = "BKpOsS3et3IDZsgtSYrWwWc0I9jmR41UD4ZmXb-T2HvVem--yjDl0v3u342-O0HQ3GGigG7dIeSbNY0tcRTZAEI"
        self.assertTrue(security_module.is_valid_uncompressed_p256_b64u(valid_pub))

        # Off-curve point with valid 0x04 prefix
        off_curve = base64.urlsafe_b64encode(b"\x04" + b"\x00" * 64).rstrip(b"=").decode("ascii")
        self.assertFalse(security_module.is_valid_uncompressed_p256_b64u(off_curve))

        # Non-canonical trailing padding bits on last base64url char ('I' -> 'J' sets low bit)
        non_canonical = valid_pub[:-1] + "J"
        self.assertFalse(security_module.is_valid_uncompressed_p256_b64u(non_canonical))

        # Token header bounds and control char rejection
        class FakeTokenHeaders:
            def __init__(self, val):
                self._val = val

            def get(self, _name, default=""):
                return self._val if self._val is not None else default

        self.assertEqual(security_module.extract_token_header(FakeTokenHeaders("abc")), "abc")
        self.assertEqual(security_module.extract_token_header(FakeTokenHeaders("a" * 257)), "")
        self.assertEqual(security_module.extract_token_header(FakeTokenHeaders("abc\r\ndef")), "")

    def test_client_ip_normalization_short_xff_and_hsts_multi_proto(self):
        class FakeHeaders:
            def __init__(self, xff=None, proto=""):
                self._xff = xff or []
                self._proto = proto

            def get_all(self, name, failobj=None):
                if name.lower() == "x-forwarded-for":
                    return self._xff
                return failobj or []

            def get(self, name, default=""):
                if name.lower() == "x-forwarded-proto":
                    return self._proto
                return default

        orig_env = os.environ.get("TRUST_PROXY_HOPS")
        try:
            os.environ["TRUST_PROXY_HOPS"] = "2"
            # Short XFF chain (< hops) falls back to socket peer IP instead of spoofed leftmost header
            self.assertEqual(
                security_module.get_client_ip(FakeHeaders(["203.0.113.5"]), ("198.51.100.1", 1234)),
                "198.51.100.1",
            )
            # IPv4-mapped IPv6 normalized to IPv4
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["::ffff:203.0.113.7, 10.0.0.2"]),
                    ("127.0.0.1", 1234),
                ),
                "203.0.113.7",
            )
            # IPv6 bucketed to /64
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["2001:db8:abcd:0012:1111:2222:3333:4444, 10.0.0.2"]),
                    ("127.0.0.1", 1234),
                ),
                "2001:db8:abcd:12::/64",
            )
            # Multi-value X-Forwarded-Proto
            self.assertTrue(security_module.should_send_hsts(FakeHeaders(proto="https, https")))
            self.assertFalse(security_module.should_send_hsts(FakeHeaders(proto="http, https")))
        finally:
            if orig_env is None:
                os.environ.pop("TRUST_PROXY_HOPS", None)
            else:
                os.environ["TRUST_PROXY_HOPS"] = orig_env

    def test_deadline_reader_read_preserves_buffered_bytes(self):
        raw = io.BytesIO(b"hello world\nrest of body")
        reader = security_module.DeadlineReader(raw, sock=None)
        reader.set_deadline(time.monotonic() + 5.0)
        line = reader.readline(5)
        self.assertEqual(line, b"hello")
        # Buffered bytes (" world\n") must be prepended cleanly in read(n) and read(-1)
        part = reader.read(9)
        self.assertEqual(part, b" world\nre")
        tail = reader.read()
        self.assertEqual(tail, b"st of body")

    def test_error_boundary_logs_sanitized_diagnostic_without_secrets(self):
        orig_meta = self.db.get_room_meta
        orig_stderr = app_module.sys.stderr
        captured = io.StringIO()
        secret_room = "SecretRoomTokenPath99"
        secret_token = "super-secret-bearer-token"
        try:
            app_module.sys.stderr = captured

            def fail_503(_room_id, join_token=""):
                raise urllib_error.HTTPError(
                    f"https://firestore.googleapis.com/{secret_room}",
                    503,
                    f"boom {secret_token} {secret_room}",
                    {},
                    None,
                )

            self.db.get_room_meta = fail_503
            st, body, _ = _http_json(
                self.base_url,
                "GET",
                f"/api/rooms/{secret_room}/meta?k={secret_token}",
                headers={"X-Chat-Token": secret_token},
            )
            self.assertEqual(st, 503)
            self.assertIn("temporarily unavailable", body["error"])

            def fail_500(_room_id, join_token=""):
                raise RuntimeError(f"leaked {secret_token} {secret_room}")

            self.db.get_room_meta = fail_500
            st, body, _ = _http_json(
                self.base_url,
                "GET",
                f"/api/rooms/{secret_room}/meta",
                headers={"X-Chat-Token": secret_token},
            )
            self.assertEqual(st, 500)
            self.assertIn("Internal server error", body["error"])
        finally:
            self.db.get_room_meta = orig_meta
            app_module.sys.stderr = orig_stderr

        logged = captured.getvalue()
        self.assertIn("exc=HTTPError http_status=503", logged)
        self.assertIn("exc=RuntimeError", logged)
        self.assertIn("path=/api/rooms/[REDACTED]/meta", logged)
        self.assertNotIn(secret_room, logged)
        self.assertNotIn(secret_token, logged)
        self.assertNotIn("firestore.googleapis.com", logged)

    def test_sqlite_burn_and_purge_survive_locked_wal_checkpoint(self):
        created = self.db.create_room("RoomWalLocked12345", "c" * 64, ttl_seconds=600)

        class LockedConnProxy:
            def __init__(self, inner):
                self._inner = inner

            def execute(self, sql, *args, **kwargs):
                if "wal_checkpoint" in sql.lower():
                    raise sqlite3.OperationalError("database is locked")
                return self._inner.execute(sql, *args, **kwargs)

            def __getattr__(self, name):
                return getattr(self._inner, name)

        import contextlib

        orig_get_conn = self.db._get_conn

        @contextlib.contextmanager
        def proxied_conn():
            with orig_get_conn() as inner:
                yield LockedConnProxy(inner)

        try:
            self.db._get_conn = proxied_conn
            self.assertEqual(self.db.burn_room(created["room_id"], created["host_token"]), "ok")
            # Confirm room was actually deleted
            self.assertIsNone(self.db.get_room_meta(created["room_id"], created["join_token"]))
            self.assertEqual(self.db.purge_expired(), 0)
        finally:
            self.db._get_conn = orig_get_conn

    def test_firestore_error_400_classification_missing_token_and_ack_cap(self):
        # Missing access token fails fast without sending unauthenticated HTTP requests
        prod_store = FirestoreRoomDB(project_id="test-proj")
        prod_store._get_access_token = lambda *args, **kwargs: None
        with self.assertRaises(urllib_error.URLError):
            prod_store._request_json("GET", "https://firestore.googleapis.com/v1/projects/test-proj")

        # HTTP 400 INVALID_ARGUMENT must NOT be retried or converted to ConcurrencyConflictError
        store = FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")
        room_id = "RoomBad400Test123"
        token = "host-400-token"
        store._get_doc_by_name = lambda _n: {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-05T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "host_token_hash": _hash_token(token),
                    "guest_token_hash": None,
                    "host_seq": 0,
                    "guest_seq": 0,
                    "host_ack_seq": 0,
                    "guest_ack_seq": 0,
                    "expires_at": 9_999_999_999,
                }
            ),
        }

        def fail_invalid_arg(_writes):
            fp = io.BytesIO(b'{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"bad field"}}')
            raise urllib_error.HTTPError("http://test", 400, "Bad Request", {}, fp)

        store._commit_writes = fail_invalid_arg
        with self.assertRaises(urllib_error.HTTPError) as ctx:
            store.burn_room(room_id, token)
        self.assertEqual(ctx.exception.code, 400)

        # HTTP 400 FAILED_PRECONDITION IS treated as CAS conflict
        def fail_precond(_writes):
            fp = io.BytesIO(b'{"error":{"code":400,"status":"FAILED_PRECONDITION"}}')
            raise urllib_error.HTTPError("http://test", 400, "Bad Request", {}, fp)

        store._commit_writes = fail_precond
        with self.assertRaises(ConcurrencyConflictError):
            store.burn_room(room_id, token)

        # Large poll ack_seq is capped so deletes + my_ack_key update fit in a single atomic commit
        store._get_doc_by_name = lambda _n: {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-05T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "status": "paired",
                    "host_token_hash": _hash_token(token),
                    "guest_token_hash": _hash_token("guest"),
                    "host_seq": 0,
                    "guest_seq": 600,
                    "host_ack_seq": 0,
                    "guest_ack_seq": 0,
                    "expires_at": 9_999_999_999,
                }
            ),
        }
        committed_batches = []
        store._commit_writes = lambda writes: committed_batches.append(writes)
        store._batch_get_docs = lambda _names: {}
        status, polled = store.poll_room(room_id, token, ack_seq=600)
        self.assertEqual(status, "ok")
        self.assertEqual(len(committed_batches), 1)
        self.assertEqual(len(committed_batches[0]), MAX_FIRESTORE_COMMIT_WRITES)
        self.assertEqual(polled["my_ack_seq"], MAX_FIRESTORE_COMMIT_WRITES - 1)

    def test_firestore_transient_io_retry(self):
        store = FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")
        calls = {"n": 0}
        orig_urlopen = db_module.urllib_request.urlopen

        class FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return b'{"ok": true}'

        def flaky_urlopen(_req, timeout=10.0):
            calls["n"] += 1
            if calls["n"] == 1:
                raise http.client.IncompleteRead(b"partial")
            return FakeResp()

        try:
            db_module.urllib_request.urlopen = flaky_urlopen
            result = store._request_json("GET", "http://127.0.0.1:8080/v1/test")
            self.assertEqual(result, {"ok": True})
            self.assertEqual(calls["n"], 2)
        finally:
            db_module.urllib_request.urlopen = orig_urlopen

    def test_dockerfile_includes_security_module(self):
        df_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "Dockerfile")
        with open(df_path, "r", encoding="utf-8") as f:
            content = f.read()
        self.assertIn("COPY --chown=root:root app.py db.py fcm.py security.py /app/", content)
        self.assertIn("RUN chmod -R a-w /app/app.py /app/db.py /app/fcm.py /app/security.py /app/static", content)

    def test_short_pairing_code_lifecycle_and_rate_limit(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "codes.db"))
            srv = app_module.create_server("127.0.0.1", 0, db)
            base_url = f"http://127.0.0.1:{srv.server_address[1]}"
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                st, cfg, _ = _http_json(base_url, "GET", "/api/config")
                self.assertEqual(st, 200)
                self.assertEqual(cfg["version"], "1.5.1")
                self.assertTrue(cfg["image_attachments"])
                self.assertEqual(cfg["max_image_bytes"], 524_288)
                self.assertEqual(cfg["max_message_ciphertext_chars"], 970_000)
                self.assertTrue(cfg["short_codes"])
                self.assertEqual(cfg["short_code_length"], 10)
                self.assertEqual(cfg["short_code_version"], 2)
                self.assertTrue(cfg["mailbox_pop_required"])
                self.assertTrue(cfg["paired_contacts"])

                st, created, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/rooms",
                    {"ttl_seconds": 900, "host_pub_fp": "a" * 64, "passphrase_required": False},
                )
                self.assertEqual(st, 201)
                rid, ht = created["room_id"], created["host_token"]

                lid1 = "1" * 64
                lid2 = "2" * 64
                iv = "tv1c:" + "ab" * 12

                # Reject bad lookup_id or non-bc2c IV
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/short-code",
                    {"lookup_id": "bad", "payload": "ZW5j", "iv": iv},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st, 400)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/short-code",
                    {"lookup_id": lid1, "payload": "ZW5j", "iv": "tv1:" + "ab" * 12},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st, 400)

                # Save code 1, then replace with code 2 (code 1 deleted)
                st, saved1, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/short-code",
                    {"lookup_id": lid1, "payload": "Y29kZTE=", "iv": iv},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st, 201)
                self.assertIn("expires_at", saved1)

                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/short-code",
                    {"lookup_id": lid2, "payload": "Y29kZTI=", "iv": iv},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st, 201)

                st, _, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": lid1})
                self.assertEqual(st, 404)

                # Lookup code 2 succeeds once, second lookup is 404 (single-use atomic burn)
                st, found, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": lid2})
                self.assertEqual(st, 200)
                self.assertEqual(found["payload"], "Y29kZTI=")
                self.assertEqual(found["iv"], iv)

                st, _, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": lid2})
                self.assertEqual(st, 404)

                # Attach code 3, then burn room -> code 3 deleted too
                lid3 = "3" * 64
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/short-code",
                    {"lookup_id": lid3, "payload": "Y29kZTM=", "iv": iv},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st, 201)
                st, _, _ = _http_json(base_url, "DELETE", f"/api/rooms/{rid}", headers={"X-Chat-Token": ht})
                self.assertEqual(st, 200)
                st, _, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": lid3})
                self.assertEqual(st, 404)

                # Verify strict per-IP lookup rate limiting (10 attempts / 300s)
                hit_429 = False
                for _ in range(10):
                    st, _, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": "4" * 64})
                    if st == 429:
                        hit_429 = True
                        break
                self.assertTrue(hit_429)
            finally:
                srv.shutdown()
                srv.server_close()

    def test_firestore_short_code_atomic_lookup_and_cleanup(self):
        store = FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")
        lid = "f" * 64
        room_id = "RoomShortCode12345"
        token = "host-tok"
        future_exp = 9_999_999_999
        room_doc = {
            "name": store._room_doc_name(room_id),
            "updateTime": "2026-12-21T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "status": "waiting",
                    "host_token_hash": _hash_token(token),
                    "guest_token_hash": None,
                    "join_token_hash": _hash_token("jt"),
                    "short_code_lookup_id": None,
                    "expires_at": future_exp,
                }
            ),
        }
        store._get_doc_by_name = lambda _n: dict(room_doc)
        commits = []
        store._commit_writes = lambda writes: commits.append(writes)
        st, saved = store.set_short_code(room_id, token, lid, "ZW5j", "tv1c:" + "00" * 12)
        self.assertEqual(st, "ok")
        self.assertIn("expires_at", saved)
        self.assertEqual(len(commits[0]), 2)
        self.assertEqual(commits[0][0]["update"]["name"], store._short_code_doc_name(lid))

        # Lookup deletes with updateTime precondition
        code_doc = {
            "name": store._short_code_doc_name(lid),
            "updateTime": "2026-12-21T00:00:02Z",
            "fields": store._encode_fields(
                {"lookup_id": lid, "room_id": room_id, "payload": "ZW5j", "iv": "tv1c:" + "00" * 12, "expires_at": future_exp}
            ),
        }
        store._get_doc_by_name = lambda _n: dict(code_doc)
        commits.clear()
        found = store.lookup_short_code(lid)
        self.assertIsNotNone(found)
        self.assertEqual(found["payload"], "ZW5j")
        self.assertEqual(commits[0][0]["currentDocument"], {"updateTime": "2026-12-21T00:00:02Z"})

        # Room delete includes short code delete before room doc delete
        room_with_code = {"host_seq": 0, "guest_seq": 0, "host_ack_seq": 0, "guest_ack_seq": 0, "short_code_lookup_id": lid}
        commits.clear()
        store._delete_room_and_messages(room_id, room_with_code, raise_on_error=True)
        self.assertEqual(commits[0][0]["delete"], store._short_code_doc_name(lid))
        self.assertEqual(commits[0][-1]["delete"], store._room_doc_name(room_id))

    def test_public_exports_backward_compatible(self):
        self.assertTrue(callable(app_module.create_server))
        self.assertTrue(issubclass(app_module.TunnelHandler, object))
        for sym in (
            "RoomStore",
            "SQLiteRoomDB",
            "FirestoreRoomDB",
            "ConcurrencyConflictError",
            "MAX_FIRESTORE_COMMIT_WRITES",
            "_hash_token",
            "create_room_store",
        ):
            self.assertTrue(hasattr(db_module, sym), f"Missing db.{sym}")

    def test_mailbox_ring_fcm_and_contact_code_lifecycle(self):
        import base64
        import hashlib
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import ec
        from fcm import FcmNotifier

        def make_identity():
            # tunnel-v1 mailbox PoP intentionally uses NIST P-256 (SECP256R1).
            sig_priv = ec.generate_private_key(ec.SECP256R1())  # nosemgrep: python.cryptography.security.insufficient-ec-key-size.insufficient-ec-key-size
            box_priv = ec.generate_private_key(ec.SECP256R1())  # nosemgrep: python.cryptography.security.insufficient-ec-key-size.insufficient-ec-key-size
            sig_raw = sig_priv.public_key().public_bytes(
                serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint
            )
            box_raw = box_priv.public_key().public_bytes(
                serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint
            )
            sig_pub = base64.urlsafe_b64encode(sig_raw).rstrip(b"=").decode("ascii")
            box_pub = base64.urlsafe_b64encode(box_raw).rstrip(b"=").decode("ascii")
            mb_id = hashlib.sha256(b"tunnel-mb-v1|" + sig_raw + box_raw).hexdigest()
            return sig_priv, sig_pub, box_pub, mb_id

        def sign_reg(sig_priv, auth_tok, fcm_tok, ts):
            ah = hashlib.sha256(auth_tok.encode("utf-8")).hexdigest()
            fh = hashlib.sha256(fcm_tok.strip().encode("utf-8")).hexdigest()
            msg = f"tunnel-mb-reg-v1|{ah}|{fh}|{ts}".encode("utf-8")
            return base64.b64encode(sig_priv.sign(msg, ec.ECDSA(hashes.SHA256()))).decode("ascii")

        def sign_rot(sig_priv, old_tok, new_tok, ts):
            oh = hashlib.sha256(old_tok.encode("utf-8")).hexdigest()
            nh = hashlib.sha256(new_tok.encode("utf-8")).hexdigest()
            msg = f"tunnel-mb-rot-v1|{oh}|{nh}|{ts}".encode("utf-8")
            return base64.b64encode(sig_priv.sign(msg, ec.ECDSA(hashes.SHA256()))).decode("ascii")

        fcm_calls = []

        class FakeFcmNotifier(FcmNotifier):
            def __init__(self, result="sent"):
                super().__init__(project_id="test-proj", token_provider=lambda _r: "tok")
                self.result = result

            def send_ring_wake(self, fcm_token: str, deadline=None) -> str:
                fcm_calls.append(fcm_token)
                return self.result

        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "contacts.db"))
            notifier = FakeFcmNotifier("sent")
            srv = app_module.create_server("127.0.0.1", 0, db, fcm_notifier=notifier)
            base_url = f"http://127.0.0.1:{srv.server_address[1]}"
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                # /c/ link serves contact-link HTML with no-store & external stylesheet
                req = urllib_request.Request(f"{base_url}/c/card", method="GET")
                with urllib_request.urlopen(req, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    html = resp.read().decode("utf-8")
                    self.assertIn("Tunnel Contact Card", html)
                    self.assertIn('/static/contact-link.css', html)
                    self.assertNotIn("<style", html.lower())
                    self.assertEqual(resp.headers.get("Cache-Control"), "no-store")

                # Valid P-256 generator point G (uncompressed base64url, 87 chars)
                raw_g = bytes.fromhex(
                    "04"
                    "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"
                    "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
                )
                ephem_pub = base64.urlsafe_b64encode(raw_g).rstrip(b"=").decode("ascii")
                sig_priv, sig_pub, box_pub, mb_id = make_identity()
                mb_token = "m" * 43
                new_mb_token = "n" * 43
                wrong_token = "w" * 43
                now_ts = int(time.time())

                # Missing / short token -> 401
                st, _, _ = _http_json(base_url, "POST", "/api/mailboxes", {"mailbox_id": mb_id})
                self.assertEqual(st, 401)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "mailbox_id": mb_id,
                        "fcm_token": "tok",
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_reg(sig_priv, "short-token", "tok", now_ts),
                    },
                    headers={"X-Mailbox-Token": "short-token"},
                )
                self.assertEqual(st, 401)

                # Missing / invalid / expired / reused-key PoP -> 401; bad fcm token -> 400
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {"mailbox_id": mb_id, "fcm_token": "bad\ntoken", "sig_pub": sig_pub, "box_pub": box_pub, "ts": now_ts, "pop_sig": "AAAA"},
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 400)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {"mailbox_id": mb_id, "fcm_token": "fcm-token-abc"},
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 401)
                # Expired timestamp
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "mailbox_id": mb_id,
                        "fcm_token": "fcm-token-abc",
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts - 600,
                        "pop_sig": sign_reg(sig_priv, mb_token, "fcm-token-abc", now_ts - 600),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 401)
                # sig_pub == box_pub rejected
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "fcm_token": "fcm-token-abc",
                        "sig_pub": sig_pub,
                        "box_pub": sig_pub,
                        "ts": now_ts,
                        "pop_sig": sign_reg(sig_priv, mb_token, "fcm-token-abc", now_ts),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 401)
                # Mismatched mailbox_id -> 400
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "mailbox_id": "0" * 64,
                        "fcm_token": "fcm-token-abc",
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_reg(sig_priv, mb_token, "fcm-token-abc", now_ts),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 400)

                # Register mailbox with valid ECDSA P-256 PoP + FCM token
                st, reg, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "mailbox_id": mb_id,
                        "fcm_token": "fcm-token-abc",
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_reg(sig_priv, mb_token, "fcm-token-abc", now_ts),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 200)
                self.assertEqual(reg["mailbox_id"], mb_id)

                # Wrong token (even with valid PoP) cannot overwrite mailbox
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/mailboxes",
                    {
                        "mailbox_id": mb_id,
                        "fcm_token": "hijack",
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_reg(sig_priv, wrong_token, "hijack", now_ts),
                    },
                    headers={"X-Mailbox-Token": wrong_token},
                )
                self.assertEqual(st, 403)

                # Rotate mailbox token: bad PoP -> 401, wrong old token -> 403, valid -> 200
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/rotate-token",
                    {
                        "new_auth_token": new_mb_token,
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_rot(sig_priv, wrong_token, new_mb_token, now_ts),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 401)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/rotate-token",
                    {
                        "new_auth_token": new_mb_token,
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_rot(sig_priv, wrong_token, new_mb_token, now_ts),
                    },
                    headers={"X-Mailbox-Token": wrong_token},
                )
                self.assertEqual(st, 403)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/rotate-token",
                    {
                        "new_auth_token": new_mb_token,
                        "sig_pub": sig_pub,
                        "box_pub": box_pub,
                        "ts": now_ts,
                        "pop_sig": sign_rot(sig_priv, mb_token, new_mb_token, now_ts),
                    },
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 200)
                mb_token = new_mb_token

                # Invalid ring IV or ephem_pub rejected
                ring_iv = "tv1r:" + "11" * 12
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ephem_pub": ephem_pub, "ciphertext": "YWJj", "iv": "tv1:" + "11" * 12},
                )
                self.assertEqual(st, 400)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ephem_pub": "A" * 87, "ciphertext": "YWJj", "iv": ring_iv},
                )
                self.assertEqual(st, 400)

                # Send sealed ring -> triggers FCM wake with uniform push="queued"
                st, sent, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_test_123456", "ephem_pub": ephem_pub, "ciphertext": "Y2lwaGVy", "iv": ring_iv},
                )
                self.assertEqual(st, 201)
                self.assertEqual(sent["push"], "queued")
                self.assertNotIn("_fcm_token", sent)
                self.assertEqual(fcm_calls, ["fcm-token-abc"])

                # Identical ring_id replay -> 200 idempotent; differing ciphertext -> 409 conflict
                st, sent_dup, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_test_123456", "ephem_pub": ephem_pub, "ciphertext": "Y2lwaGVy", "iv": ring_iv},
                )
                self.assertEqual(st, 200)
                self.assertEqual(sent_dup["push"], "queued")
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_test_123456", "ephem_pub": ephem_pub, "ciphertext": "ZGlmZg==", "iv": ring_iv},
                )
                self.assertEqual(st, 409)

                # Poll with wrong token -> 403
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/poll",
                    {},
                    headers={"X-Mailbox-Token": wrong_token},
                )
                self.assertEqual(st, 403)

                # Poll returns ring, then ack burns it
                st, polled, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/poll",
                    {},
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 200)
                self.assertEqual(len(polled["rings"]), 1)
                self.assertEqual(polled["rings"][0]["ring_id"], "ring_test_123456")

                st, polled2, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/poll",
                    {"ack_ring_ids": ["ring_test_123456"]},
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 200)
                self.assertEqual(polled2["rings"], [])

                # UNREGISTERED FCM clears stale token automatically while returning uniform "queued"
                notifier.result = "unregistered"
                calls_before = len(fcm_calls)
                st, sent2, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_test_223456", "ephem_pub": ephem_pub, "ciphertext": "Y2lwaGVyMg==", "iv": ring_iv},
                )
                self.assertEqual(st, 201)
                self.assertEqual(sent2["push"], "queued")
                self.assertEqual(len(fcm_calls), calls_before + 1)
                # Next ring does NOT call FCM because stale token was cleared, still returns "queued"
                notifier.result = "sent"
                st, sent3, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_test_323456", "ephem_pub": ephem_pub, "ciphertext": "Y2lwaGVyMw==", "iv": ring_iv},
                )
                self.assertEqual(st, 201)
                self.assertEqual(sent3["push"], "queued")
                self.assertEqual(len(fcm_calls), calls_before + 1)

                # Enforce queue cap (10 active rings max)
                for idx in range(8):
                    st, _, _ = _http_json(
                        base_url,
                        "POST",
                        f"/api/mailboxes/{mb_id}/ring",
                        {"ring_id": f"ring_cap_000{idx}ab", "ephem_pub": ephem_pub, "ciphertext": "YWJj", "iv": ring_iv},
                    )
                    self.assertEqual(st, 201)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/ring",
                    {"ring_id": "ring_cap_overflow", "ephem_pub": ephem_pub, "ciphertext": "YWJj", "iv": ring_iv},
                )
                self.assertEqual(st, 429)

                # Delete mailbox wipes mailbox + all pending rings
                st, _, _ = _http_json(
                    base_url,
                    "DELETE",
                    f"/api/mailboxes/{mb_id}",
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 200)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/mailboxes/{mb_id}/poll",
                    {},
                    headers={"X-Mailbox-Token": mb_token},
                )
                self.assertEqual(st, 404)

                # Contact add codes (tv1k: & tv2k:) domain-separated & single-use
                clid = "9" * 64
                civ = "tv2k:" + "cd" * 12
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/contact-codes",
                    {"lookup_id": clid, "payload": "Y29udGFjdA==", "iv": "tv2c:" + "cd" * 12},
                )
                self.assertEqual(st, 400)
                st, _, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/contact-codes",
                    {"lookup_id": clid, "payload": "Y29udGFjdA==", "iv": civ},
                )
                self.assertEqual(st, 201)
                # Room code lookup cannot see contact code
                st, _, _ = _http_json(base_url, "POST", "/api/codes/lookup", {"lookup_id": clid})
                self.assertEqual(st, 404)
                st, found_c, _ = _http_json(base_url, "POST", "/api/contact-codes/lookup", {"lookup_id": clid})
                self.assertEqual(st, 200)
                self.assertEqual(found_c["payload"], "Y29udGFjdA==")
                st, _, _ = _http_json(base_url, "POST", "/api/contact-codes/lookup", {"lookup_id": clid})
                self.assertEqual(st, 404)
            finally:
                srv.shutdown()
                srv.server_close()

    def test_fcm_notifier_payload_and_redaction(self):
        from fcm import FcmNotifier

        captured = {}
        orig_urlopen = urllib_request.urlopen

        class FakeResp:
            status = 200

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, _n=-1):
                return b'{"name":"projects/p/messages/1"}'

        def capture_urlopen(req, timeout=5.0):
            captured["url"] = req.full_url
            captured["body"] = json.loads(req.data.decode("utf-8"))
            captured["auth"] = req.get_header("Authorization")
            return FakeResp()

        try:
            urllib_request.urlopen = capture_urlopen
            notifier = FcmNotifier(project_id="plasma-test", token_provider=lambda _r: "access-123")
            self.assertEqual(notifier.send_ring_wake("device-fcm-tok"), "sent")
            self.assertEqual(captured["url"], "https://fcm.googleapis.com/v1/projects/plasma-test/messages:send")
            self.assertEqual(captured["auth"], "Bearer access-123")
            # Strictly content-free high-priority ring wake-up
            self.assertEqual(captured["body"]["message"]["data"], {"type": "ring"})
            self.assertEqual(captured["body"]["message"]["android"]["priority"], "HIGH")
            self.assertNotIn("notification", captured["body"]["message"])
        finally:
            urllib_request.urlopen = orig_urlopen

        # Log path redaction covers /api/mailboxes/<id> and /c/<id>
        self.assertEqual(
            security_module.redact_path_for_log(f"/api/mailboxes/{'a' * 64}/ring"),
            "/api/mailboxes/[REDACTED]/ring",
        )
        self.assertEqual(
            security_module.redact_path_for_log("/c/secretcard?x=1"),
            "/c/[REDACTED]",
        )

    def test_firestore_mailbox_ring_and_contact_code_domain_separation(self):
        store = FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")
        mb_id = "b" * 64
        tok = "mb-tok-1234567890"
        future_exp = 9_999_999_999
        commits = []
        store._commit_writes = lambda writes: commits.append(writes)

        # Register new mailbox
        store._get_doc_by_name = lambda _n: None
        st, reg = store.register_mailbox(mb_id, tok, fcm_token="fcm-1")
        self.assertEqual(st, "ok")
        self.assertEqual(reg["mailbox_id"], mb_id)
        self.assertEqual(commits[0][0]["update"]["name"], store._mailbox_doc_name(mb_id))

        # Send ring appends pending_rings_meta and creates ring doc before updating mailbox
        mb_doc = {
            "name": store._mailbox_doc_name(mb_id),
            "updateTime": "2026-12-22T00:00:01Z",
            "fields": store._encode_fields(
                {
                    "mailbox_id": mb_id,
                    "auth_token_hash": _hash_token(tok),
                    "fcm_token": "fcm-1",
                    "pending_rings_meta": "[]",
                    "expires_at": future_exp,
                }
            ),
        }
        store._get_doc_by_name = lambda _n: dict(mb_doc)
        commits.clear()
        st, sent = store.send_ring(mb_id, "ring_fs_123456", "ephem", "ct", "tv1r:" + "00" * 12)
        self.assertEqual(st, "ok")
        self.assertEqual(sent["_fcm_token"], "fcm-1")
        self.assertEqual(commits[0][0]["update"]["name"], store._ring_doc_name(mb_id, "ring_fs_123456"))

        # Contact code uses dedicated contact_codes_collection in v1.2.0
        lid = "e" * 64
        self.assertEqual(store.contact_codes_collection, "tunnel_contact_codes")
        self.assertNotEqual(store._contact_code_doc_name(lid), store._short_code_doc_name(lid))
        contact_doc = {
            "name": store._contact_code_doc_name(lid),
            "updateTime": "2026-12-22T00:00:02Z",
            "fields": store._encode_fields(
                {"lookup_id": lid, "kind": "contact", "payload": "cA==", "iv": "tv2k:" + "00" * 12, "expires_at": future_exp}
            ),
        }
        store._get_doc_by_name = lambda name: dict(contact_doc) if name == store._contact_code_doc_name(lid) else None
        commits.clear()
        self.assertIsNone(store.lookup_short_code(lid))
        self.assertEqual(commits, [])
        found = store.lookup_contact_code(lid)
        self.assertIsNotNone(found)
        self.assertEqual(found["payload"], "cA==")

        # Delete mailbox removes all pending rings BEFORE deleting mailbox doc
        mb_with_ring = dict(mb_doc)
        mb_with_ring["fields"] = store._encode_fields(
            {
                "mailbox_id": mb_id,
                "auth_token_hash": _hash_token(tok),
                "fcm_token": "fcm-1",
                "pending_rings_meta": json.dumps([{"id": "ring_fs_123456", "exp": future_exp}]),
                "expires_at": future_exp,
            }
        )
        store._get_doc_by_name = lambda _n: dict(mb_with_ring)
        commits.clear()
        self.assertEqual(store.delete_mailbox(mb_id, tok), "ok")
        self.assertEqual(commits[0][0]["delete"], store._ring_doc_name(mb_id, "ring_fs_123456"))
        self.assertEqual(commits[0][-1]["delete"], store._mailbox_doc_name(mb_id))

    def test_v120_hardening_guards(self):
        # 1. Collection name allowlist rejects non-tunnel prefixes
        with self.assertRaises(ValueError):
            FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080", contact_codes_collection="other_app_secrets")

        # 2. Strict IV validators
        self.assertTrue(security_module.is_valid_message_iv("tv1:" + "ab" * 12))
        self.assertFalse(security_module.is_valid_message_iv("tv2:" + "ab" * 12))
        self.assertTrue(security_module.is_valid_short_code_iv("tv2c:" + "ab" * 12))
        self.assertTrue(security_module.is_valid_short_code_iv("tv1c:" + "ab" * 12))
        self.assertFalse(security_module.is_valid_short_code_iv("tv2k:" + "ab" * 12))
        self.assertTrue(security_module.is_valid_contact_code_iv("tv2k:" + "ab" * 12))
        self.assertTrue(security_module.is_valid_ring_iv("tv1r:" + "ab" * 12))

        # 3. Double-encoded path redaction in sanitize_log_message
        msg = security_module.sanitize_log_message('GET /api/rooms/%252fsecretRoomId123/poll HTTP/1.1')
        self.assertNotIn("secretRoomId123", msg)

        # 4. ENABLE_HSTS=1 sends HSTS even without X-Forwarded-Proto=https
        prev_hsts = os.environ.get("ENABLE_HSTS")
        try:
            os.environ["ENABLE_HSTS"] = "1"
            self.assertTrue(security_module.should_send_hsts({}))
        finally:
            if prev_hsts is None:
                os.environ.pop("ENABLE_HSTS", None)
            else:
                os.environ["ENABLE_HSTS"] = prev_hsts

        # 5. Bounded RateLimiter avoids global lockout under key churn while preserving active bans
        rl = security_module.RateLimiter(max_requests=2, window_seconds=60, max_entries=2)
        self.assertTrue(rl.allow("attacker")[0])
        self.assertTrue(rl.allow("attacker")[0])
        self.assertFalse(rl.allow("attacker")[0])  # attacker is now actively blocked
        self.assertTrue(rl.allow("benign")[0])     # benign is not blocked (1/2)
        # Overflow key evicts non-blocked "benign" while preserving active ban on "attacker"
        self.assertTrue(rl.allow("fresh-client")[0])
        self.assertFalse(rl.allow("attacker")[0])
        # Even when every tracked key is blocked, a brand-new key is still admitted via LRU eviction (no global DoS)
        self.assertTrue(rl.allow("fresh-client")[0])
        self.assertFalse(rl.allow("fresh-client")[0])
        self.assertTrue(rl.allow("legit-under-flood")[0])
        self.assertLessEqual(len(rl._hits), 2)

        # 6. GcpMetadataTokenCache clamps <60s TTL and respects backoff
        cache = security_module.GcpMetadataTokenCache()
        orig_urlopen = urllib_request.urlopen

        class ShortTtlResp:
            status = 200
            def __enter__(self): return self
            def __exit__(self, *a): return False
            def read(self, _n=-1): return b'{"access_token":"short-tok","expires_in":10}'

        try:
            urllib_request.urlopen = lambda _req, timeout=2.0: ShortTtlResp()
            self.assertEqual(cache.get_token(force_refresh=True), "short-tok")
            self.assertEqual(cache.get_token(), "short-tok")
        finally:
            urllib_request.urlopen = orig_urlopen

        # 7. Double-slash rejection, ETag/304 static cache, and SQLite batched purge_expired
        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "hardening.db"))
            srv = app_module.create_server("127.0.0.1", 0, db)
            base_url = f"http://127.0.0.1:{srv.server_address[1]}"
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                # Verify helper flags both leading '//' and internal '//' on guarded routes.
                # Note: Python stdlib BaseHTTPRequestHandler collapses leading '//' in self.path before dispatch.
                self.assertTrue(app_module._has_double_slash_on_guarded_route("//api/config"))
                self.assertTrue(app_module._has_double_slash_on_guarded_route("/r//room123456"))
                self.assertTrue(app_module._has_double_slash_on_guarded_route("/c//card"))
                import http.client
                conn = http.client.HTTPConnection("127.0.0.1", srv.server_address[1], timeout=5)
                try:
                    conn.request("GET", "/api//config")
                    self.assertEqual(conn.getresponse().status, 400)
                finally:
                    conn.close()

                req = urllib_request.Request(f"{base_url}/static/style.css", method="GET")
                with urllib_request.urlopen(req, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    etag = resp.headers.get("ETag")
                    self.assertTrue(etag)
                req304 = urllib_request.Request(
                    f"{base_url}/static/style.css",
                    headers={"If-None-Match": etag},
                    method="GET",
                )
                try:
                    urllib_request.urlopen(req304, timeout=5)
                    self.fail("Expected 304 Not Modified")
                except urllib_error.HTTPError as exc:
                    self.assertEqual(exc.code, 304)

                # Contact code table is created and purged cleanly once expired
                db.set_contact_code("7" * 64, "cA==", "tv2k:" + "00" * 12, ttl_seconds=60)
                with db._get_conn() as conn:
                    conn.execute(
                        "UPDATE contact_codes SET expires_at = ? WHERE lookup_id = ?",
                        (int(time.time()) - 10, "7" * 64),
                    )
                    conn.commit()
                self.assertGreaterEqual(db.purge_expired(), 1)
            finally:
                srv.shutdown()
                srv.server_close()
                db.close()

    def test_large_photo_message_and_static_limiter_isolation(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "photos.db"))
            srv = app_module.create_server("127.0.0.1", 0, db)
            base_url = f"http://127.0.0.1:{srv.server_address[1]}"
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                # 1. Create and pair a room, then relay a max-bucket encrypted photo (~961 KB base64 ciphertext)
                st, created, _ = _http_json(
                    base_url,
                    "POST",
                    "/api/rooms",
                    {"ttl_seconds": 900, "host_pub_fp": "b" * 64, "passphrase_required": False},
                )
                self.assertEqual(st, 201)
                rid = created["room_id"]
                ht = created["host_token"]
                jt = created["join_token"]

                # Exhaust static_limiter completely and verify:
                # - GET /api/rooms/<id>/meta stays isolated and returns 200
                # - Unknown GET /api/rooms/* paths CANNOT bypass static_limiter and return 429
                srv.RequestHandlerClass.static_limiter = app_module.RateLimiter(max_requests=1, window_seconds=60)
                st_cfg1, _, _ = _http_json(base_url, "GET", "/api/config")
                self.assertEqual(st_cfg1, 200)
                st_cfg2, _, _ = _http_json(base_url, "GET", "/api/config")
                self.assertEqual(st_cfg2, 429)
                st_bypass, _, _ = _http_json(base_url, "GET", "/api/rooms/unknown_route_probe")
                self.assertEqual(st_bypass, 429)
                st_meta, meta, _ = _http_json(
                    base_url,
                    "GET",
                    f"/api/rooms/{rid}/meta",
                    headers={"X-Chat-Token": jt},
                )
                self.assertEqual(st_meta, 200)
                self.assertEqual(meta["status"], "waiting")

                valid_pub = "BKpOsS3et3IDZsgtSYrWwWc0I9jmR41UD4ZmXb-T2HvVem--yjDl0v3u342-O0HQ3GGigG7dIeSbNY0tcRTZAEI"
                st_join, joined, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/join",
                    {"guest_pub": valid_pub},
                    headers={"X-Chat-Token": jt},
                )
                self.assertEqual(st_join, 200)
                gt = joined["guest_token"]

                large_ct = "A" * 961_216
                st_send, sent, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/messages",
                    {"seq": 1, "ciphertext": large_ct, "iv": "tv1:" + "11" * 12},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st_send, 201)
                self.assertEqual(sent["seq"], 1)

                # Guest polls and receives the full 961 KB ciphertext, then ack-burns it
                st_poll, polled, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/poll",
                    {"ack_seq": 0},
                    headers={"X-Chat-Token": gt},
                )
                self.assertEqual(st_poll, 200)
                self.assertEqual(len(polled["messages"]), 1)
                self.assertEqual(len(polled["messages"][0]["ciphertext"]), 961_216)

                st_ack, acked, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/poll",
                    {"ack_seq": 1},
                    headers={"X-Chat-Token": gt},
                )
                self.assertEqual(st_ack, 200)
                self.assertEqual(acked["messages"], [])

                # Ciphertext exceeding MAX_MESSAGE_CIPHERTEXT_CHARS is rejected with 413
                st_big, _, _ = _http_json(
                    base_url,
                    "POST",
                    f"/api/rooms/{rid}/messages",
                    {"seq": 2, "ciphertext": "A" * 970_004, "iv": "tv1:" + "22" * 12},
                    headers={"X-Chat-Token": ht},
                )
                self.assertEqual(st_big, 413)
            finally:
                srv.shutdown()
                srv.server_close()
                db.close()

    def test_spoofed_xff_proxy_hop_selection_and_rate_limiting(self):
        class FakeHeaders:
            def __init__(self, xff_list=None):
                self._xff = list(xff_list or [])

            def get_all(self, name):
                if name.lower() == "x-forwarded-for":
                    return list(self._xff)
                return None

        orig_env = os.environ.get("TRUST_PROXY_HOPS")
        try:
            # TRUST_PROXY_HOPS=2 (Firebase Hosting edge -> Cloud Run GFE):
            # Attacker prepends arbitrary spoofed IPs; parts[-2] always selects real client IP.
            os.environ["TRUST_PROXY_HOPS"] = "2"
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["198.51.100.42, 34.120.0.10"]),
                    ("10.0.0.1", 443),
                ),
                "198.51.100.42",
            )
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["203.0.113.99, 198.51.100.42, 34.120.0.10"]),
                    ("10.0.0.1", 443),
                ),
                "198.51.100.42",
            )
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["203.0.113.1, 203.0.113.2", "198.51.100.42, 34.120.0.10"]),
                    ("10.0.0.1", 443),
                ),
                "198.51.100.42",
            )
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["garbage-spoof, 198.51.100.42, 34.120.0.10"]),
                    ("10.0.0.1", 443),
                ),
                "198.51.100.42",
            )
            # Malformed selected hop falls back safely to socket peer
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["198.51.100.42, not-an-ip, 34.120.0.10"]),
                    ("10.0.0.1", 443),
                ),
                "10.0.0.1",
            )

            # TRUST_PROXY_HOPS=1 (single nginx/Caddy or direct Cloud Run)
            os.environ["TRUST_PROXY_HOPS"] = "1"
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["203.0.113.99, 198.51.100.42"]),
                    ("10.0.0.1", 443),
                ),
                "198.51.100.42",
            )

            # TRUST_PROXY_HOPS=0 (direct/no trusted proxy): ignores XFF completely
            os.environ["TRUST_PROXY_HOPS"] = "0"
            self.assertEqual(
                security_module.get_client_ip(
                    FakeHeaders(["203.0.113.99, 198.51.100.42"]),
                    ("192.0.2.55", 443),
                ),
                "192.0.2.55",
            )

            # End-to-end HTTP rate-limit test: rotating spoofed XFF cannot bypass TRUST_PROXY_HOPS=2
            os.environ["TRUST_PROXY_HOPS"] = "2"
            with tempfile.TemporaryDirectory() as tmpdir:
                db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "xff.db"))
                srv = app_module.create_server("127.0.0.1", 0, db)
                srv.RequestHandlerClass.static_limiter = app_module.RateLimiter(max_requests=2, window_seconds=60)
                base_url = f"http://127.0.0.1:{srv.server_address[1]}"
                t = threading.Thread(target=srv.serve_forever, daemon=True)
                t.start()
                try:
                    st1, _, _ = _http_json(
                        base_url, "GET", "/api/config",
                        headers={"X-Forwarded-For": "203.0.113.1, 198.51.100.42, 34.120.0.10"},
                    )
                    st2, _, _ = _http_json(
                        base_url, "GET", "/api/config",
                        headers={"X-Forwarded-For": "203.0.113.2, 198.51.100.42, 34.120.0.10"},
                    )
                    st3, _, _ = _http_json(
                        base_url, "GET", "/api/config",
                        headers={"X-Forwarded-For": "203.0.113.3, 198.51.100.42, 34.120.0.10"},
                    )
                    st_other, _, _ = _http_json(
                        base_url, "GET", "/api/config",
                        headers={"X-Forwarded-For": "203.0.113.3, 198.51.100.77, 34.120.0.10"},
                    )
                    self.assertEqual((st1, st2, st3, st_other), (200, 200, 429, 200))
                finally:
                    srv.shutdown()
                    srv.server_close()
                    db.close()
        finally:
            if orig_env is None:
                os.environ.pop("TRUST_PROXY_HOPS", None)
            else:
                os.environ["TRUST_PROXY_HOPS"] = orig_env

    def test_sqlite_burn_triggers_immediate_wal_truncate_checkpoint(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "wal_trunc.db"))
            try:
                created = db.create_room("RoomWalTrunc12345", "d" * 64, ttl_seconds=600)
                checkpoints = []
                orig_cp = db._best_effort_wal_checkpoint

                def spy_cp(conn, mode="TRUNCATE"):
                    checkpoints.append(mode)
                    return orig_cp(conn, mode=mode)

                db._best_effort_wal_checkpoint = spy_cp
                self.assertEqual(db.burn_room(created["room_id"], created["host_token"]), "ok")
                self.assertIn("TRUNCATE", checkpoints)
            finally:
                db.close()

    def test_readyz_storage_check_and_health_liveness_separation(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            db = SQLiteRoomDB(db_path=os.path.join(tmpdir, "readyz.db"))
            srv = app_module.create_server("127.0.0.1", 0, db)
            srv.RequestHandlerClass._readyz_cache_ttl = 0.0
            base_url = f"http://127.0.0.1:{srv.server_address[1]}"
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                st_h, body_h, _ = _http_json(base_url, "GET", "/health")
                self.assertEqual(st_h, 200)
                self.assertEqual(body_h, {"status": "ok"})

                st_r, body_r, _ = _http_json(base_url, "GET", "/readyz")
                self.assertEqual(st_r, 200)
                self.assertEqual(body_r, {"status": "ready"})

                # Degraded storage fails /readyz with 503 while /health liveness stays 200
                orig_check = db.check_health
                try:
                    db.check_health = lambda: False
                    st_r_fail, body_r_fail, _ = _http_json(base_url, "GET", "/readyz")
                    self.assertEqual(st_r_fail, 503)
                    self.assertEqual(body_r_fail, {"status": "not_ready"})

                    st_h_still_ok, _, _ = _http_json(base_url, "GET", "/health")
                    self.assertEqual(st_h_still_ok, 200)
                finally:
                    db.check_health = orig_check

                # Caching avoids hammering storage on rapid /readyz bursts
                calls = []
                def counting_check():
                    calls.append(1)
                    return True

                db.check_health = counting_check
                srv.RequestHandlerClass._readyz_cache_ttl = 5.0
                srv.RequestHandlerClass._readyz_cache = None
                for _ in range(3):
                    st_c, _, _ = _http_json(base_url, "GET", "/readyz")
                    self.assertEqual(st_c, 200)
                self.assertEqual(len(calls), 1)
            finally:
                srv.shutdown()
                srv.server_close()
                db.close()

        # FirestoreRoomDB.check_health() treats 404 (not found) as reachable and errors as unhealthy
        fs = FirestoreRoomDB(project_id="test-proj", emulator_host="127.0.0.1:8080")
        fs._get_doc_by_name = lambda _name: None
        self.assertTrue(fs.check_health())
        def fail_fs(_name):
            raise urllib_error.URLError("network down")
        fs._get_doc_by_name = fail_fs
        self.assertFalse(fs.check_health())


if __name__ == "__main__":
    unittest.main()
