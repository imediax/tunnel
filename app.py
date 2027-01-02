"""
Tunnel — Paired Anonymous Zero-Knowledge Burn Chat Relay.
Hardened Python HTTP server with pluggable SQLite/Firestore storage.
"""

import argparse
import hashlib
import http.client
import json
import mimetypes
import os
import re
import secrets
import signal
import sqlite3
import sys
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, Optional, Tuple
from urllib import error as urllib_error
from urllib.parse import unquote, urlparse

from db import (
    MAILBOX_TTL_SECONDS,
    MAX_ACK_RING_IDS,
    MAX_IMAGE_BYTES,
    MAX_MESSAGE_CIPHERTEXT_CHARS,
    MAX_RING_CIPHERTEXT_CHARS,
    MAX_SHORT_CODE_PAYLOAD_CHARS,
    RING_TTL_SECONDS,
    SHORT_CODE_TTL_SECONDS,
    ConcurrencyConflictError,
    PayloadTooLargeError,
    RoomStore,
    create_room_store,
)
from fcm import FcmNotifier, create_fcm_notifier
from security import (
    B64URL_PUB_PATTERN,
    FINGERPRINT_64_HEX_PATTERN,
    IV_PATTERN,
    MIN_MAILBOX_TOKEN_CHARS,
    PATH_ID_REDACT_PATTERN,
    PATH_QS_REDACT_PATTERN,
    ROOM_ID_PATTERN,
    STRICT_CSP as _STRICT_CSP,
    DeadlineReader as _DeadlineReader,
    RateLimiter,
    apply_security_headers,
    build_busy_503_response,
    extract_token_header,
    format_error_diagnostic,
    get_client_ip,
    is_valid_contact_code_iv,
    is_valid_fcm_token,
    is_valid_fingerprint_64_hex,
    is_valid_iv,
    is_valid_mailbox_id,
    is_valid_message_iv,
    is_valid_ring_id,
    is_valid_ring_iv,
    is_valid_room_id,
    is_valid_short_code_iv,
    is_valid_short_code_lookup_id,
    is_valid_uncompressed_p256_b64u as _is_valid_uncompressed_p256_b64u,
    parse_content_length,
    parse_strict_bool,
    parse_strict_int,
    reject_json_constant,
    sanitize_log_message,
    trust_proxy_hops,
    verify_mailbox_pop,
    verify_mailbox_rotate_pop,
)

APP_VERSION = "1.5.1"
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
STATIC_DIR = os.path.join(BASE_DIR, "static")

MIN_TTL_SECONDS = 300       # 5 minutes
MAX_TTL_SECONDS = 86400     # 24 hours
MAX_BODY_BYTES = 1_048_576  # 1 MiB max JSON request body (supports up to 512 KiB E2EE photos)
SOCKET_TIMEOUT_SECONDS = 15.0
HEADER_READ_DEADLINE_SECONDS = 10.0
BODY_READ_DEADLINE_SECONDS = 20.0
MAX_CONCURRENT_CONNECTIONS = 128
FCM_INLINE_TIMEOUT_SECONDS = 2.5

_DIRECT_BLOCKED_STATIC = frozenset({
    "index.html",
    "contact-link.html",
    "sw.js",
    "assetlinks.json",
    "manifest.webmanifest",
})

_EXPLICIT_MIME_TYPES = {
    ".html": "text/html; charset=utf-8",
    ".js": "application/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".json": "application/json; charset=utf-8",
    ".svg": "image/svg+xml",
    ".png": "image/png",
    ".webmanifest": "application/manifest+json; charset=utf-8",
}

_STORAGE_UNAVAILABLE_ERRORS = (
    urllib_error.URLError,
    TimeoutError,
    sqlite3.OperationalError,
    http.client.HTTPException,
    ConnectionError,
)


def _has_double_slash_on_guarded_route(path: str) -> bool:
    if "//" not in path:
        return False
    collapsed = re.sub(r"/{2,}", "/", path)
    return collapsed.startswith(("/r/", "/c/", "/api/"))


def _short_key_hash(val: str) -> str:
    return hashlib.sha256(val.encode("utf-8")).hexdigest()[:12]


class BoundedThreadingHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 64
    allow_reuse_address = True

    def __init__(self, server_address, RequestHandlerClass, max_concurrent: int = MAX_CONCURRENT_CONNECTIONS):
        self._conn_semaphore = threading.BoundedSemaphore(max(1, max_concurrent))
        self._active_threads: set[threading.Thread] = set()
        self._threads_lock = threading.Lock()
        super().__init__(server_address, RequestHandlerClass)

    def process_request(self, request, client_address):
        if not self._conn_semaphore.acquire(blocking=False):
            try:
                request.settimeout(0.5)
                request.sendall(build_busy_503_response())
            except Exception:
                pass
            finally:
                self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self._conn_semaphore.release()
            raise

    def process_request_thread(self, request, client_address):
        t = threading.current_thread()
        with self._threads_lock:
            self._active_threads.add(t)
        try:
            super().process_request_thread(request, client_address)
        finally:
            with self._threads_lock:
                self._active_threads.discard(t)
            self._conn_semaphore.release()

    def drain(self, timeout: float = 8.0) -> None:
        end = time.monotonic() + max(0.0, timeout)
        while time.monotonic() < end:
            with self._threads_lock:
                pending = list(self._active_threads)
            if not pending:
                return
            rem = end - time.monotonic()
            if rem <= 0:
                return
            pending[0].join(timeout=max(0.02, rem))


