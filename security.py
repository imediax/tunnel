"""
HTTP security, rate-limiting, validation, PoP crypto, header, pooling, and log-sanitization helpers for Tunnel.
"""

import base64
import binascii
import hashlib
import hmac
import http.client
import ipaddress
import json
import os
import queue
import re
import threading
import time
from collections import OrderedDict, deque
from typing import Any, Callable, Dict, Optional, Tuple
from urllib import error as urllib_error
from urllib import request as urllib_request
from urllib.parse import unquote, urlparse

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec

MAX_TOKEN_CHARS = 256
MIN_MAILBOX_TOKEN_CHARS = 43

ROOM_ID_PATTERN = re.compile(r"\A(?!__.*__\Z)[A-Za-z0-9_-]{12,64}\Z")
FINGERPRINT_64_HEX_PATTERN = re.compile(r"\A[0-9a-fA-F]{64}\Z")
SHORT_CODE_LOOKUP_ID_PATTERN = re.compile(r"\A[0-9a-f]{64}\Z")
MAILBOX_ID_PATTERN = re.compile(r"\A[0-9a-f]{64}\Z")
RING_ID_PATTERN = re.compile(r"\A(?!__.*__\Z)[A-Za-z0-9_-]{12,64}\Z")
MESSAGE_IV_PATTERN = re.compile(r"\Atv1:[0-9a-fA-F]{24}\Z")
SHORT_CODE_IV_PATTERN = re.compile(r"\Atv[12]c:[0-9a-fA-F]{24}\Z")
RING_IV_PATTERN = re.compile(r"\Atv1r:[0-9a-fA-F]{24}\Z")
CONTACT_CODE_IV_PATTERN = re.compile(r"\Atv[12]k:[0-9a-fA-F]{24}\Z")
B64URL_PUB_PATTERN = re.compile(r"\A[A-Za-z0-9_-]{87}\Z")
IV_PATTERN = re.compile(r"\A[A-Za-z0-9_:+=-]{16,96}\Z")
ASCII_DIGITS_PATTERN = re.compile(r"\A[0-9]+\Z")
PATH_ID_REDACT_PATTERN = re.compile(
    r"(/{1,}(?:r|c|api/{1,}rooms|api/{1,}mailboxes)/{1,})([^\s/?#\"']+)",
    re.IGNORECASE,
)
PATH_QS_REDACT_PATTERN = re.compile(r"\?[^\s\"']*")
_PATH_TOKEN_PATTERN = re.compile(r"/[^\s\"']*")
_MULTI_SLASH_PATTERN = re.compile(r"/{2,}")

_METADATA_TOKEN_URL = (
    "http://metadata.google.internal/computeMetadata/v1"
    "/instance/service-accounts/default/token"
)

# NIST P-256 (secp256r1) domain parameters for uncompressed public key validation.
_P256_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
_P256_A = _P256_P - 3
_P256_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B

# CWE-117 control character escaping table (mirrors BaseHTTPRequestHandler._control_char_table).
_DEFAULT_CONTROL_CHAR_TABLE = {
    c: f"\\x{c:02x}" for c in list(range(0x00, 0x20)) + list(range(0x7F, 0xA0))
}

STRICT_CSP = (
    "default-src 'self'; "
    "script-src 'self'; "
    "style-src 'self'; "
    "img-src 'self'; "
    "connect-src 'self'; "
    "font-src 'self'; "
    "worker-src 'self'; "
    "manifest-src 'self'; "
    "frame-src 'none'; "
    "object-src 'none'; "
    "base-uri 'none'; "
    "frame-ancestors 'none'; "
    "form-action 'self'"
)

SECURITY_HEADERS: Tuple[Tuple[str, str], ...] = (
    ("X-Content-Type-Options", "nosniff"),
    ("X-Frame-Options", "DENY"),
    ("Referrer-Policy", "no-referrer"),
    ("Permissions-Policy", "geolocation=(), microphone=(), camera=(), payment=(), usb=()"),
    ("Cross-Origin-Opener-Policy", "same-origin"),
    ("Cross-Origin-Resource-Policy", "same-origin"),
    ("Content-Security-Policy", STRICT_CSP),
)