class TunnelHandler(BaseHTTPRequestHandler):
    db: RoomStore
    fcm_notifier: Optional[FcmNotifier] = None
    create_limiter: Optional[RateLimiter] = None
    contact_code_create_limiter: Optional[RateLimiter] = None
    room_auth_limiter: Optional[RateLimiter] = None
    chat_limiter: Optional[RateLimiter] = None
    burn_limiter: Optional[RateLimiter] = None
    short_code_lookup_limiter: Optional[RateLimiter] = None
    global_code_lookup_limiter: Optional[RateLimiter] = None
    mailbox_limiter: Optional[RateLimiter] = None
    ring_limiter: Optional[RateLimiter] = None
    static_limiter: Optional[RateLimiter] = None
    readyz_limiter: Optional[RateLimiter] = None
    _static_cache: Dict[str, Tuple[str, bytes, str]] = {}
    _static_cache_lock = threading.Lock()
    _readyz_cache: Optional[Tuple[float, bool]] = None
    _readyz_cache_lock = threading.Lock()
    _readyz_cache_ttl: float = 2.0

    def version_string(self) -> str:
        return "Tunnel"

    def setup(self):
        super().setup()
        self._response_sent = False
        sock = getattr(self, "request", None)
        if sock is not None:
            try:
                sock.settimeout(SOCKET_TIMEOUT_SECONDS)
            except OSError:
                pass
        if getattr(self, "rfile", None) is not None:
            self.rfile = _DeadlineReader(self.rfile, sock)

    def handle_one_request(self):
        self._response_sent = False
        if isinstance(getattr(self, "rfile", None), _DeadlineReader):
            self.rfile.set_deadline(time.monotonic() + HEADER_READ_DEADLINE_SECONDS)
        super().handle_one_request()

    def parse_request(self):
        ok = super().parse_request()
        if isinstance(getattr(self, "rfile", None), _DeadlineReader):
            self.rfile.set_deadline(None)
        sock = getattr(self, "request", None)
        if sock is not None:
            try:
                sock.settimeout(SOCKET_TIMEOUT_SECONDS)
            except OSError:
                pass
        return ok

    @staticmethod
    def _trust_proxy_hops() -> int:
        return trust_proxy_hops()

    def _get_client_ip(self) -> str:
        return get_client_ip(getattr(self, "headers", None), self.client_address)

    def log_message(self, format, *args):
        raw = format % args
        msg = sanitize_log_message(raw, getattr(self, "_control_char_table", None))
        sys.stderr.write(f"[{self.log_date_time_string()}] - {msg}\n")

    def _log_backend_error(self, exc: BaseException) -> None:
        diag = format_error_diagnostic(
            getattr(self, "command", ""),
            getattr(self, "path", ""),
            exc,
        )
        sys.stderr.write(f"[{self.log_date_time_string()}] - {diag}\n")

    def send_error(self, code, message=None, explain=None):
        head_only = getattr(self, "command", "") == "HEAD"
        try:
            err_msg = message or HTTPStatus(code).phrase
        except ValueError:
            err_msg = message or "Error"
        self._send_json(code, {"error": err_msg}, head_only=head_only)

    def _apply_security_headers(self, cache_control: str = "no-store") -> None:
        apply_security_headers(self.send_header, getattr(self, "headers", None), cache_control)

    def _send_json(
        self,
        status: int,
        payload: Dict[str, Any],
        extra_headers: Optional[Dict[str, str]] = None,
        head_only: bool = False,
    ) -> None:
        self._response_sent = True
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self._apply_security_headers("no-store")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        if not head_only:
            self.wfile.write(body)

    def _send_bytes(
        self,
        status: int,
        content_type: str,
        body: bytes,
        cache_control: str = "no-store",
        head_only: bool = False,
        extra_headers: Optional[Dict[str, str]] = None,
    ) -> None:
        self._response_sent = True
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self._apply_security_headers(cache_control)
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        if not head_only and status != 304:
            self.wfile.write(body)

    def _read_cached_static(self, candidate: str) -> Optional[Tuple[str, bytes, str]]:
        with self._static_cache_lock:
            cached = self._static_cache.get(candidate)
        if cached is not None:
            return cached
        if not os.path.isfile(candidate):
            return None
        ext = os.path.splitext(candidate)[1].lower()
        ctype = _EXPLICIT_MIME_TYPES.get(ext) or mimetypes.guess_type(candidate)[0] or "application/octet-stream"
        with open(candidate, "rb") as f:
            data = f.read()
        etag = f'"{hashlib.sha256(data).hexdigest()[:32]}"'
        entry = (ctype, data, etag)
        with self._static_cache_lock:
            self._static_cache[candidate] = entry
        return entry

    def _serve_file(
        self,
        rel_path: str,
        cache_control: str = "no-cache",
        head_only: bool = False,
        blocked_files: Optional[frozenset] = None,
    ) -> None:
        if "\x00" in rel_path or "\\" in rel_path:
            self._send_json(403, {"error": "Forbidden"}, head_only=head_only)
            return
        real_static = os.path.realpath(STATIC_DIR)
        candidate = os.path.realpath(os.path.join(real_static, rel_path.lstrip("/")))
        try:
            if os.path.commonpath([real_static, candidate]) != real_static:
                self._send_json(403, {"error": "Forbidden"}, head_only=head_only)
                return
        except ValueError:
            self._send_json(403, {"error": "Forbidden"}, head_only=head_only)
            return

        if blocked_files is not None:
            normalized_rel = os.path.relpath(candidate, real_static).replace(os.sep, "/").lower()
            if normalized_rel in blocked_files:
                self._send_json(404, {"error": "Not found"}, head_only=head_only)
                return

        entry = self._read_cached_static(candidate)
        if entry is None:
            self._send_json(404, {"error": "Not found"}, head_only=head_only)
            return
        ctype, data, etag = entry
        inm = self.headers.get("If-None-Match", "") if self.headers is not None else ""
        if inm and any(part.strip() in (etag, "*") for part in inm.split(",")):
            self._response_sent = True
            self.send_response(304)
            self._apply_security_headers(cache_control)
            self.send_header("ETag", etag)
            self.end_headers()
            return
        self._send_bytes(
            200,
            ctype,
            data,
            cache_control=cache_control,
            head_only=head_only,
            extra_headers={"ETag": etag},
        )

    def _read_json_body(
        self,
        require_json_content_type: bool = True,
    ) -> Tuple[Optional[Dict[str, Any]], Optional[Tuple[int, str]]]:
        if self.headers.get("Transfer-Encoding") is not None:
            self.close_connection = True
            return None, (501, "Transfer-Encoding is not supported.")

        cl_values = self.headers.get_all("Content-Length")
        if cl_values and len(cl_values) > 1:
            self.close_connection = True
            return None, (400, "Duplicate Content-Length header.")

        raw_cl = cl_values[0] if cl_values else None
        if raw_cl is None:
            length = 0
        else:
            parsed_len = parse_content_length(raw_cl)
            if parsed_len is None:
                self.close_connection = True
                return None, (400, "Invalid Content-Length header.")
            if parsed_len > MAX_BODY_BYTES:
                self.close_connection = True
                return None, (413, "Request payload too large.")
            length = parsed_len

        raw_ctype = self.headers.get("Content-Type")
        if raw_ctype is not None:
            ctype = raw_ctype.split(";")[0].strip().lower()
            if require_json_content_type and ctype != "application/json":
                self.close_connection = True
                return None, (415, "Content-Type must be application/json.")
        elif length > 0 and require_json_content_type:
            self.close_connection = True
            return None, (415, "Content-Type must be application/json.")

        if length == 0:
            return {}, None

        deadline = time.monotonic() + BODY_READ_DEADLINE_SECONDS
        chunks = []
        remaining = length
        sock = getattr(self, "request", None)
        while remaining > 0:
            left = deadline - time.monotonic()
            if left <= 0:
                self.close_connection = True
                return None, (408, "Request body read timed out.")
            if sock is not None:
                try:
                    sock.settimeout(max(0.05, left))
                except OSError:
                    pass
            try:
                chunk = self.rfile.read1(min(remaining, 16384))
            except (TimeoutError, OSError):
                self.close_connection = True
                return None, (408, "Request body read timed out.")
            if not chunk:
                self.close_connection = True
                return None, (400, "Incomplete request body.")
            chunks.append(chunk)
            remaining -= len(chunk)

        try:
            parsed = json.loads(
                b"".join(chunks).decode("utf-8"),
                parse_constant=reject_json_constant,
            )
        except Exception:
            return None, (400, "Invalid JSON payload.")
        if not isinstance(parsed, dict):
            return None, (400, "JSON body must be an object.")
        return parsed, None

    def _check_rate_limit(
        self,
        limiter: Optional[RateLimiter],
        head_only: bool = False,
        key: Optional[str] = None,
    ) -> bool:
        if limiter is None:
            return True
        bucket_key = key if key is not None else self._get_client_ip()
        ok, retry = limiter.allow(bucket_key)
        if not ok:
            self._send_json(
                429,
                {"error": "Too many requests. Please slow down."},
                extra_headers={"Retry-After": str(retry)},
                head_only=head_only,
            )
            return False
        return True

    def _extract_room_id(
        self,
        path: str,
        suffix: str,
        limiter: Optional[RateLimiter],
        head_only: bool = False,
        key_by_id: bool = False,
    ) -> Optional[str]:
        prefix_len = len("/api/rooms/")
        room_id = path[prefix_len:-len(suffix)] if suffix else path[prefix_len:]
        if not is_valid_room_id(room_id):
            if not self._check_rate_limit(self.room_auth_limiter or limiter, head_only=head_only):
                return None
            self._send_json(400, {"error": "Invalid room ID."}, head_only=head_only)
            return None
        key = f"{self._get_client_ip()}:{_short_key_hash(room_id)}" if key_by_id else None
        if not self._check_rate_limit(limiter, head_only=head_only, key=key):
            return None
        return room_id

    def _extract_mailbox_id(
        self,
        path: str,
        suffix: str,
        limiter: Optional[RateLimiter],
        head_only: bool = False,
        key_by_id: bool = False,
    ) -> Optional[str]:
        prefix_len = len("/api/mailboxes/")
        mailbox_id = (path[prefix_len:-len(suffix)] if suffix else path[prefix_len:]).strip().lower()
        if not is_valid_mailbox_id(mailbox_id):
            if not self._check_rate_limit(self.room_auth_limiter or limiter, head_only=head_only):
                return None
            self._send_json(400, {"error": "Invalid mailbox ID."}, head_only=head_only)
            return None
        key = f"{self._get_client_ip()}:{_short_key_hash(mailbox_id)}" if key_by_id else None
        if not self._check_rate_limit(limiter, head_only=head_only, key=key):
            return None
        return mailbox_id

    def _read_request_path(self) -> str:
        raw = self.path.split("?", 1)[0].split("#", 1)[0]
        if raw.startswith("//"):
            return unquote(raw)
        return unquote(urlparse(self.path).path)

    def _check_storage_ready(self) -> bool:
        cls = type(self)
        ttl = max(0.0, float(getattr(cls, "_readyz_cache_ttl", 0.0)))
        now = time.monotonic()
        if ttl > 0.0:
            with cls._readyz_cache_lock:
                cached = cls._readyz_cache
                if cached is not None and (now - cached[0]) < ttl:
                    return cached[1]
        ready = False
        try:
            ready = bool(self.db.check_health())
        except Exception:
            ready = False
        if ttl > 0.0:
            with cls._readyz_cache_lock:
                cls._readyz_cache = (time.monotonic(), ready)
        return ready

    def _handle_get_or_head(self, head_only: bool = False) -> None:
        path = self._read_request_path()

        if path == "/health":
            self._send_json(200, {"status": "ok"}, head_only=head_only)
            return

        if path == "/readyz":
            if not self._check_rate_limit(self.readyz_limiter, head_only=head_only):
                return
            if self._check_storage_ready():
                self._send_json(200, {"status": "ready"}, head_only=head_only)
            else:
                self._send_json(503, {"status": "not_ready"}, head_only=head_only)
            return

        if _has_double_slash_on_guarded_route(path):
            self._send_json(400, {"error": "Invalid path."}, head_only=head_only)
            return

        is_room_meta = path.startswith("/api/rooms/") and path.endswith("/meta")
        if not is_room_meta and not self._check_rate_limit(self.static_limiter, head_only=head_only):
            return

        if path == "/api/config":
            self._send_json(
                200,
                {
                    "version": APP_VERSION,
                    "min_ttl_seconds": MIN_TTL_SECONDS,
                    "max_ttl_seconds": MAX_TTL_SECONDS,
                    "max_message_ciphertext_chars": MAX_MESSAGE_CIPHERTEXT_CHARS,
                    "max_image_bytes": MAX_IMAGE_BYTES,
                    "image_attachments": True,
                    "short_codes": True,
                    "short_code_ttl_seconds": SHORT_CODE_TTL_SECONDS,
                    "short_code_length": 10,
                    "short_code_version": 2,
                    "paired_contacts": True,
                    "mailbox_pop_required": True,
                    "protocol": "tunnel-v1",
                },
                head_only=head_only,
            )
            return

        if path == "/robots.txt":
            self._send_bytes(
                200,
                "text/plain; charset=utf-8",
                b"User-agent: *\nDisallow: /r/\nDisallow: /c/\nDisallow: /api/\n",
                cache_control="public, max-age=3600",
                head_only=head_only,
            )
            return

        static_routes = {
            "/.well-known/assetlinks.json": ("assetlinks.json", "public, max-age=3600"),
            "/manifest.webmanifest": ("manifest.webmanifest", "public, max-age=3600"),
            "/sw.js": ("sw.js", "no-cache"),
        }
        if path in static_routes:
            rel_file, cache_ctrl = static_routes[path]
            self._serve_file(rel_file, cache_control=cache_ctrl, head_only=head_only)
            return

        if path == "/c" or path == "/c/" or path.startswith("/c/"):
            self._serve_file("contact-link.html", cache_control="no-store", head_only=head_only)
            return

        if path == "/" or path.startswith("/r/"):
            self._serve_file("index.html", cache_control="no-store", head_only=head_only)
            return

        if path.startswith("/static/"):
            rel = path[len("/static/"):]
            self._serve_file(
                rel,
                cache_control="public, max-age=300",
                head_only=head_only,
                blocked_files=_DIRECT_BLOCKED_STATIC,
            )
            return

        # GET /api/rooms/<id>/meta (requires join token via X-Chat-Token)
        if path.startswith("/api/rooms/") and path.endswith("/meta"):
            room_id = self._extract_room_id(path, "/meta", self.room_auth_limiter, head_only=head_only)
            if room_id is None:
                return
            join_token = extract_token_header(self.headers)
            meta = self.db.get_room_meta(room_id, join_token=join_token)
            if not meta:
                self._send_json(404, {"error": "Chat room not found, burned, or expired."}, head_only=head_only)
                return
            self._send_json(200, meta, head_only=head_only)
            return

        self._send_json(404, {"error": "Not found"}, head_only=head_only)

    def _run_with_error_boundary(self, fn, head_only: bool = False) -> None:
        try:
            fn()
        except _STORAGE_UNAVAILABLE_ERRORS as exc:
            self._log_backend_error(exc)
            if not getattr(self, "_response_sent", False):
                self._send_json(
                    503,
                    {"error": "Storage temporarily unavailable. Please retry."},
                    head_only=head_only,
                )
        except Exception as exc:
            self._log_backend_error(exc)
            if not getattr(self, "_response_sent", False):
                self._send_json(500, {"error": "Internal server error."}, head_only=head_only)

    def do_HEAD(self) -> None:
        self._run_with_error_boundary(lambda: self._handle_get_or_head(head_only=True), head_only=True)

    def do_GET(self) -> None:
        self._run_with_error_boundary(lambda: self._handle_get_or_head(head_only=False))

    def do_POST(self) -> None:
        self._run_with_error_boundary(self._handle_post)

    def _handle_create_room(self) -> None:
        if not self._check_rate_limit(self.create_limiter):
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_fp = data.get("host_pub_fp", "")
        host_pub_fp = raw_fp.strip().lower() if isinstance(raw_fp, str) else ""
        if not is_valid_fingerprint_64_hex(host_pub_fp):
            self._send_json(400, {"error": "Invalid host public key fingerprint."})
            return

        ttl = parse_strict_int(data["ttl_seconds"]) if "ttl_seconds" in data else 3600
        if ttl is None:
            self._send_json(400, {"error": "Invalid ttl_seconds."})
            return
        if ttl < MIN_TTL_SECONDS or ttl > MAX_TTL_SECONDS:
            self._send_json(
                400,
                {"error": f"ttl_seconds must be between {MIN_TTL_SECONDS} and {MAX_TTL_SECONDS}."},
            )
            return

        passphrase_required = (
            parse_strict_bool(data["passphrase_required"])
            if "passphrase_required" in data
            else False
        )
        if passphrase_required is None:
            self._send_json(400, {"error": "Invalid passphrase_required."})
            return

        room_id = secrets.token_urlsafe(16)
        created = self.db.create_room(
            room_id=room_id,
            host_pub_fp=host_pub_fp,
            ttl_seconds=ttl,
            passphrase_required=passphrase_required,
        )
        self._send_json(201, created)

    def _handle_join_room(self, path: str) -> None:
        room_id = self._extract_room_id(path, "/join", self.room_auth_limiter)
        if room_id is None:
            return
        join_token = extract_token_header(self.headers)
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_pub = data.get("guest_pub", "")
        guest_pub = raw_pub.strip() if isinstance(raw_pub, str) else ""
        if not _is_valid_uncompressed_p256_b64u(guest_pub):
            self._send_json(400, {"error": "Invalid guest public key."})
            return

        try:
            status, result = self.db.join_room(room_id, join_token, guest_pub)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Room join conflict. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Chat room not found, burned, or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Invalid or already used invite token."})
        else:
            self._send_json(200, result or {})

    def _handle_send_message(self, path: str) -> None:
        room_id = self._extract_room_id(path, "/messages", self.chat_limiter, key_by_id=True)
        if room_id is None:
            return
        auth_token = extract_token_header(self.headers)
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        seq = parse_strict_int(data.get("seq"))
        if seq is None:
            self._send_json(400, {"error": "Invalid sequence number."})
            return
        if seq <= 0:
            self._send_json(400, {"error": "Sequence number must be positive."})
            return

        ciphertext = data.get("ciphertext")
        iv = data.get("iv")
        if not isinstance(ciphertext, str) or not ciphertext.strip():
            self._send_json(400, {"error": "Missing ciphertext."})
            return
        if not isinstance(iv, str) or not is_valid_message_iv(iv.strip()):
            self._send_json(400, {"error": "Invalid IV format."})
            return

        try:
            status, result = self.db.send_message(room_id, auth_token, seq, ciphertext.strip(), iv.strip())
        except PayloadTooLargeError as exc:
            self._send_json(413, {"error": str(exc)})
            return
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Chat room has been burned or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized chat token."})
        elif status == "conflict":
            self._send_json(409, {"error": "Room not paired or duplicate sequence number."})
        elif status == "bad_seq":
            self._send_json(400, {"error": "Out-of-order message sequence number."})
        elif status == "queue_full":
            self._send_json(429, {"error": "Peer unread queue is full. Wait for peer to sync."})
        else:
            code = 200 if (result or {}).get("idempotent") else 201
            self._send_json(code, result or {})

    def _handle_poll_room(self, path: str) -> None:
        room_id = self._extract_room_id(path, "/poll", self.chat_limiter, key_by_id=True)
        if room_id is None:
            return
        auth_token = extract_token_header(self.headers)
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_ack = parse_strict_int(data["ack_seq"]) if "ack_seq" in data else 0
        if raw_ack is None:
            self._send_json(400, {"error": "Invalid ack_seq."})
            return
        ack_seq = max(0, raw_ack)

        try:
            status, result = self.db.poll_room(room_id, auth_token, ack_seq=ack_seq)
        except PayloadTooLargeError:
            self._send_json(502, {"error": "Relay storage response exceeded safety limit."})
            return
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent poll conflict. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Chat room has been burned or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized chat token."})
        else:
            self._send_json(200, result or {})

    def _handle_set_short_code(self, path: str) -> None:
        room_id = self._extract_room_id(path, "/short-code", self.chat_limiter, key_by_id=True)
        if room_id is None:
            return
        auth_token = extract_token_header(self.headers)
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_lookup = data.get("lookup_id", "")
        lookup_id = raw_lookup.strip().lower() if isinstance(raw_lookup, str) else ""
        if not is_valid_short_code_lookup_id(lookup_id):
            self._send_json(400, {"error": "Invalid short code lookup ID."})
            return

        payload = data.get("payload")
        if not isinstance(payload, str) or not payload.strip():
            self._send_json(400, {"error": "Missing short code payload."})
            return
        payload = payload.strip()
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            self._send_json(413, {"error": "Short code payload too large."})
            return

        iv = data.get("iv")
        if not isinstance(iv, str) or not is_valid_short_code_iv(iv.strip()):
            self._send_json(400, {"error": "Invalid short code IV format."})
            return

        try:
            status, result = self.db.set_short_code(
                room_id,
                auth_token,
                lookup_id,
                payload,
                iv.strip(),
                ttl_seconds=SHORT_CODE_TTL_SECONDS,
            )
        except PayloadTooLargeError as exc:
            self._send_json(413, {"error": str(exc)})
            return
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while saving short code. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Chat room not found, burned, or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Only the room host can create a short pairing code."})
        elif status == "conflict":
            self._send_json(409, {"error": "Room is already paired."})
        elif status == "code_exists":
            self._send_json(409, {"error": "Short code collision. Please generate a new code."})
        else:
            self._send_json(201, result or {})

    def _handle_lookup_short_code(self) -> None:
        if not self._check_rate_limit(self.short_code_lookup_limiter):
            return
        if not self._check_rate_limit(self.global_code_lookup_limiter, key="global"):
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_lookup = data.get("lookup_id", "")
        lookup_id = raw_lookup.strip().lower() if isinstance(raw_lookup, str) else ""
        if not is_valid_short_code_lookup_id(lookup_id):
            self._send_json(400, {"error": "Invalid short code lookup ID."})
            return

        try:
            bundle = self.db.lookup_short_code(lookup_id)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while looking up short code. Please retry."})
            return
        if not bundle:
            self._send_json(404, {"error": "Short pairing code not found, already used, or expired."})
            return
        self._send_json(200, bundle)

    def _handle_register_mailbox(self) -> None:
        if not self._check_rate_limit(self.mailbox_limiter):
            return
        auth_token = extract_token_header(self.headers, name="X-Mailbox-Token")
        if len(auth_token) < MIN_MAILBOX_TOKEN_CHARS:
            self._send_json(401, {"error": "Valid X-Mailbox-Token header required."})
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_fcm = data.get("fcm_token", "")
        fcm_token = raw_fcm.strip() if isinstance(raw_fcm, str) else ""
        if not isinstance(raw_fcm, str) or not is_valid_fcm_token(fcm_token):
            self._send_json(400, {"error": "Invalid FCM token format."})
            return

        sig_pub = data.get("sig_pub", "")
        box_pub = data.get("box_pub", "")
        ts = parse_strict_int(data.get("ts"))
        pop_sig = data.get("pop_sig", "")
        if (
            not isinstance(sig_pub, str)
            or not isinstance(box_pub, str)
            or ts is None
            or not isinstance(pop_sig, str)
            or not pop_sig.strip()
        ):
            self._send_json(401, {"error": "Valid mailbox proof-of-possession signature required."})
            return

        derived_mb_id = verify_mailbox_pop(
            sig_pub_b64u=sig_pub.strip(),
            box_pub_b64u=box_pub.strip(),
            auth_token=auth_token,
            fcm_token=fcm_token,
            ts=ts,
            pop_sig_b64=pop_sig.strip(),
            now=int(time.time()),
        )
        if derived_mb_id is None:
            self._send_json(401, {"error": "Invalid mailbox proof-of-possession signature."})
            return

        raw_mb = data.get("mailbox_id")
        if raw_mb is not None and raw_mb != "":
            claimed_mb = raw_mb.strip().lower() if isinstance(raw_mb, str) else ""
            if not is_valid_mailbox_id(claimed_mb) or claimed_mb != derived_mb_id:
                self._send_json(400, {"error": "Mailbox ID does not match public keys."})
                return

        try:
            status, result = self.db.register_mailbox(
                mailbox_id=derived_mb_id,
                auth_token=auth_token,
                fcm_token=fcm_token,
                ttl_seconds=MAILBOX_TTL_SECONDS,
            )
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while registering mailbox. Please retry."})
            return

        if status == "forbidden":
            self._send_json(403, {"error": "Mailbox already registered with a different token."})
        else:
            self._send_json(200, result or {})

    def _handle_rotate_mailbox_token(self, path: str) -> None:
        mailbox_id = self._extract_mailbox_id(path, "/rotate-token", self.mailbox_limiter, key_by_id=True)
        if mailbox_id is None:
            return
        old_token = extract_token_header(self.headers, name="X-Mailbox-Token")
        if len(old_token) < MIN_MAILBOX_TOKEN_CHARS:
            self._send_json(401, {"error": "Valid X-Mailbox-Token header required."})
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_new = data.get("new_auth_token", "")
        new_token = raw_new.strip() if isinstance(raw_new, str) else ""
        if (
            len(new_token) < MIN_MAILBOX_TOKEN_CHARS
            or len(new_token) > 256
            or any(ord(ch) < 0x21 or ord(ch) > 0x7E for ch in new_token)
        ):
            self._send_json(400, {"error": "Invalid new_auth_token."})
            return

        sig_pub = data.get("sig_pub", "")
        box_pub = data.get("box_pub", "")
        ts = parse_strict_int(data.get("ts"))
        pop_sig = data.get("pop_sig", "")
        if (
            not isinstance(sig_pub, str)
            or not isinstance(box_pub, str)
            or ts is None
            or not isinstance(pop_sig, str)
            or not pop_sig.strip()
        ):
            self._send_json(401, {"error": "Valid proof-of-possession signature required."})
            return

        derived_mb_id = verify_mailbox_rotate_pop(
            sig_pub_b64u=sig_pub.strip(),
            box_pub_b64u=box_pub.strip(),
            old_auth_token=old_token,
            new_auth_token=new_token,
            ts=ts,
            pop_sig_b64=pop_sig.strip(),
            now=int(time.time()),
        )
        if derived_mb_id is None or derived_mb_id != mailbox_id:
            self._send_json(401, {"error": "Invalid rotation proof-of-possession signature."})
            return

        try:
            status, result = self.db.rotate_mailbox_token(mailbox_id, old_token, new_token)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while rotating token. Please retry."})
            return
        if status == "not_found":
            self._send_json(404, {"error": "Mailbox not found or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized mailbox token."})
        else:
            self._send_json(200, result or {})

    def _handle_send_ring(self, path: str) -> None:
        mailbox_id = self._extract_mailbox_id(path, "/ring", self.ring_limiter)
        if mailbox_id is None:
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_ephem = data.get("ephem_pub", "")
        ephem_pub = raw_ephem.strip() if isinstance(raw_ephem, str) else ""
        if not _is_valid_uncompressed_p256_b64u(ephem_pub):
            self._send_json(400, {"error": "Invalid ephemeral public key."})
            return

        raw_ct = data.get("ciphertext", "")
        ciphertext = raw_ct.strip() if isinstance(raw_ct, str) else ""
        if not ciphertext:
            self._send_json(400, {"error": "Missing ring ciphertext."})
            return
        if len(ciphertext) > MAX_RING_CIPHERTEXT_CHARS:
            self._send_json(413, {"error": "Ring payload too large."})
            return

        raw_iv = data.get("iv", "")
        iv = raw_iv.strip() if isinstance(raw_iv, str) else ""
        if not is_valid_ring_iv(iv):
            self._send_json(400, {"error": "Invalid ring IV format."})
            return

        raw_ring_id = data.get("ring_id")
        if raw_ring_id is None or (isinstance(raw_ring_id, str) and not raw_ring_id.strip()):
            ring_id = secrets.token_urlsafe(16)
        elif isinstance(raw_ring_id, str) and is_valid_ring_id(raw_ring_id.strip()):
            ring_id = raw_ring_id.strip()
        else:
            self._send_json(400, {"error": "Invalid ring ID."})
            return

        try:
            status, result = self.db.send_ring(
                mailbox_id=mailbox_id,
                ring_id=ring_id,
                ephem_pub=ephem_pub,
                ciphertext=ciphertext,
                iv=iv,
                ttl_seconds=RING_TTL_SECONDS,
            )
        except PayloadTooLargeError as exc:
            self._send_json(413, {"error": str(exc)})
            return
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while sending ring. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Contact mailbox not found or expired."})
            return
        if status == "conflict":
            self._send_json(409, {"error": "Ring ID conflict."})
            return
        if status == "queue_full":
            self._send_json(429, {"error": "Contact mailbox has too many pending requests."})
            return

        payload = dict(result or {})
        is_idempotent = bool(payload.pop("idempotent", False))
        fcm_token = str(payload.pop("_fcm_token", "") or "")
        if fcm_token and self.fcm_notifier is not None:
            fcm_deadline = time.monotonic() + FCM_INLINE_TIMEOUT_SECONDS
            try:
                push_result = self.fcm_notifier.send_ring_wake(fcm_token, deadline=fcm_deadline)
            except TypeError:
                push_result = self.fcm_notifier.send_ring_wake(fcm_token)
            if push_result == "unregistered":
                try:
                    self.db.clear_mailbox_fcm_token(mailbox_id, fcm_token)
                except Exception:
                    pass
        # Uniform value prevents disclosing whether the recipient currently holds an active FCM token.
        payload["push"] = "queued"
        self._send_json(200 if is_idempotent else 201, payload)

    def _handle_poll_mailbox(self, path: str) -> None:
        mailbox_id = self._extract_mailbox_id(path, "/poll", self.chat_limiter, key_by_id=True)
        if mailbox_id is None:
            return
        auth_token = extract_token_header(self.headers, name="X-Mailbox-Token")
        if len(auth_token) < MIN_MAILBOX_TOKEN_CHARS:
            self._send_json(401, {"error": "Valid X-Mailbox-Token header required."})
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_acks = data.get("ack_ring_ids")
        ack_ring_ids: list[str] = []
        if raw_acks is not None:
            if not isinstance(raw_acks, list) or len(raw_acks) > MAX_ACK_RING_IDS:
                self._send_json(400, {"error": f"ack_ring_ids must be a list of at most {MAX_ACK_RING_IDS} IDs."})
                return
            for item in raw_acks:
                if not isinstance(item, str) or not is_valid_ring_id(item.strip()):
                    self._send_json(400, {"error": "Invalid ring ID in ack_ring_ids."})
                    return
                ack_ring_ids.append(item.strip())

        try:
            status, result = self.db.poll_mailbox(mailbox_id, auth_token, ack_ring_ids=ack_ring_ids)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while polling mailbox. Please retry."})
            return

        if status == "not_found":
            self._send_json(404, {"error": "Mailbox not found or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized mailbox token."})
        else:
            self._send_json(200, result or {})

    def _handle_delete_mailbox(self, path: str) -> None:
        mailbox_id = self._extract_mailbox_id(path, "", self.burn_limiter)
        if mailbox_id is None:
            return
        auth_token = extract_token_header(self.headers, name="X-Mailbox-Token")
        if len(auth_token) < MIN_MAILBOX_TOKEN_CHARS:
            self._send_json(401, {"error": "Valid X-Mailbox-Token header required."})
            return
        try:
            status = self.db.delete_mailbox(mailbox_id, auth_token)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while deleting mailbox. Please retry."})
            return
        if status == "not_found":
            self._send_json(404, {"error": "Mailbox not found or already deleted."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized mailbox token."})
        else:
            self._send_json(200, {"status": "deleted"})

    def _handle_set_contact_code(self) -> None:
        if not self._check_rate_limit(self.contact_code_create_limiter):
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_lookup = data.get("lookup_id", "")
        lookup_id = raw_lookup.strip().lower() if isinstance(raw_lookup, str) else ""
        if not is_valid_short_code_lookup_id(lookup_id):
            self._send_json(400, {"error": "Invalid contact code lookup ID."})
            return

        payload = data.get("payload")
        if not isinstance(payload, str) or not payload.strip():
            self._send_json(400, {"error": "Missing contact code payload."})
            return
        payload = payload.strip()
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            self._send_json(413, {"error": "Contact code payload too large."})
            return

        iv = data.get("iv")
        if not isinstance(iv, str) or not is_valid_contact_code_iv(iv.strip()):
            self._send_json(400, {"error": "Invalid contact code IV format."})
            return

        try:
            status, result = self.db.set_contact_code(
                lookup_id=lookup_id,
                payload=payload,
                iv=iv.strip(),
                ttl_seconds=SHORT_CODE_TTL_SECONDS,
            )
        except PayloadTooLargeError as exc:
            self._send_json(413, {"error": str(exc)})
            return
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while saving contact code. Please retry."})
            return

        if status == "code_exists":
            self._send_json(409, {"error": "Contact code collision. Please generate a new code."})
        else:
            self._send_json(201, result or {})

    def _handle_lookup_contact_code(self) -> None:
        if not self._check_rate_limit(self.short_code_lookup_limiter):
            return
        if not self._check_rate_limit(self.global_code_lookup_limiter, key="global"):
            return
        data, err = self._read_json_body()
        if err:
            self._send_json(err[0], {"error": err[1]})
            return
        assert data is not None

        raw_lookup = data.get("lookup_id", "")
        lookup_id = raw_lookup.strip().lower() if isinstance(raw_lookup, str) else ""
        if not is_valid_short_code_lookup_id(lookup_id):
            self._send_json(400, {"error": "Invalid contact code lookup ID."})
            return

        try:
            bundle = self.db.lookup_contact_code(lookup_id)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while looking up contact code. Please retry."})
            return
        if not bundle:
            self._send_json(404, {"error": "Contact add code not found, already used, or expired."})
            return
        self._send_json(200, bundle)

    def _handle_post(self) -> None:
        path = self._read_request_path()
        if _has_double_slash_on_guarded_route(path):
            self._send_json(400, {"error": "Invalid path."})
            return
        if path == "/api/rooms":
            self._handle_create_room()
        elif path == "/api/codes/lookup":
            self._handle_lookup_short_code()
        elif path == "/api/contact-codes":
            self._handle_set_contact_code()
        elif path == "/api/contact-codes/lookup":
            self._handle_lookup_contact_code()
        elif path == "/api/mailboxes":
            self._handle_register_mailbox()
        elif path.startswith("/api/mailboxes/") and path.endswith("/rotate-token"):
            self._handle_rotate_mailbox_token(path)
        elif path.startswith("/api/mailboxes/") and path.endswith("/ring"):
            self._handle_send_ring(path)
        elif path.startswith("/api/mailboxes/") and path.endswith("/poll"):
            self._handle_poll_mailbox(path)
        elif path.startswith("/api/rooms/") and path.endswith("/short-code"):
            self._handle_set_short_code(path)
        elif path.startswith("/api/rooms/") and path.endswith("/join"):
            self._handle_join_room(path)
        elif path.startswith("/api/rooms/") and path.endswith("/messages"):
            self._handle_send_message(path)
        elif path.startswith("/api/rooms/") and path.endswith("/poll"):
            self._handle_poll_room(path)
        else:
            self._check_rate_limit(self.static_limiter) and self._send_json(404, {"error": "Not found"})

    def do_DELETE(self) -> None:
        self._run_with_error_boundary(self._handle_delete)

    def _handle_delete(self) -> None:
        path = self._read_request_path()
        if _has_double_slash_on_guarded_route(path):
            self._send_json(400, {"error": "Invalid path."})
            return
        if path.startswith("/api/mailboxes/"):
            self._handle_delete_mailbox(path)
            return
        if not path.startswith("/api/rooms/"):
            self._check_rate_limit(self.static_limiter) and self._send_json(404, {"error": "Not found"})
            return
        room_id = self._extract_room_id(path, "", self.burn_limiter)
        if room_id is None:
            return
        auth_token = extract_token_header(self.headers)
        try:
            status = self.db.burn_room(room_id, auth_token)
        except ConcurrencyConflictError:
            self._send_json(409, {"error": "Concurrent conflict while burning room. Please retry."})
            return
        if status == "not_found":
            self._send_json(404, {"error": "Chat room already burned or expired."})
        elif status == "forbidden":
            self._send_json(403, {"error": "Unauthorized chat token."})
        else:
            self._send_json(200, {"status": "burned"})


def create_server(
    host: str,
    port: int,
    db: RoomStore,
    fcm_notifier: Optional[FcmNotifier] = None,
) -> BoundedThreadingHTTPServer:
    class BoundHandler(TunnelHandler):
        pass

    BoundHandler.db = db
    BoundHandler.fcm_notifier = fcm_notifier
    BoundHandler.create_limiter = RateLimiter(max_requests=20, window_seconds=60)
    BoundHandler.contact_code_create_limiter = RateLimiter(max_requests=10, window_seconds=300)
    BoundHandler.room_auth_limiter = RateLimiter(max_requests=60, window_seconds=60)
    BoundHandler.chat_limiter = RateLimiter(max_requests=600, window_seconds=60)
    BoundHandler.burn_limiter = RateLimiter(max_requests=60, window_seconds=60)
    BoundHandler.short_code_lookup_limiter = RateLimiter(max_requests=10, window_seconds=300)
    BoundHandler.global_code_lookup_limiter = RateLimiter(max_requests=120, window_seconds=300)
    BoundHandler.mailbox_limiter = RateLimiter(max_requests=30, window_seconds=60)
    BoundHandler.ring_limiter = RateLimiter(max_requests=15, window_seconds=300)
    BoundHandler.static_limiter = RateLimiter(max_requests=240, window_seconds=60)
    BoundHandler.readyz_limiter = RateLimiter(max_requests=60, window_seconds=60)
    BoundHandler._static_cache = {}
    BoundHandler._static_cache_lock = threading.Lock()
    BoundHandler._readyz_cache = None
    BoundHandler._readyz_cache_lock = threading.Lock()
    return BoundedThreadingHTTPServer((host, port), BoundHandler)


def main() -> None:
    parser = argparse.ArgumentParser(description="Tunnel zero-knowledge burn chat server")
    parser.add_argument("--host", default=os.environ.get("HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8080")))
    parser.add_argument("--db-path", default=os.environ.get("DB_PATH", "tunnel.db"))
    args = parser.parse_args()

    db = create_room_store(db_path=args.db_path)
    fcm_notifier = create_fcm_notifier()
    server = create_server(args.host, args.port, db, fcm_notifier=fcm_notifier)

    stop_event = threading.Event()

    def _cleanup_loop() -> None:
        while not stop_event.wait(60.0):
            try:
                db.purge_expired()
            except Exception as exc:
                sys.stderr.write(f"cleanup_error exc={type(exc).__name__}\n")

    threading.Thread(target=_cleanup_loop, daemon=True).start()

    def _handle_signal(_sig, _frame):
        stop_event.set()
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, _handle_signal)
    signal.signal(signal.SIGINT, _handle_signal)

    print(f"Tunnel v{APP_VERSION} ({db.backend_name}) listening on http://{args.host}:{args.port}")
    try:
        server.serve_forever()
    finally:
        stop_event.set()
        server.drain(8.0)
        server.server_close()
        if hasattr(db, "close"):
            try:
                db.close()
            except Exception:
                pass
        if fcm_notifier is not None and hasattr(fcm_notifier, "close"):
            try:
                fcm_notifier.close()
            except Exception:
                pass


if __name__ == "__main__":
    main()