_ALLOWED_HTTP_METHODS = frozenset({"GET", "HEAD", "POST", "DELETE", "OPTIONS", "PUT", "PATCH"})


def is_valid_room_id(room_id: str) -> bool:
    return isinstance(room_id, str) and bool(ROOM_ID_PATTERN.fullmatch(room_id))


def is_valid_fingerprint_64_hex(val: str) -> bool:
    return isinstance(val, str) and bool(FINGERPRINT_64_HEX_PATTERN.fullmatch(val))


def is_valid_short_code_lookup_id(val: str) -> bool:
    return isinstance(val, str) and bool(SHORT_CODE_LOOKUP_ID_PATTERN.fullmatch(val))


def is_valid_mailbox_id(val: str) -> bool:
    return isinstance(val, str) and bool(MAILBOX_ID_PATTERN.fullmatch(val))


def is_valid_ring_id(val: str) -> bool:
    return isinstance(val, str) and bool(RING_ID_PATTERN.fullmatch(val))


def is_valid_message_iv(val: str) -> bool:
    return isinstance(val, str) and bool(MESSAGE_IV_PATTERN.fullmatch(val))


def is_valid_short_code_iv(val: str) -> bool:
    return isinstance(val, str) and bool(SHORT_CODE_IV_PATTERN.fullmatch(val))


def is_valid_ring_iv(val: str) -> bool:
    return isinstance(val, str) and bool(RING_IV_PATTERN.fullmatch(val))


def is_valid_contact_code_iv(val: str) -> bool:
    return isinstance(val, str) and bool(CONTACT_CODE_IV_PATTERN.fullmatch(val))


def is_valid_fcm_token(val: str) -> bool:
    if not isinstance(val, str):
        return False
    if val == "":
        return True
    if len(val) > 512:
        return False
    return all(0x21 <= ord(ch) <= 0x7E for ch in val)


def _decode_b64u_exact(val: str) -> Optional[bytes]:
    if not isinstance(val, str) or not val or "=" in val:
        return None
    if not re.fullmatch(r"[A-Za-z0-9_-]+", val):
        return None
    padded = val + "=" * ((4 - len(val) % 4) % 4)
    try:
        raw = base64.urlsafe_b64decode(padded.encode("ascii"))
    except (binascii.Error, ValueError):
        return None
    if base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii") != val:
        return None
    return raw


def is_valid_uncompressed_p256_b64u(val: str) -> bool:
    """Verify canonical base64url uncompressed NIST P-256 public key on-curve."""
    if not isinstance(val, str) or not B64URL_PUB_PATTERN.fullmatch(val):
        return False
    raw = _decode_b64u_exact(val)
    if raw is None or len(raw) != 65 or raw[0] != 0x04:
        return False
    x = int.from_bytes(raw[1:33], "big")
    y = int.from_bytes(raw[33:65], "big")
    if not (0 <= x < _P256_P and 0 <= y < _P256_P):
        return False
    lhs = (y * y) % _P256_P
    rhs = (x * x * x + _P256_A * x + _P256_B) % _P256_P
    return lhs == rhs


def _verify_p256_sig_and_derive_mailbox(
    sig_pub_b64u: str,
    box_pub_b64u: str,
    msg: bytes,
    ts: int,
    pop_sig_b64: str,
    now: int,
) -> Optional[str]:
    if isinstance(ts, bool) or not isinstance(ts, int):
        return None
    if abs(int(now) - ts) > 300:
        return None
    if not isinstance(pop_sig_b64, str) or not pop_sig_b64 or len(pop_sig_b64) > 256:
        return None
    if not is_valid_uncompressed_p256_b64u(sig_pub_b64u) or not is_valid_uncompressed_p256_b64u(box_pub_b64u):
        return None
    raw_sig = _decode_b64u_exact(sig_pub_b64u)
    raw_box = _decode_b64u_exact(box_pub_b64u)
    if raw_sig is None or raw_box is None:
        return None
    if hmac.compare_digest(raw_sig, raw_box):
        return None
    try:
        sig_bytes = base64.b64decode(pop_sig_b64, validate=True)
        pub = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), raw_sig)
        pub.verify(sig_bytes, msg, ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, ValueError, binascii.Error):
        return None
    return hashlib.sha256(b"tunnel-mb-v1|" + raw_sig + raw_box).hexdigest()


def verify_mailbox_pop(
    sig_pub_b64u: str,
    box_pub_b64u: str,
    auth_token: str,
    fcm_token: str,
    ts: int,
    pop_sig_b64: str,
    now: int,
) -> Optional[str]:
    """Verify ECDSA-P256-SHA256 proof-of-possession for POST /api/mailboxes and derive mailbox_id."""
    if not isinstance(auth_token, str) or len(auth_token) < MIN_MAILBOX_TOKEN_CHARS:
        return None
    if not isinstance(fcm_token, str):
        return None
    auth_hash = hashlib.sha256(auth_token.encode("utf-8")).hexdigest()
    fcm_hash = hashlib.sha256(fcm_token.strip().encode("utf-8")).hexdigest()
    msg = f"tunnel-mb-reg-v1|{auth_hash}|{fcm_hash}|{ts}".encode("utf-8")
    return _verify_p256_sig_and_derive_mailbox(
        sig_pub_b64u=sig_pub_b64u,
        box_pub_b64u=box_pub_b64u,
        msg=msg,
        ts=ts,
        pop_sig_b64=pop_sig_b64,
        now=now,
    )


def verify_mailbox_rotate_pop(
    sig_pub_b64u: str,
    box_pub_b64u: str,
    old_auth_token: str,
    new_auth_token: str,
    ts: int,
    pop_sig_b64: str,
    now: int,
) -> Optional[str]:
    """Verify ECDSA-P256-SHA256 proof-of-possession for POST /api/mailboxes/<id>/rotate-token."""
    if not isinstance(old_auth_token, str) or len(old_auth_token) < MIN_MAILBOX_TOKEN_CHARS:
        return None
    if not isinstance(new_auth_token, str) or len(new_auth_token) < MIN_MAILBOX_TOKEN_CHARS:
        return None
    old_hash = hashlib.sha256(old_auth_token.encode("utf-8")).hexdigest()
    new_hash = hashlib.sha256(new_auth_token.encode("utf-8")).hexdigest()
    msg = f"tunnel-mb-rot-v1|{old_hash}|{new_hash}|{ts}".encode("utf-8")
    return _verify_p256_sig_and_derive_mailbox(
        sig_pub_b64u=sig_pub_b64u,
        box_pub_b64u=box_pub_b64u,
        msg=msg,
        ts=ts,
        pop_sig_b64=pop_sig_b64,
        now=now,
    )


def is_valid_iv(val: str) -> bool:
    return isinstance(val, str) and bool(IV_PATTERN.fullmatch(val))


def parse_strict_int(value: Any) -> Optional[int]:
    """Accept only JSON integers (reject bool, float, strings, and containers)."""
    if isinstance(value, bool) or not isinstance(value, int):
        return None
    return value


def parse_strict_bool(value: Any) -> Optional[bool]:
    """Accept only JSON booleans."""
    return value if isinstance(value, bool) else None


def parse_content_length(raw_cl: str) -> Optional[int]:
    """Parse non-negative Content-Length using ASCII digits only."""
    cleaned = raw_cl.strip()
    if not ASCII_DIGITS_PATTERN.fullmatch(cleaned):
        return None
    return int(cleaned)


def reject_json_constant(token: str) -> None:
    """Reject non-standard JSON constants (NaN, Infinity, -Infinity)."""
    raise ValueError(f"Unsupported JSON constant: {token}")


def extract_token_header(
    headers: Any,
    name: str = "X-Chat-Token",
    max_len: int = MAX_TOKEN_CHARS,
) -> str:
    """Extract and bound-check an authentication/join token header value."""
    if headers is None:
        return ""
    raw = headers.get(name, "")
    if not isinstance(raw, str):
        return ""
    token = raw.strip()
    if not token or len(token) > max_len:
        return ""
    if any(ord(ch) < 0x20 or ord(ch) == 0x7F for ch in token):
        return ""
    return token


def trust_proxy_hops() -> int:
    try:
        return max(0, int(os.environ.get("TRUST_PROXY_HOPS", "0")))
    except (TypeError, ValueError):
        return 0


def _normalize_ip_for_rate_limit(addr: ipaddress._BaseAddress) -> str:
    """Normalize IPv4-mapped IPv6 to IPv4 and bucket IPv6 addresses to /64."""
    if isinstance(addr, ipaddress.IPv6Address):
        if addr.ipv4_mapped is not None:
            return str(addr.ipv4_mapped)
        return str(ipaddress.IPv6Network((addr, 64), strict=False))
    return str(addr)


def get_client_ip(headers: Any, client_address: Any) -> str:
    """Resolve client IP from X-Forwarded-For only when trusted hop count is satisfied."""
    hops = trust_proxy_hops()
    xff = ""
    if headers is not None:
        get_all = getattr(headers, "get_all", None)
        if callable(get_all):
            xff_values = get_all("X-Forwarded-For")
            xff = ",".join(str(v) for v in (xff_values or []) if v).strip()
        else:
            raw_xff = headers.get("X-Forwarded-For", "")
            xff = raw_xff.strip() if isinstance(raw_xff, str) else ""
    if hops > 0 and xff:
        parts = [p.strip() for p in xff.split(",") if p.strip()]
        if len(parts) >= hops:
            candidate = parts[-hops]
            try:
                return _normalize_ip_for_rate_limit(ipaddress.ip_address(candidate))
            except ValueError:
                pass
    if client_address:
        raw_peer = str(client_address[0])
        try:
            return _normalize_ip_for_rate_limit(ipaddress.ip_address(raw_peer))
        except ValueError:
            return raw_peer
    return "unknown"


def should_send_hsts(headers: Any) -> bool:
    if os.environ.get("ENABLE_HSTS") == "1":
        return True
    if headers is None:
        return False
    hops = trust_proxy_hops()
    if hops <= 0:
        return False
    get_all = getattr(headers, "get_all", None)
    raw_proto = ""
    if callable(get_all):
        proto_values = get_all("X-Forwarded-Proto")
        if proto_values:
            raw_proto = ",".join(str(v) for v in proto_values if v).strip()
    if not raw_proto:
        raw_val = headers.get("X-Forwarded-Proto", "")
        raw_proto = raw_val.strip() if isinstance(raw_val, str) else ""
    if not raw_proto:
        return False
    parts = [p.strip().lower() for p in raw_proto.split(",") if p.strip()]
    if not parts:
        return False
    chosen = parts[-hops] if len(parts) >= hops else parts[-1]
    return chosen == "https"


def apply_security_headers(
    send_header: Callable[[str, str], None],
    headers: Any,
    cache_control: str = "no-store",
) -> None:
    for name, value in SECURITY_HEADERS:
        send_header(name, value)
    send_header("Cache-Control", cache_control)
    if should_send_hsts(headers):
        send_header("Strict-Transport-Security", "max-age=63072000; includeSubDomains; preload")


def build_busy_503_response() -> bytes:
    """Pre-format an HTTP 503 response with all standard security headers."""
    body = b'{"error": "Server busy, please retry shortly"}'
    header_lines = [
        b"HTTP/1.1 503 Service Unavailable",
        b"Content-Type: application/json; charset=utf-8",
        f"Content-Length: {len(body)}".encode("ascii"),
        b"Cache-Control: no-store",
    ]
    for name, value in SECURITY_HEADERS:
        header_lines.append(f"{name}: {value}".encode("ascii"))
    header_lines.append(b"Connection: close")
    return b"\r\n".join(header_lines) + b"\r\n\r\n" + body


def _normalize_path_token_for_log(match: "re.Match[str]") -> str:
    token = match.group(0)
    if "?" in token:
        path_part, _qs = token.split("?", 1)
        has_qs = True
    else:
        path_part = token
        has_qs = False
    norm_path = path_part
    for _ in range(2):
        decoded = unquote(norm_path)
        if decoded == norm_path:
            break
        norm_path = decoded
    norm_path = _MULTI_SLASH_PATTERN.sub("/", norm_path)
    norm_path = PATH_ID_REDACT_PATTERN.sub(r"\1[REDACTED]", norm_path)
    return f"{norm_path}?[REDACTED]" if has_qs else norm_path


def sanitize_log_message(
    message: str,
    control_char_table: Optional[Dict[int, str]] = None,
) -> str:
    """Escape control characters (CWE-117), normalize encoded/double slashes, and redact IDs/query strings."""
    table = control_char_table if control_char_table is not None else _DEFAULT_CONTROL_CHAR_TABLE
    cleaned = message.translate(table)
    cleaned = _PATH_TOKEN_PATTERN.sub(_normalize_path_token_for_log, cleaned)
    cleaned = PATH_ID_REDACT_PATTERN.sub(r"\1[REDACTED]", cleaned)
    cleaned = PATH_QS_REDACT_PATTERN.sub("?[REDACTED]", cleaned)
    cleaned = cleaned.translate(table)
    return cleaned


def redact_path_for_log(raw_path: str) -> str:
    """Return a path stripped of query/fragment and with room/mailbox IDs redacted."""
    if not raw_path:
        return "unknown"
    try:
        parsed_path = unquote(urlparse(raw_path).path)
    except Exception:
        return "unknown"
    return sanitize_log_message(parsed_path or "/")


def format_error_diagnostic(method: str, raw_path: str, exc: BaseException) -> str:
    """
    Format non-secret diagnostic context for 503/500 backend errors.
    Never logs exception messages, URLs, room IDs, tokens, headers, or payloads.
    """
    safe_method = method if method in _ALLOWED_HTTP_METHODS else "UNKNOWN"
    safe_path = redact_path_for_log(raw_path)
    exc_class = type(exc).__name__
    parts = [f"backend_error method={safe_method}", f"path={safe_path}", f"exc={exc_class}"]
    if isinstance(exc, urllib_error.HTTPError):
        parts.append(f"http_status={exc.code}")
    return " ".join(parts)


class GcpMetadataTokenCache:
    """Thread-safe shared GCE/Cloud Run metadata OAuth token cache with lock-free fetch."""

    def __init__(self, metadata_url: str = _METADATA_TOKEN_URL):
        self._metadata_url = metadata_url
        self._lock = threading.Lock()
        self._cached_token: Optional[str] = None
        self._token_expiry: float = 0.0
        self._backoff_until: float = 0.0

    def _fetch_metadata_token_unlocked(self, timeout: float = 2.0) -> Tuple[Optional[str], int]:
        try:
            req = urllib_request.Request(
                self._metadata_url,
                headers={"Metadata-Flavor": "Google"},
            )
            with urllib_request.urlopen(req, timeout=max(0.2, min(2.0, timeout))) as resp:
                raw = resp.read(16_384).decode("utf-8")
            data = json.loads(raw)
            token = data.get("access_token")
            expires_in = int(data.get("expires_in", 300))
            if isinstance(token, str) and token:
                return token, expires_in
        except Exception:
            pass
        return None, 0

    def get_token(
        self,
        force_refresh: bool = False,
        failed_token: Optional[str] = None,
        timeout: float = 2.0,
    ) -> Optional[str]:
        with self._lock:
            now = time.monotonic()
            if self._cached_token and now < self._token_expiry:
                if not force_refresh or (failed_token is not None and self._cached_token != failed_token):
                    return self._cached_token
            if now < self._backoff_until:
                if not (force_refresh and failed_token is not None and self._cached_token == failed_token):
                    return None
        token, expires_in = self._fetch_metadata_token_unlocked(timeout=timeout)
        with self._lock:
            now = time.monotonic()
            if token:
                ttl = max(1, expires_in - 60) if expires_in > 60 else max(1, expires_in // 2)
                self._cached_token = token
                self._token_expiry = now + ttl
                self._backoff_until = 0.0
                return token
            self._backoff_until = now + 1.5
            return None

    def invalidate(self, failed_token: Optional[str] = None) -> None:
        with self._lock:
            if failed_token is None or self._cached_token == failed_token:
                self._cached_token = None
                self._token_expiry = 0.0


SHARED_GCP_TOKEN_CACHE = GcpMetadataTokenCache()


class ResponseTooLargeError(ValueError):
    """Raised when an upstream HTTP response exceeds its safety byte limit."""


class HttpsJsonPool:
    """Thread-safe bounded HTTPS keep-alive connection pool for JSON REST APIs."""

    def __init__(self, max_per_host: int = 16):
        self._max_per_host = max(1, max_per_host)
        self._lock = threading.Lock()
        self._pools: Dict[Tuple[str, int], "queue.LifoQueue[http.client.HTTPSConnection]"] = {}

    def _get_queue(self, key: Tuple[str, int]) -> "queue.LifoQueue[http.client.HTTPSConnection]":
        with self._lock:
            q = self._pools.get(key)
            if q is None:
                q = queue.LifoQueue(maxsize=self._max_per_host)
                self._pools[key] = q
            return q

    def _acquire(self, host: str, port: int, timeout: float) -> Tuple[http.client.HTTPSConnection, bool]:
        q = self._get_queue((host, port))
        try:
            conn = q.get_nowait()
            conn.timeout = timeout
            if conn.sock is not None:
                conn.sock.settimeout(timeout)
            return conn, True
        except queue.Empty:
            return http.client.HTTPSConnection(host, port, timeout=timeout), False

    def _release(self, host: str, port: int, conn: http.client.HTTPSConnection, reusable: bool) -> None:
        if not reusable:
            try:
                conn.close()
            except Exception:
                pass
            return
        q = self._get_queue((host, port))
        try:
            q.put_nowait(conn)
        except queue.Full:
            try:
                conn.close()
            except Exception:
                pass

    def request_json(
        self,
        method: str,
        url: str,
        headers: Dict[str, str],
        body_bytes: Optional[bytes] = None,
        timeout: float = 5.0,
        max_bytes: int = 2_097_152,
        idempotent: bool = False,
    ) -> Tuple[int, bytes]:
        parsed = urlparse(url)
        if parsed.scheme != "https" or not parsed.hostname:
            raise ValueError("HttpsJsonPool requires an https:// URL.")
        host = parsed.hostname
        port = parsed.port or 443
        target = parsed.path or "/"
        if parsed.query:
            target = f"{target}?{parsed.query}"

        req_headers = dict(headers)
        req_headers.setdefault("Connection", "keep-alive")
        if body_bytes is not None:
            req_headers["Content-Length"] = str(len(body_bytes))

        max_tries = 2 if idempotent else 1
        last_exc: Optional[BaseException] = None
        attempt = 0
        while attempt < max_tries:
            conn, was_reused = self._acquire(host, port, timeout)
            reusable = False
            try:
                conn.request(method, target, body=body_bytes, headers=req_headers)
                resp = conn.getresponse()
                raw = resp.read(max_bytes + 1)
                if len(raw) > max_bytes:
                    raise ResponseTooLargeError("Upstream HTTP response exceeded safety cap.")
                conn_hdr = (resp.getheader("Connection") or "").lower()
                reusable = (not resp.will_close) and ("close" not in conn_hdr) and (resp.status < 500)
                return int(resp.status), raw
            except ResponseTooLargeError:
                reusable = False
                raise
            except (http.client.RemoteDisconnected, http.client.BadStatusLine, BrokenPipeError, ConnectionResetError) as exc:
                reusable = False
                last_exc = exc
                if was_reused and attempt == 0 and max_tries < 2:
                    # Safe to retry once on a fresh socket when a pooled keep-alive socket died before reply.
                    max_tries = 2
                    attempt += 1
                    continue
                if attempt + 1 < max_tries:
                    attempt += 1
                    continue
                raise
            except Exception:
                reusable = False
                raise
            finally:
                self._release(host, port, conn, reusable)
        if last_exc is not None:
            raise last_exc
        raise http.client.HTTPException("HTTPS pool request failed.")

    def close_all(self) -> None:
        with self._lock:
            queues = list(self._pools.values())
            self._pools.clear()
        for q in queues:
            while True:
                try:
                    conn = q.get_nowait()
                    try:
                        conn.close()
                    except Exception:
                        pass
                except queue.Empty:
                    break


class DeadlineReader:
    """Wraps BufferedReader to enforce wall-clock deadlines during header and body reads."""

    def __init__(self, rfile: Any, sock: Any):
        self._rfile = rfile
        self._sock = sock
        self._deadline: Optional[float] = None
        self._buf = bytearray()

    def set_deadline(self, deadline: Optional[float]) -> None:
        self._deadline = deadline

    def readline(self, limit: int = -1) -> bytes:
        max_len = limit if limit is not None and limit >= 0 else 65537
        while True:
            nl = self._buf.find(b"\n")
            if nl != -1:
                take = min(nl + 1, max_len)
                out = bytes(self._buf[:take])
                del self._buf[:take]
                return out
            if len(self._buf) >= max_len:
                out = bytes(self._buf[:max_len])
                del self._buf[:max_len]
                return out
            if self._deadline is not None:
                rem = self._deadline - time.monotonic()
                if rem <= 0:
                    raise TimeoutError("Header read deadline exceeded")
                if self._sock is not None:
                    try:
                        self._sock.settimeout(max(0.05, rem))
                    except OSError:
                        pass
            chunk = self._rfile.read1(min(4096, max_len - len(self._buf)))
            if not chunk:
                out = bytes(self._buf)
                self._buf.clear()
                return out
            self._buf.extend(chunk)

    def read1(self, n: int = -1) -> bytes:
        if self._buf:
            take = len(self._buf) if n < 0 else min(n, len(self._buf))
            out = bytes(self._buf[:take])
            del self._buf[:take]
            return out
        return self._rfile.read1(n)

    def read(self, n: int = -1) -> bytes:
        if n is None or n < 0:
            prefix = bytes(self._buf)
            self._buf.clear()
            return prefix + self._rfile.read()
        chunks = []
        remaining = n
        while remaining > 0:
            chunk = self.read1(remaining)
            if not chunk:
                break
            chunks.append(chunk)
            remaining -= len(chunk)
        return b"".join(chunks)

    def __getattr__(self, name: str):
        return getattr(self._rfile, name)


class RateLimiter:
    """Bounded per-key sliding-window rate limiter that preserves active bans under churn."""

    def __init__(self, max_requests: int = 180, window_seconds: int = 60, max_entries: int = 10000):
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self.max_entries = max_entries
        self._hits: "OrderedDict[str, deque]" = OrderedDict()
        self._lock = threading.Lock()
        self._last_prune = time.monotonic()

    def allow(self, client_ip: str) -> Tuple[bool, int]:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        with self._lock:
            if now - self._last_prune >= self.window_seconds:
                stale = [ip for ip, q in self._hits.items() if not q or q[-1] <= cutoff]
                for ip in stale:
                    del self._hits[ip]
                self._last_prune = now

            if client_ip in self._hits:
                self._hits.move_to_end(client_ip)
                q = self._hits[client_ip]
            else:
                if len(self._hits) >= self.max_entries:
                    stale = [ip for ip, dq in self._hits.items() if not dq or dq[-1] <= cutoff]
                    for ip in stale:
                        del self._hits[ip]
                    if len(self._hits) >= self.max_entries:
                        # Avoid global fail-closed lockout under key churn (e.g. IPv6 rotation).
                        # Prefer evicting the oldest non-rate-limited key so active bans stay
                        # enforced; fall back to LRU eviction only when every tracked key is blocked.
                        victim = None
                        for ip, dq in self._hits.items():
                            while dq and dq[0] <= cutoff:
                                dq.popleft()
                            if len(dq) < self.max_requests:
                                victim = ip
                                break
                        if victim is not None:
                            del self._hits[victim]
                        else:
                            self._hits.popitem(last=False)
                q = deque()
                self._hits[client_ip] = q

            while q and q[0] <= cutoff:
                q.popleft()

            if len(q) >= self.max_requests:
                retry_after = max(1, int(self.window_seconds - (now - q[0])) + 1)
                return False, retry_after

            q.append(now)
            return True, 0
