"""
Database storage for Tunnel — Paired Anonymous Zero-Knowledge Burn Chat.
Supports SQLite (pooled WAL mode + secure_delete) for local dev/self-hosting
and Google Cloud Firestore REST API (STORAGE_BACKEND=firestore) for multi-instance Cloud Run.
"""

import contextlib
import hashlib
import hmac
import http.client
import json
import os
import queue
import random
import re
import secrets as py_secrets
import sqlite3
import threading
import time
from datetime import datetime, timezone
from typing import Any, Dict, List, NamedTuple, Optional, Protocol, Tuple
from urllib import error as urllib_error
from urllib import request as urllib_request
from urllib.parse import quote as url_quote

from security import (
    GcpMetadataTokenCache,
    HttpsJsonPool,
    ResponseTooLargeError,
    SHARED_GCP_TOKEN_CACHE,
)

MAX_QUEUED_MESSAGES_PER_PEER = 100
MAX_MESSAGE_CIPHERTEXT_CHARS = 970_000  # ~720 KB padded encrypted payload (up to 512 KB photo) + base64; safely under Firestore 1 MiB doc cap
MAX_IMAGE_BYTES = 524_288              # 512 KiB max compressed photo binary
MAX_SHORT_CODE_PAYLOAD_CHARS = 2048    # Encrypted {room_id, join_token, host_pub, p} bundle
SHORT_CODE_TTL_SECONDS = 300           # 5-minute pairing window for short codes
MAILBOX_TTL_SECONDS = 90 * 86400       # 90-day sliding TTL for paired-contact mailboxes
RING_TTL_SECONDS = 300                 # 5-minute TTL for incoming ring envelopes
MAX_PENDING_RINGS_PER_MAILBOX = 10
MAX_RING_CIPHERTEXT_CHARS = 4096
MAX_ACK_RING_IDS = 20
MAILBOX_REFRESH_THRESHOLD_SECONDS = 7 * 86400
MAX_FIRESTORE_COMMIT_WRITES = 450      # Safe margin under Firestore's 500-write :commit limit
POLL_MESSAGE_BATCH_LIMIT = 10
POLL_MAX_BATCH_CHARS = 1_048_576       # 1 MiB cumulative ciphertext budget per poll
MAX_FIRESTORE_RESPONSE_BYTES = 2_097_152  # 2 MiB hard read cap
REQUEST_DEADLINE_SECONDS = 20.0
SQLITE_PURGE_BATCH_LIMIT = 500
SQLITE_POOL_MAX_SIZE = 32
_COLLECTION_NAME_RE = re.compile(r"\Atunnel_[A-Za-z0-9_-]{1,120}\Z")
_CAS_CONFLICT_CODES = frozenset({409, 412})
_CAS_400_STATUSES = frozenset({"FAILED_PRECONDITION", "ABORTED", "ALREADY_EXISTS"})
_RETRYABLE_HTTP_CODES = frozenset({429, 500, 502, 503, 504})
_TRANSIENT_IO_ERRORS = (urllib_error.URLError, TimeoutError, ConnectionError, http.client.HTTPException)
_ORIG_URLOPEN = urllib_request.urlopen


class PayloadTooLargeError(ValueError):
    """Raised when an encrypted payload exceeds backend storage limits."""


class ConcurrencyConflictError(RuntimeError):
    """Raised when optimistic concurrency retries exhaust under contention."""


class _FirestoreTimestamp:
    """Marker wrapper for encoding RFC 3339 Firestore timestampValue fields (TTL)."""

    __slots__ = ("iso",)

    def __init__(self, epoch_seconds: int):
        self.iso = (
            datetime.fromtimestamp(max(0, int(epoch_seconds)), tz=timezone.utc)
            .isoformat()
            .replace("+00:00", "Z")
        )


class _RoleState(NamedTuple):
    peer: str
    seq_key: str
    my_ack_key: str
    last_hash_key: str
    cur_seq: int
    peer_seq: int
    my_ack: int
    peer_ack: int


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _msg_digest(seq: int, iv: str, ciphertext: str) -> str:
    return hashlib.sha256(f"{seq}|{iv}|{ciphertext}".encode("utf-8")).hexdigest()


def _get_record_value(record: Any, key: str, default: Any = None) -> Any:
    if isinstance(record, dict):
        return record.get(key, default)
    return record[key]


def _is_expired(expires_at: Any, now: int) -> bool:
    return int(expires_at or 0) <= now


def _identify_role(record: Any, auth_token: str) -> Optional[str]:
    if not auth_token:
        return None
    cand = _hash_token(auth_token)
    host_hash = _get_record_value(record, "host_token_hash") or ""
    guest_hash = _get_record_value(record, "guest_token_hash") or ""
    if host_hash and hmac.compare_digest(host_hash, cand):
        return "host"
    if guest_hash and hmac.compare_digest(guest_hash, cand):
        return "guest"
    return None


def _is_waiting_join_token_valid(record: Any, cand_hash: str) -> bool:
    if _get_record_value(record, "status") != "waiting":
        return False
    stored_join_hash = _get_record_value(record, "join_token_hash") or ""
    return bool(stored_join_hash) and hmac.compare_digest(stored_join_hash, cand_hash)


def _new_room_material(ttl_seconds: int) -> Tuple[int, int, str, str]:
    now = int(time.time())
    expires_at = now + ttl_seconds
    host_token = py_secrets.token_urlsafe(32)
    join_token = py_secrets.token_urlsafe(32)
    return now, expires_at, host_token, join_token


def _format_created_room(
    room_id: str,
    host_token: str,
    join_token: str,
    expires_at: int,
    now: int,
) -> Dict[str, Any]:
    return {
        "room_id": room_id,
        "host_token": host_token,
        "join_token": join_token,
        "expires_at": expires_at,
        "server_time": now,
    }


def _format_room_meta(room_id: str, record: Any, now: int) -> Dict[str, Any]:
    return {
        "id": room_id,
        "status": _get_record_value(record, "status", "waiting"),
        "host_pub_fp": _get_record_value(record, "host_pub_fp", ""),
        "passphrase_required": bool(_get_record_value(record, "passphrase_required", False)),
        "expires_at": int(_get_record_value(record, "expires_at", 0)),
        "server_time": now,
    }


def _role_state(role: str, record: Any) -> _RoleState:
    if role == "host":
        return _RoleState(
            peer="guest",
            seq_key="host_seq",
            my_ack_key="host_ack_seq",
            last_hash_key="host_last_msg_hash",
            cur_seq=int(_get_record_value(record, "host_seq", 0)),
            peer_seq=int(_get_record_value(record, "guest_seq", 0)),
            my_ack=int(_get_record_value(record, "host_ack_seq", 0)),
            peer_ack=int(_get_record_value(record, "guest_ack_seq", 0)),
        )
    return _RoleState(
        peer="host",
        seq_key="guest_seq",
        my_ack_key="guest_ack_seq",
        last_hash_key="guest_last_msg_hash",
        cur_seq=int(_get_record_value(record, "guest_seq", 0)),
        peer_seq=int(_get_record_value(record, "host_seq", 0)),
        my_ack=int(_get_record_value(record, "guest_ack_seq", 0)),
        peer_ack=int(_get_record_value(record, "host_ack_seq", 0)),
    )


def _evaluate_send(
    state: _RoleState,
    seq: int,
    msg_hash: str,
    stored_last_hash: str,
    expires_at: int,
    now: int,
) -> Optional[Tuple[str, Optional[Dict[str, Any]]]]:
    """Return early response for idempotent/invalid/full sends, or None to proceed with write."""
    if seq == state.cur_seq:
        if stored_last_hash and hmac.compare_digest(stored_last_hash, msg_hash):
            return "ok", {
                "seq": seq,
                "expires_at": expires_at,
                "server_time": now,
                "idempotent": True,
            }
        return "conflict", None
    if seq < state.cur_seq:
        return "conflict", None
    if seq != state.cur_seq + 1:
        return "bad_seq", None
    if (state.cur_seq - state.peer_ack) >= MAX_QUEUED_MESSAGES_PER_PEER:
        return "queue_full", None
    return None


def _clamp_ack_seq(ack_seq: int, my_ack: int, peer_seq: int) -> int:
    return max(my_ack, min(int(ack_seq), peer_seq))


def _format_poll_response(
    record: Any,
    role: str,
    peer_ack: int,
    my_ack: int,
    messages: List[Dict[str, Any]],
    expires_at: int,
    now: int,
) -> Dict[str, Any]:
    status = _get_record_value(record, "status", "waiting")
    out: Dict[str, Any] = {
        "status": status,
        "role": role,
        "peer_ack_seq": peer_ack,
        "my_ack_seq": my_ack,
        "messages": messages,
        "expires_at": expires_at,
        "server_time": now,
    }
    guest_pub = _get_record_value(record, "guest_pub")
    if status == "paired" and guest_pub:
        out["guest_pub"] = guest_pub
    return out


def _parse_pending_rings_meta(raw: Any, now: int) -> Tuple[List[Dict[str, Any]], List[str]]:
    """Split stored pending_rings_meta JSON into (active_entries, expired_ring_ids)."""
    if not raw or not isinstance(raw, str):
        return [], []
    try:
        items = json.loads(raw)
    except Exception:
        return [], []
    if not isinstance(items, list):
        return [], []
    active: List[Dict[str, Any]] = []
    expired_ids: List[str] = []
    seen = set()
    for item in items:
        if not isinstance(item, dict):
            continue
        rid = item.get("id")
        if not isinstance(rid, str) or not rid or rid in seen:
            continue
        seen.add(rid)
        try:
            exp = int(item.get("exp", 0))
        except (TypeError, ValueError):
            expired_ids.append(rid)
            continue
        if _is_expired(exp, now):
            expired_ids.append(rid)
        else:
            active.append({"id": rid, "exp": exp})
    return active, expired_ids


def _format_ring_entry(row_or_dict: Any) -> Dict[str, Any]:
    return {
        "ring_id": _get_record_value(row_or_dict, "ring_id", ""),
        "ephem_pub": _get_record_value(row_or_dict, "ephem_pub", ""),
        "ciphertext": _get_record_value(row_or_dict, "ciphertext", ""),
        "iv": _get_record_value(row_or_dict, "iv", ""),
        "expires_at": int(_get_record_value(row_or_dict, "expires_at", 0)),
    }


def _verify_mailbox_token(record: Any, auth_token: str) -> bool:
    if not auth_token:
        return False
    stored = _get_record_value(record, "auth_token_hash") or ""
    if not stored:
        return False
    return hmac.compare_digest(stored, _hash_token(auth_token))


def _read_bounded_resp(resp: Any, max_bytes: int = MAX_FIRESTORE_RESPONSE_BYTES) -> bytes:
    try:
        raw_bytes = resp.read(max_bytes + 1)
    except TypeError:
        raw_bytes = resp.read()
    if len(raw_bytes) > max_bytes:
        raise PayloadTooLargeError("Firestore response exceeded safety cap.")
    return raw_bytes


def _validate_tunnel_collection_name(name: str, env_key: str) -> str:
    clean = (name or "").strip()
    if not _COLLECTION_NAME_RE.fullmatch(clean):
        raise ValueError(f"{env_key} must start with 'tunnel_' and contain only [A-Za-z0-9_-].")
    return clean


class RoomStore(Protocol):
    """Storage interface implemented by SQLite and Firestore room backends."""

    backend_name: str

    def create_room(
        self,
        room_id: str,
        host_pub_fp: str,
        ttl_seconds: int = 3600,
        passphrase_required: bool = False,
    ) -> Dict[str, Any]: ...

    def get_room_meta(self, room_id: str, join_token: str = "") -> Optional[Dict[str, Any]]: ...

    def join_room(
        self,
        room_id: str,
        join_token: str,
        guest_pub: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def send_message(
        self,
        room_id: str,
        auth_token: str,
        seq: int,
        ciphertext: str,
        iv: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def poll_room(
        self,
        room_id: str,
        auth_token: str,
        ack_seq: int = 0,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def burn_room(self, room_id: str, auth_token: str) -> str: ...

    def set_short_code(
        self,
        room_id: str,
        auth_token: str,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def lookup_short_code(self, lookup_id: str) -> Optional[Dict[str, Any]]: ...

    def register_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        fcm_token: str = "",
        ttl_seconds: int = MAILBOX_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def rotate_mailbox_token(
        self,
        mailbox_id: str,
        old_auth_token: str,
        new_auth_token: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def send_ring(
        self,
        mailbox_id: str,
        ring_id: str,
        ephem_pub: str,
        ciphertext: str,
        iv: str,
        ttl_seconds: int = RING_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def clear_mailbox_fcm_token(self, mailbox_id: str, stale_token: str) -> None: ...

    def poll_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        ack_ring_ids: Optional[List[str]] = None,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def delete_mailbox(self, mailbox_id: str, auth_token: str) -> str: ...

    def set_contact_code(
        self,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]: ...

    def lookup_contact_code(self, lookup_id: str) -> Optional[Dict[str, Any]]: ...

    def purge_expired(self) -> int: ...

    def check_health(self) -> bool: ...

    def close(self) -> None: ...


class SQLiteRoomDB:
    """Pooled SQLite backend with WAL mode and secure_delete."""

    backend_name = "sqlite"
    _msg_digest = staticmethod(_msg_digest)
    _identify_role = staticmethod(_identify_role)

    def __init__(self, db_path: str = "tunnel.db"):
        self.db_path = db_path
        self._pool: "queue.LifoQueue[sqlite3.Connection]" = queue.LifoQueue(maxsize=SQLITE_POOL_MAX_SIZE)
        self._closed = False
        self._pool_lock = threading.Lock()
        self._init_db()

    def _open_new_conn(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.db_path, timeout=15.0, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        # Per-connection PRAGMAs set once when the pooled connection is created.
        conn.execute("PRAGMA synchronous = NORMAL")
        conn.execute("PRAGMA foreign_keys = ON")
        conn.execute("PRAGMA secure_delete = ON")
        conn.execute("PRAGMA temp_store = MEMORY")
        return conn

    @contextlib.contextmanager
    def _get_conn(self):
        conn: Optional[sqlite3.Connection] = None
        try:
            conn = self._pool.get_nowait()
        except queue.Empty:
            conn = self._open_new_conn()
        broken = False
        try:
            yield conn
        except sqlite3.DatabaseError:
            broken = True
            raise
        finally:
            if broken or self._closed:
                try:
                    conn.close()
                except Exception:
                    pass
            else:
                try:
                    if conn.in_transaction:
                        conn.rollback()
                    self._pool.put_nowait(conn)
                except (queue.Full, sqlite3.Error):
                    try:
                        conn.close()
                    except Exception:
                        pass

    def close(self) -> None:
        with self._pool_lock:
            self._closed = True
        while True:
            try:
                conn = self._pool.get_nowait()
                try:
                    conn.close()
                except Exception:
                    pass
            except queue.Empty:
                break

    def _init_db(self) -> None:
        parent = os.path.dirname(os.path.abspath(self.db_path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        with self._get_conn() as conn:
            conn.execute("PRAGMA journal_mode = WAL")
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS rooms (
                    id TEXT PRIMARY KEY,
                    status TEXT NOT NULL,
                    host_token_hash TEXT NOT NULL,
                    guest_token_hash TEXT,
                    join_token_hash TEXT,
                    host_pub_fp TEXT NOT NULL,
                    guest_pub TEXT,
                    passphrase_required INTEGER NOT NULL DEFAULT 0,
                    host_seq INTEGER NOT NULL DEFAULT 0,
                    guest_seq INTEGER NOT NULL DEFAULT 0,
                    host_ack_seq INTEGER NOT NULL DEFAULT 0,
                    guest_ack_seq INTEGER NOT NULL DEFAULT 0,
                    host_last_msg_hash TEXT,
                    guest_last_msg_hash TEXT,
                    short_code_lookup_id TEXT,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS chat_messages (
                    room_id TEXT NOT NULL,
                    sender TEXT NOT NULL,
                    seq INTEGER NOT NULL,
                    ciphertext TEXT NOT NULL,
                    iv TEXT NOT NULL,
                    expires_at INTEGER NOT NULL,
                    PRIMARY KEY (room_id, sender, seq),
                    FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS short_codes (
                    lookup_id TEXT PRIMARY KEY,
                    room_id TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    iv TEXT NOT NULL,
                    expires_at INTEGER NOT NULL,
                    FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS mailboxes (
                    mailbox_id TEXT PRIMARY KEY,
                    auth_token_hash TEXT NOT NULL,
                    fcm_token TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS rings (
                    mailbox_id TEXT NOT NULL,
                    ring_id TEXT NOT NULL,
                    ephem_pub TEXT NOT NULL,
                    ciphertext TEXT NOT NULL,
                    iv TEXT NOT NULL,
                    expires_at INTEGER NOT NULL,
                    PRIMARY KEY (mailbox_id, ring_id),
                    FOREIGN KEY (mailbox_id) REFERENCES mailboxes(mailbox_id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS contact_codes (
                    lookup_id TEXT PRIMARY KEY,
                    payload TEXT NOT NULL,
                    iv TEXT NOT NULL,
                    expires_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_rooms_expires ON rooms(expires_at);
                CREATE INDEX IF NOT EXISTS idx_msgs_expires ON chat_messages(expires_at);
                CREATE INDEX IF NOT EXISTS idx_short_codes_expires ON short_codes(expires_at);
                CREATE INDEX IF NOT EXISTS idx_mailboxes_expires ON mailboxes(expires_at);
                CREATE INDEX IF NOT EXISTS idx_rings_expires ON rings(expires_at);
                CREATE INDEX IF NOT EXISTS idx_contact_codes_expires ON contact_codes(expires_at);
                """
            )
            existing_cols = {
                r["name"] for r in conn.execute("PRAGMA table_info(rooms)").fetchall()
            }
            for col in ("host_last_msg_hash", "guest_last_msg_hash", "short_code_lookup_id"):
                if col not in existing_cols:
                    conn.execute(f"ALTER TABLE rooms ADD COLUMN {col} TEXT")
            conn.commit()

    @staticmethod
    def _delete_room_rows(cur: sqlite3.Cursor, room_id: str) -> None:
        cur.execute("DELETE FROM short_codes WHERE room_id = ?", (room_id,))
        cur.execute("DELETE FROM chat_messages WHERE room_id = ?", (room_id,))
        cur.execute("DELETE FROM rooms WHERE id = ?", (room_id,))

    @staticmethod
    def _best_effort_wal_checkpoint(conn: sqlite3.Connection, mode: str = "TRUNCATE") -> None:
        # Never fail an already-committed purge if a concurrent reader holds the WAL.
        if mode not in ("PASSIVE", "TRUNCATE"):
            return
        try:
            conn.execute(f"PRAGMA wal_checkpoint({mode})")
        except sqlite3.OperationalError:
            pass

    @classmethod
    def _best_effort_delete_room(cls, conn: sqlite3.Connection, room_id: str) -> None:
        cur = conn.cursor()
        try:
            cur.execute("BEGIN IMMEDIATE")
            cls._delete_room_rows(cur, room_id)
            conn.commit()
        except sqlite3.OperationalError:
            conn.rollback()

    @staticmethod
    def _fetch_peer_messages(
        cur: sqlite3.Cursor,
        room_id: str,
        peer: str,
        after_seq: int,
    ) -> List[Dict[str, Any]]:
        msg_rows = cur.execute(
            """
            SELECT seq, ciphertext, iv
            FROM chat_messages
            WHERE room_id = ? AND sender = ? AND seq > ?
            ORDER BY seq ASC
            LIMIT ?
            """,
            (room_id, peer, after_seq, POLL_MESSAGE_BATCH_LIMIT),
        ).fetchall()
        messages: List[Dict[str, Any]] = []
        total_chars = 0
        for r in msg_rows:
            ct = r["ciphertext"]
            if messages and total_chars + len(ct) > POLL_MAX_BATCH_CHARS:
                break
            total_chars += len(ct)
            messages.append({"seq": int(r["seq"]), "ciphertext": ct, "iv": r["iv"]})
        return messages

    def create_room(
        self,
        room_id: str,
        host_pub_fp: str,
        ttl_seconds: int = 3600,
        passphrase_required: bool = False,
    ) -> Dict[str, Any]:
        now, expires_at, host_token, join_token = _new_room_material(ttl_seconds)

        with self._get_conn() as conn:
            conn.execute(
                """
                INSERT INTO rooms (
                    id, status, host_token_hash, guest_token_hash, join_token_hash,
                    host_pub_fp, guest_pub, passphrase_required,
                    host_seq, guest_seq, host_ack_seq, guest_ack_seq,
                    created_at, expires_at
                ) VALUES (?, 'waiting', ?, NULL, ?, ?, NULL, ?, 0, 0, 0, 0, ?, ?)
                """,
                (
                    room_id,
                    _hash_token(host_token),
                    _hash_token(join_token),
                    host_pub_fp,
                    1 if passphrase_required else 0,
                    now,
                    expires_at,
                ),
            )
            conn.commit()

        return _format_created_room(room_id, host_token, join_token, expires_at, now)

    def get_room_meta(self, room_id: str, join_token: str = "") -> Optional[Dict[str, Any]]:
        if not join_token:
            return None
        now = int(time.time())
        cand_hash = _hash_token(join_token)
        with self._get_conn() as conn:
            row = conn.execute(
                "SELECT id, status, join_token_hash, host_pub_fp, passphrase_required, expires_at FROM rooms WHERE id = ?",
                (room_id,),
            ).fetchone()
            if not row:
                return None
            if _is_expired(row["expires_at"], now):
                conn.rollback()
                self._best_effort_delete_room(conn, room_id)
                return None
            if not _is_waiting_join_token_valid(row, cand_hash):
                return None
            return _format_room_meta(row["id"], row, now)

    def join_room(
        self,
        room_id: str,
        join_token: str,
        guest_pub: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not join_token:
            return "forbidden", None
        cand_hash = _hash_token(join_token)
        guest_token = py_secrets.token_urlsafe(32)

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT status, join_token_hash, expires_at FROM rooms WHERE id = ?",
                    (room_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found", None
                if _is_expired(row["expires_at"], now):
                    self._delete_room_rows(cur, room_id)
                    conn.commit()
                    return "not_found", None
                if not _is_waiting_join_token_valid(row, cand_hash):
                    conn.rollback()
                    return "forbidden", None

                cur.execute("DELETE FROM short_codes WHERE room_id = ?", (room_id,))
                cur.execute(
                    """
                    UPDATE rooms
                    SET status = 'paired', guest_pub = ?, guest_token_hash = ?, join_token_hash = NULL,
                        short_code_lookup_id = NULL
                    WHERE id = ? AND status = 'waiting'
                    """,
                    (guest_pub, _hash_token(guest_token), room_id),
                )
                if cur.rowcount == 0:
                    conn.rollback()
                    return "forbidden", None
                conn.commit()
                return "ok", {
                    "guest_token": guest_token,
                    "expires_at": int(row["expires_at"]),
                    "server_time": now,
                }
            except Exception:
                conn.rollback()
                raise

    def send_message(
        self,
        room_id: str,
        auth_token: str,
        seq: int,
        ciphertext: str,
        iv: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        if len(ciphertext) > MAX_MESSAGE_CIPHERTEXT_CHARS:
            raise PayloadTooLargeError("Encrypted message exceeds maximum size.")
        msg_hash = _msg_digest(seq, iv, ciphertext)

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute("SELECT * FROM rooms WHERE id = ?", (room_id,)).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found", None
                expires_at = int(row["expires_at"])
                if _is_expired(expires_at, now):
                    self._delete_room_rows(cur, room_id)
                    conn.commit()
                    return "not_found", None

                role = _identify_role(row, auth_token)
                if not role:
                    conn.rollback()
                    return "forbidden", None
                if row["status"] != "paired":
                    conn.rollback()
                    return "conflict", None

                state = _role_state(role, row)
                stored_last_hash = row[state.last_hash_key] or ""
                early = _evaluate_send(state, seq, msg_hash, stored_last_hash, expires_at, now)
                if early is not None:
                    conn.rollback()
                    return early

                cur.execute(
                    """
                    INSERT INTO chat_messages (room_id, sender, seq, ciphertext, iv, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (room_id, role, seq, ciphertext, iv, expires_at),
                )
                cur.execute(
                    f"UPDATE rooms SET {state.seq_key} = ?, {state.last_hash_key} = ? WHERE id = ?",
                    (seq, msg_hash, room_id),
                )
                conn.commit()
                return "ok", {"seq": seq, "expires_at": expires_at, "server_time": now}
            except Exception:
                conn.rollback()
                raise

    def poll_room(
        self,
        room_id: str,
        auth_token: str,
        ack_seq: int = 0,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        now = int(time.time())

        with self._get_conn() as conn:
            cur = conn.cursor()
            # Fast read-only path when no new acks need deletion/persistence.
            row = cur.execute("SELECT * FROM rooms WHERE id = ?", (room_id,)).fetchone()
            if not row:
                return "not_found", None
            expires_at = int(row["expires_at"])
            if _is_expired(expires_at, now):
                conn.rollback()
                self._best_effort_delete_room(conn, room_id)
                return "not_found", None
            role = _identify_role(row, auth_token)
            if not role:
                return "forbidden", None

            state = _role_state(role, row)
            clamped_ack = _clamp_ack_seq(ack_seq, state.my_ack, state.peer_seq)
            if clamped_ack <= state.my_ack:
                messages = self._fetch_peer_messages(cur, room_id, state.peer, state.my_ack)
                conn.commit()
                return "ok", _format_poll_response(
                    row, role, state.peer_ack, state.my_ack, messages, expires_at, now
                )

            # Write path: release read snapshot and acquire BEGIN IMMEDIATE for atomic ack-and-burn.
            conn.rollback()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute("SELECT * FROM rooms WHERE id = ?", (room_id,)).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found", None
                expires_at = int(row["expires_at"])
                if _is_expired(expires_at, now):
                    self._delete_room_rows(cur, room_id)
                    conn.commit()
                    return "not_found", None

                role = _identify_role(row, auth_token)
                if not role:
                    conn.rollback()
                    return "forbidden", None

                state = _role_state(role, row)
                clamped_ack = _clamp_ack_seq(ack_seq, state.my_ack, state.peer_seq)
                if clamped_ack > state.my_ack:
                    cur.execute(
                        "DELETE FROM chat_messages WHERE room_id = ? AND sender = ? AND seq <= ?",
                        (room_id, state.peer, clamped_ack),
                    )
                    cur.execute(
                        f"UPDATE rooms SET {state.my_ack_key} = ? WHERE id = ?",
                        (clamped_ack, room_id),
                    )

                messages = self._fetch_peer_messages(cur, room_id, state.peer, clamped_ack)
                conn.commit()
                return "ok", _format_poll_response(
                    row, role, state.peer_ack, clamped_ack, messages, expires_at, now
                )
            except Exception:
                conn.rollback()
                raise

    def burn_room(self, room_id: str, auth_token: str) -> str:
        if not auth_token:
            return "forbidden"

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT host_token_hash, guest_token_hash, expires_at FROM rooms WHERE id = ?",
                    (room_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found"
                if _is_expired(row["expires_at"], now):
                    self._delete_room_rows(cur, room_id)
                    conn.commit()
                    self._best_effort_wal_checkpoint(conn, mode="TRUNCATE")
                    return "not_found"
                if not _identify_role(row, auth_token):
                    conn.rollback()
                    return "forbidden"

                self._delete_room_rows(cur, room_id)
                conn.commit()
                # WAL frames can retain pre-delete ciphertext pages even with secure_delete=ON.
                # Force a best-effort TRUNCATE checkpoint immediately after an explicit burn.
                self._best_effort_wal_checkpoint(conn, mode="TRUNCATE")
                return "ok"
            except Exception:
                conn.rollback()
                raise

    def set_short_code(
        self,
        room_id: str,
        auth_token: str,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            raise PayloadTooLargeError("Short code bundle exceeds maximum size.")
        bounded_ttl = max(30, min(int(ttl_seconds), SHORT_CODE_TTL_SECONDS))

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT status, host_token_hash, guest_token_hash, short_code_lookup_id, expires_at FROM rooms WHERE id = ?",
                    (room_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found", None
                room_expires = int(row["expires_at"])
                if _is_expired(room_expires, now):
                    self._delete_room_rows(cur, room_id)
                    conn.commit()
                    return "not_found", None
                if _identify_role(row, auth_token) != "host":
                    conn.rollback()
                    return "forbidden", None
                if row["status"] != "waiting":
                    conn.rollback()
                    return "conflict", None

                old_code = row["short_code_lookup_id"]
                if old_code:
                    cur.execute("DELETE FROM short_codes WHERE lookup_id = ?", (old_code,))
                existing = cur.execute(
                    "SELECT expires_at FROM short_codes WHERE lookup_id = ?",
                    (lookup_id,),
                ).fetchone()
                if existing:
                    if _is_expired(existing["expires_at"], now):
                        cur.execute("DELETE FROM short_codes WHERE lookup_id = ?", (lookup_id,))
                    else:
                        conn.rollback()
                        return "code_exists", None

                expires_at = min(room_expires, now + bounded_ttl)
                cur.execute(
                    """
                    INSERT INTO short_codes (lookup_id, room_id, payload, iv, expires_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    (lookup_id, room_id, payload, iv, expires_at),
                )
                cur.execute(
                    "UPDATE rooms SET short_code_lookup_id = ? WHERE id = ?",
                    (lookup_id, room_id),
                )
                conn.commit()
                return "ok", {"expires_at": expires_at, "server_time": now}
            except Exception:
                conn.rollback()
                raise

    def lookup_short_code(self, lookup_id: str) -> Optional[Dict[str, Any]]:
        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT lookup_id, room_id, payload, iv, expires_at FROM short_codes WHERE lookup_id = ?",
                    (lookup_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return None
                cur.execute("DELETE FROM short_codes WHERE lookup_id = ?", (lookup_id,))
                cur.execute(
                    "UPDATE rooms SET short_code_lookup_id = NULL WHERE id = ? AND short_code_lookup_id = ?",
                    (row["room_id"], lookup_id),
                )
                conn.commit()
                if _is_expired(row["expires_at"], now):
                    return None
                return {
                    "payload": row["payload"],
                    "iv": row["iv"],
                    "expires_at": int(row["expires_at"]),
                    "server_time": now,
                }
            except Exception:
                conn.rollback()
                raise

    def register_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        fcm_token: str = "",
        ttl_seconds: int = MAILBOX_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        bounded_ttl = max(300, min(int(ttl_seconds), MAILBOX_TTL_SECONDS))
        token_hash = _hash_token(auth_token)
        clean_fcm = (fcm_token or "").strip()

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            expires_at = now + bounded_ttl
            try:
                row = cur.execute(
                    "SELECT auth_token_hash, created_at, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if row and not _is_expired(row["expires_at"], now):
                    if not _verify_mailbox_token(row, auth_token):
                        conn.rollback()
                        return "forbidden", None
                    cur.execute(
                        """
                        UPDATE mailboxes
                        SET fcm_token = ?, updated_at = ?, expires_at = ?
                        WHERE mailbox_id = ?
                        """,
                        (clean_fcm, now, expires_at, mailbox_id),
                    )
                else:
                    if row:
                        cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                        cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                    cur.execute(
                        """
                        INSERT INTO mailboxes (mailbox_id, auth_token_hash, fcm_token, created_at, updated_at, expires_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        (mailbox_id, token_hash, clean_fcm, now, now, expires_at),
                    )
                conn.commit()
                return "ok", {"mailbox_id": mailbox_id, "expires_at": expires_at, "server_time": now}
            except Exception:
                conn.rollback()
                raise

    def rotate_mailbox_token(
        self,
        mailbox_id: str,
        old_auth_token: str,
        new_auth_token: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not old_auth_token or not new_auth_token:
            return "forbidden", None
        new_hash = _hash_token(new_auth_token)
        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT auth_token_hash, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return "not_found", None
                if _is_expired(row["expires_at"], now):
                    cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                    cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                    conn.commit()
                    return "not_found", None
                if not _verify_mailbox_token(row, old_auth_token):
                    conn.rollback()
                    return "forbidden", None
                new_exp = now + MAILBOX_TTL_SECONDS
                cur.execute(
                    "UPDATE mailboxes SET auth_token_hash = ?, updated_at = ?, expires_at = ? WHERE mailbox_id = ?",
                    (new_hash, now, new_exp, mailbox_id),
                )
                conn.commit()
                return "ok", {"mailbox_id": mailbox_id, "expires_at": new_exp, "server_time": now}
            except Exception:
                conn.rollback()
                raise

    def send_ring(
        self,
        mailbox_id: str,
        ring_id: str,
        ephem_pub: str,
        ciphertext: str,
        iv: str,
        ttl_seconds: int = RING_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if len(ciphertext) > MAX_RING_CIPHERTEXT_CHARS:
            raise PayloadTooLargeError("Ring payload exceeds maximum size.")
        bounded_ttl = max(30, min(int(ttl_seconds), RING_TTL_SECONDS))

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            ring_exp = now + bounded_ttl
            try:
                mb = cur.execute(
                    "SELECT fcm_token, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if not mb:
                    conn.rollback()
                    return "not_found", None
                if _is_expired(mb["expires_at"], now):
                    cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                    cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                    conn.commit()
                    return "not_found", None

                cur.execute(
                    "DELETE FROM rings WHERE mailbox_id = ? AND expires_at <= ?",
                    (mailbox_id, now),
                )
                existing = cur.execute(
                    "SELECT ephem_pub, ciphertext, iv, expires_at FROM rings WHERE mailbox_id = ? AND ring_id = ?",
                    (mailbox_id, ring_id),
                ).fetchone()
                if existing:
                    if (
                        existing["ephem_pub"] == ephem_pub
                        and existing["ciphertext"] == ciphertext
                        and existing["iv"] == iv
                    ):
                        conn.commit()
                        return "ok", {
                            "ring_id": ring_id,
                            "expires_at": int(existing["expires_at"]),
                            "server_time": now,
                            "idempotent": True,
                            "_fcm_token": mb["fcm_token"] or "",
                        }
                    conn.rollback()
                    return "conflict", None

                count_row = cur.execute(
                    "SELECT COUNT(*) AS cnt FROM rings WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if int(count_row["cnt"]) >= MAX_PENDING_RINGS_PER_MAILBOX:
                    conn.commit()
                    return "queue_full", None

                ring_exp = min(ring_exp, int(mb["expires_at"]))
                cur.execute(
                    """
                    INSERT INTO rings (mailbox_id, ring_id, ephem_pub, ciphertext, iv, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (mailbox_id, ring_id, ephem_pub, ciphertext, iv, ring_exp),
                )
                conn.commit()
                return "ok", {
                    "ring_id": ring_id,
                    "expires_at": ring_exp,
                    "server_time": now,
                    "_fcm_token": mb["fcm_token"] or "",
                }
            except Exception:
                conn.rollback()
                raise

    def clear_mailbox_fcm_token(self, mailbox_id: str, stale_token: str) -> None:
        if not stale_token:
            return
        with self._get_conn() as conn:
            cur = conn.cursor()
            try:
                cur.execute("BEGIN IMMEDIATE")
                cur.execute(
                    "UPDATE mailboxes SET fcm_token = '' WHERE mailbox_id = ? AND fcm_token = ?",
                    (mailbox_id, stale_token),
                )
                conn.commit()
            except sqlite3.OperationalError:
                conn.rollback()

    def poll_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        ack_ring_ids: Optional[List[str]] = None,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        now = int(time.time())
        clean_acks = list(dict.fromkeys(r for r in (ack_ring_ids or []) if r))[:MAX_ACK_RING_IDS]

        with self._get_conn() as conn:
            cur = conn.cursor()
            # Fast read-only path when no acks, expired rings, or TTL refresh writes are needed.
            if not clean_acks:
                mb = cur.execute(
                    "SELECT auth_token_hash, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if not mb:
                    return "not_found", None
                expires_at = int(mb["expires_at"])
                if not _is_expired(expires_at, now):
                    if not _verify_mailbox_token(mb, auth_token):
                        return "forbidden", None
                    needs_refresh = expires_at - now < (MAILBOX_TTL_SECONDS - MAILBOX_REFRESH_THRESHOLD_SECONDS)
                    has_expired = cur.execute(
                        "SELECT 1 FROM rings WHERE mailbox_id = ? AND expires_at <= ? LIMIT 1",
                        (mailbox_id, now),
                    ).fetchone()
                    if not needs_refresh and not has_expired:
                        rows = cur.execute(
                            """
                            SELECT ring_id, ephem_pub, ciphertext, iv, expires_at
                            FROM rings
                            WHERE mailbox_id = ?
                            ORDER BY expires_at ASC
                            LIMIT ?
                            """,
                            (mailbox_id, MAX_PENDING_RINGS_PER_MAILBOX),
                        ).fetchall()
                        conn.commit()
                        return "ok", {
                            "rings": [_format_ring_entry(r) for r in rows],
                            "server_time": now,
                        }
                conn.rollback()

            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                mb = cur.execute(
                    "SELECT auth_token_hash, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if not mb:
                    conn.rollback()
                    return "not_found", None
                expires_at = int(mb["expires_at"])
                if _is_expired(expires_at, now):
                    cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                    cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                    conn.commit()
                    return "not_found", None
                if not _verify_mailbox_token(mb, auth_token):
                    conn.rollback()
                    return "forbidden", None

                cur.execute(
                    "DELETE FROM rings WHERE mailbox_id = ? AND expires_at <= ?",
                    (mailbox_id, now),
                )
                if clean_acks:
                    placeholders = ",".join("?" for _ in clean_acks)
                    cur.execute(
                        f"DELETE FROM rings WHERE mailbox_id = ? AND ring_id IN ({placeholders})",
                        (mailbox_id, *clean_acks),
                    )
                if expires_at - now < (MAILBOX_TTL_SECONDS - MAILBOX_REFRESH_THRESHOLD_SECONDS):
                    new_exp = now + MAILBOX_TTL_SECONDS
                    cur.execute(
                        "UPDATE mailboxes SET updated_at = ?, expires_at = ? WHERE mailbox_id = ?",
                        (now, new_exp, mailbox_id),
                    )
                rows = cur.execute(
                    """
                    SELECT ring_id, ephem_pub, ciphertext, iv, expires_at
                    FROM rings
                    WHERE mailbox_id = ?
                    ORDER BY expires_at ASC
                    LIMIT ?
                    """,
                    (mailbox_id, MAX_PENDING_RINGS_PER_MAILBOX),
                ).fetchall()
                conn.commit()
                return "ok", {
                    "rings": [_format_ring_entry(r) for r in rows],
                    "server_time": now,
                }
            except Exception:
                conn.rollback()
                raise

    def delete_mailbox(self, mailbox_id: str, auth_token: str) -> str:
        if not auth_token:
            return "forbidden"
        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                mb = cur.execute(
                    "SELECT auth_token_hash, expires_at FROM mailboxes WHERE mailbox_id = ?",
                    (mailbox_id,),
                ).fetchone()
                if not mb:
                    conn.rollback()
                    return "not_found"
                if _is_expired(mb["expires_at"], now):
                    cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                    cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                    conn.commit()
                    return "not_found"
                if not _verify_mailbox_token(mb, auth_token):
                    conn.rollback()
                    return "forbidden"
                cur.execute("DELETE FROM rings WHERE mailbox_id = ?", (mailbox_id,))
                cur.execute("DELETE FROM mailboxes WHERE mailbox_id = ?", (mailbox_id,))
                conn.commit()
                return "ok"
            except Exception:
                conn.rollback()
                raise

    def set_contact_code(
        self,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            raise PayloadTooLargeError("Contact code bundle exceeds maximum size.")
        bounded_ttl = max(30, min(int(ttl_seconds), SHORT_CODE_TTL_SECONDS))

        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            expires_at = now + bounded_ttl
            try:
                existing = cur.execute(
                    "SELECT expires_at FROM contact_codes WHERE lookup_id = ?",
                    (lookup_id,),
                ).fetchone()
                if existing:
                    if _is_expired(existing["expires_at"], now):
                        cur.execute("DELETE FROM contact_codes WHERE lookup_id = ?", (lookup_id,))
                    else:
                        conn.rollback()
                        return "code_exists", None
                cur.execute(
                    """
                    INSERT INTO contact_codes (lookup_id, payload, iv, expires_at)
                    VALUES (?, ?, ?, ?)
                    """,
                    (lookup_id, payload, iv, expires_at),
                )
                conn.commit()
                return "ok", {"expires_at": expires_at, "server_time": now}
            except Exception:
                conn.rollback()
                raise

    def lookup_contact_code(self, lookup_id: str) -> Optional[Dict[str, Any]]:
        with self._get_conn() as conn:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                row = cur.execute(
                    "SELECT payload, iv, expires_at FROM contact_codes WHERE lookup_id = ?",
                    (lookup_id,),
                ).fetchone()
                if not row:
                    conn.rollback()
                    return None
                cur.execute("DELETE FROM contact_codes WHERE lookup_id = ?", (lookup_id,))
                conn.commit()
                if _is_expired(row["expires_at"], now):
                    return None
                return {
                    "payload": row["payload"],
                    "iv": row["iv"],
                    "expires_at": int(row["expires_at"]),
                    "server_time": now,
                }
            except Exception:
                conn.rollback()
                raise

    def _purge_table_batched(self, conn: sqlite3.Connection, table_sql: str, pk_expr: str) -> int:
        deleted_total = 0
        while True:
            cur = conn.cursor()
            cur.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            try:
                cur.execute(
                    f"DELETE FROM {table_sql} WHERE {pk_expr} IN "
                    f"(SELECT {pk_expr} FROM {table_sql} WHERE expires_at <= ? LIMIT ?)",
                    (now, SQLITE_PURGE_BATCH_LIMIT),
                )
                count = max(0, cur.rowcount or 0)
                conn.commit()
                deleted_total += count
                if count < SQLITE_PURGE_BATCH_LIMIT:
                    break
            except Exception:
                conn.rollback()
                raise
        return deleted_total

    def purge_expired(self) -> int:
        total = 0
        with self._get_conn() as conn:
            total += self._purge_table_batched(conn, "short_codes", "lookup_id")
            total += self._purge_table_batched(conn, "contact_codes", "lookup_id")
            total += self._purge_table_batched(conn, "chat_messages", "rowid")
            total += self._purge_table_batched(conn, "rooms", "id")
            total += self._purge_table_batched(conn, "rings", "rowid")
            total += self._purge_table_batched(conn, "mailboxes", "mailbox_id")
            self._best_effort_wal_checkpoint(conn, mode="PASSIVE")
            if total > 0:
                self._best_effort_wal_checkpoint(conn, mode="TRUNCATE")
        return total

    def check_health(self) -> bool:
        try:
            with self._get_conn() as conn:
                conn.execute("SELECT 1").fetchone()
            return True
        except Exception:
            return False


class FirestoreRoomDB:
    """
    Google Cloud Firestore REST backend for Tunnel.
    Uses pooled keep-alive HTTPS connections, shared metadata token cache, monotonic
    request deadlines, bounded response reads, optimistic updateTime preconditions,
    and deterministic message doc IDs ({room_id}_{sender}_{seq}).
    """

    backend_name = "firestore"
    _METADATA_BASE = "http://metadata.google.internal/computeMetadata/v1"
    _msg_digest = staticmethod(_msg_digest)
    _identify_role = staticmethod(_identify_role)

    def __init__(
        self,
        project_id: Optional[str] = None,
        rooms_collection: str = "tunnel_rooms",
        messages_collection: str = "tunnel_messages",
        short_codes_collection: str = "tunnel_short_codes",
        contact_codes_collection: str = "tunnel_contact_codes",
        mailboxes_collection: str = "tunnel_mailboxes",
        rings_collection: str = "tunnel_rings",
        database: str = "(default)",
        emulator_host: Optional[str] = None,
        token_cache: Optional[GcpMetadataTokenCache] = None,
    ):
        self.emulator_host = (emulator_host or os.environ.get("FIRESTORE_EMULATOR_HOST", "")).strip()
        self.project_id = (
            project_id
            or os.environ.get("FIRESTORE_PROJECT")
            or os.environ.get("GOOGLE_CLOUD_PROJECT")
            or os.environ.get("GCP_PROJECT")
            or self._fetch_metadata("/project/project-id")
        )
        if not self.project_id:
            raise RuntimeError("FIRESTORE_PROJECT or Cloud Run metadata project-id is required for Firestore backend.")
        self.rooms_collection = _validate_tunnel_collection_name(rooms_collection, "rooms_collection")
        self.messages_collection = _validate_tunnel_collection_name(messages_collection, "messages_collection")
        self.short_codes_collection = _validate_tunnel_collection_name(short_codes_collection, "short_codes_collection")
        self.contact_codes_collection = _validate_tunnel_collection_name(contact_codes_collection, "contact_codes_collection")
        self.mailboxes_collection = _validate_tunnel_collection_name(mailboxes_collection, "mailboxes_collection")
        self.rings_collection = _validate_tunnel_collection_name(rings_collection, "rings_collection")
        self.database = database
        self._token_cache = token_cache if token_cache is not None else SHARED_GCP_TOKEN_CACHE
        self._http_pool = HttpsJsonPool(max_per_host=16)
        self._req_local = threading.local()

    def close(self) -> None:
        self._http_pool.close_all()

    @contextlib.contextmanager
    def _deadline_scope(self, seconds: float = REQUEST_DEADLINE_SECONDS):
        prev = getattr(self._req_local, "deadline", None)
        next_deadline = time.monotonic() + max(0.2, seconds)
        if prev is not None:
            next_deadline = min(prev, next_deadline)
        self._req_local.deadline = next_deadline
        try:
            yield next_deadline
        finally:
            self._req_local.deadline = prev

    def _current_deadline(self) -> Optional[float]:
        return getattr(self._req_local, "deadline", None)

    def _remaining_timeout(self, cap: float = 5.0) -> float:
        deadline = self._current_deadline()
        if deadline is None:
            return cap
        rem = deadline - time.monotonic()
        if rem <= 0.1:
            raise TimeoutError("Request deadline exceeded.")
        return min(cap, rem)

    def _sleep_within_deadline(self, duration: float) -> None:
        deadline = self._current_deadline()
        if deadline is None:
            time.sleep(duration)
            return
        rem = deadline - time.monotonic()
        if rem <= 0.15:
            raise TimeoutError("Request deadline exceeded.")
        time.sleep(min(duration, max(0.01, rem - 0.1)))

    @property
    def _api_origin(self) -> str:
        if self.emulator_host:
            host = self.emulator_host
            if not host.startswith(("http://", "https://")):
                host = f"http://{host}"
            return host.rstrip("/")
        return "https://firestore.googleapis.com"

    @property
    def _db_root(self) -> str:
        proj = url_quote(self.project_id, safe="")
        db_name = url_quote(self.database, safe="()")
        return f"projects/{proj}/databases/{db_name}/documents"

    def _room_doc_name(self, room_id: str) -> str:
        col = url_quote(self.rooms_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(room_id, safe='')}"

    def _msg_doc_name(self, room_id: str, sender: str, seq: int) -> str:
        col = url_quote(self.messages_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(room_id, safe='')}_{sender}_{seq}"

    def _short_code_doc_name(self, lookup_id: str) -> str:
        col = url_quote(self.short_codes_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(lookup_id, safe='')}"

    def _contact_code_doc_name(self, lookup_id: str) -> str:
        col = url_quote(self.contact_codes_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(lookup_id, safe='')}"

    def _mailbox_doc_name(self, mailbox_id: str) -> str:
        col = url_quote(self.mailboxes_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(mailbox_id, safe='')}"

    def _ring_doc_name(self, mailbox_id: str, ring_id: str) -> str:
        col = url_quote(self.rings_collection, safe="")
        return f"{self._db_root}/{col}/{url_quote(mailbox_id, safe='')}_{url_quote(ring_id, safe='')}"

    def _fetch_metadata(self, path: str) -> Optional[str]:
        if self.emulator_host:
            return None
        try:
            req = urllib_request.Request(
                f"{self._METADATA_BASE}{path}",
                headers={"Metadata-Flavor": "Google"},
            )
            with urllib_request.urlopen(req, timeout=2.0) as resp:
                return resp.read(256).decode("utf-8").strip()
        except Exception:
            return None

    def _get_access_token(
        self,
        force_refresh: bool = False,
        failed_token: Optional[str] = None,
        timeout: float = 2.0,
    ) -> Optional[str]:
        if self.emulator_host:
            return "owner"
        env_token = os.environ.get("FIRESTORE_ACCESS_TOKEN") or os.environ.get("GOOGLE_OAUTH_ACCESS_TOKEN")
        if env_token:
            return env_token.strip()
        return self._token_cache.get_token(
            force_refresh=force_refresh,
            failed_token=failed_token,
            timeout=timeout,
        )

    def _invalidate_cached_token(self, failed_token: Optional[str] = None) -> None:
        self._token_cache.invalidate(failed_token)

    @staticmethod
    def _extract_firestore_error_status_bytes(raw: bytes) -> Optional[str]:
        try:
            data = json.loads(raw[:2048].decode("utf-8", errors="ignore"))
            status = data.get("error", {}).get("status")
            if isinstance(status, str) and status in _CAS_400_STATUSES:
                return status
        except Exception:
            return None
        return None

    @staticmethod
    def _extract_firestore_error_status(err: urllib_error.HTTPError) -> Optional[str]:
        """Extract only allowlisted Firestore error.status enum before closing the error body."""
        if err.code != 400 or err.fp is None:
            return None
        try:
            return FirestoreRoomDB._extract_firestore_error_status_bytes(err.read(2048))
        except Exception:
            return None

    def _request_json(
        self,
        method: str,
        url: str,
        payload: Optional[Dict[str, Any]] = None,
        idempotent: bool = False,
    ) -> Any:
        body_bytes = json.dumps(payload).encode("utf-8") if payload is not None else None
        can_retry = idempotent or method == "GET"
        max_attempts = 3 if can_retry else 2
        auth_refreshed = False
        failed_token: Optional[str] = None
        use_pool = (
            not self.emulator_host
            and url.startswith("https://")
            and urllib_request.urlopen is _ORIG_URLOPEN
        )

        for attempt in range(max_attempts):
            req_timeout = self._remaining_timeout(cap=5.0)
            headers = {"Accept": "application/json"}
            token = self._get_access_token(
                force_refresh=auth_refreshed,
                failed_token=failed_token,
                timeout=min(2.0, req_timeout),
            )
            auth_refreshed = False
            failed_token = None
            if not token and not self.emulator_host:
                raise urllib_error.URLError("Firestore access token unavailable")
            if token:
                headers["Authorization"] = f"Bearer {token}"
            if body_bytes is not None:
                headers["Content-Type"] = "application/json; charset=utf-8"

            req_timeout = self._remaining_timeout(cap=5.0)
            try:
                if use_pool:
                    code, raw_bytes = self._http_pool.request_json(
                        method,
                        url,
                        headers=headers,
                        body_bytes=body_bytes,
                        timeout=req_timeout,
                        max_bytes=MAX_FIRESTORE_RESPONSE_BYTES,
                        idempotent=can_retry,
                    )
                    if code >= 400:
                        fs_status = (
                            self._extract_firestore_error_status_bytes(raw_bytes)
                            if code == 400
                            else None
                        )
                        if code == 401 and attempt < max_attempts - 1 and not self.emulator_host:
                            self._invalidate_cached_token(token)
                            auth_refreshed = True
                            failed_token = token
                            continue
                        if can_retry and code in _RETRYABLE_HTTP_CODES and attempt < max_attempts - 1:
                            self._sleep_within_deadline(random.uniform(0.04, 0.12) * (attempt + 1))
                            continue
                        err = urllib_error.HTTPError(url, code, f"HTTP {code}", {}, None)
                        if code == 400:
                            setattr(err, "_firestore_error_status", fs_status)
                        raise err
                else:
                    req = urllib_request.Request(url, data=body_bytes, headers=headers, method=method)
                    with urllib_request.urlopen(req, timeout=req_timeout) as resp:
                        raw_bytes = _read_bounded_resp(resp, MAX_FIRESTORE_RESPONSE_BYTES)
                raw = raw_bytes.decode("utf-8")
                del raw_bytes
                try:
                    return json.loads(raw) if raw else {}
                except ValueError as exc:
                    raise urllib_error.URLError("Malformed JSON response from Firestore") from exc
            except ResponseTooLargeError as exc:
                raise PayloadTooLargeError(str(exc)) from exc
            except urllib_error.HTTPError as e:
                code = e.code
                if code == 400 and not hasattr(e, "_firestore_error_status"):
                    setattr(e, "_firestore_error_status", self._extract_firestore_error_status(e))
                e.close()
                if code == 401 and attempt < max_attempts - 1 and not self.emulator_host:
                    self._invalidate_cached_token(token)
                    auth_refreshed = True
                    failed_token = token
                    continue
                if can_retry and code in _RETRYABLE_HTTP_CODES and attempt < max_attempts - 1:
                    self._sleep_within_deadline(random.uniform(0.04, 0.12) * (attempt + 1))
                    continue
                raise
            except _TRANSIENT_IO_ERRORS:
                if can_retry and attempt < max_attempts - 1:
                    self._sleep_within_deadline(random.uniform(0.04, 0.12) * (attempt + 1))
                    continue
                raise

    @staticmethod
    def _encode_fields(values: Dict[str, Any]) -> Dict[str, Any]:
        fields: Dict[str, Any] = {}
        for key, val in values.items():
            if val is None:
                fields[key] = {"nullValue": None}
            elif isinstance(val, _FirestoreTimestamp):
                fields[key] = {"timestampValue": val.iso}
            elif isinstance(val, bool):
                fields[key] = {"booleanValue": val}
            elif isinstance(val, int):
                fields[key] = {"integerValue": str(val)}
            else:
                fields[key] = {"stringValue": str(val)}
        return fields

    @staticmethod
    def _decode_fields(fields: Dict[str, Any]) -> Dict[str, Any]:
        out: Dict[str, Any] = {}
        for key, typed in fields.items():
            if "stringValue" in typed:
                out[key] = typed["stringValue"]
            elif "integerValue" in typed:
                out[key] = int(typed["integerValue"])
            elif "booleanValue" in typed:
                out[key] = bool(typed["booleanValue"])
            elif "timestampValue" in typed:
                out[key] = typed["timestampValue"]
            else:
                out[key] = None
        return out

    def _get_doc_by_name(self, doc_name: str) -> Optional[Dict[str, Any]]:
        url = f"{self._api_origin}/v1/{doc_name}"
        try:
            return self._request_json("GET", url, idempotent=True)
        except urllib_error.HTTPError as e:
            code = e.code
            e.close()
            if code == 404:
                return None
            raise

    def _get_active_room_doc(self, room_id: str, now: int) -> Optional[Tuple[Dict[str, Any], Dict[str, Any], int]]:
        doc = self._get_doc_by_name(self._room_doc_name(room_id))
        if not doc:
            return None
        data = self._decode_fields(doc.get("fields", {}))
        expires_at = int(data.get("expires_at", 0))
        if _is_expired(expires_at, now):
            self._delete_room_and_messages(room_id, data)
            return None
        return doc, data, expires_at

    def _commit_writes(self, writes: List[Dict[str, Any]]) -> Any:
        url = f"{self._api_origin}/v1/{self._db_root}:commit"
        return self._request_json("POST", url, {"writes": writes})

    def _commit_writes_chunked(self, writes: List[Dict[str, Any]]) -> None:
        for i in range(0, len(writes), MAX_FIRESTORE_COMMIT_WRITES):
            self._commit_writes(writes[i : i + MAX_FIRESTORE_COMMIT_WRITES])

    def _handle_cas_error(
        self,
        err: urllib_error.HTTPError,
        attempt: int,
        max_attempts: int,
        conflict_message: str,
    ) -> str:
        code = err.code
        fs_status = getattr(err, "_firestore_error_status", None)
        if code == 400 and not hasattr(err, "_firestore_error_status"):
            fs_status = FirestoreRoomDB._extract_firestore_error_status(err)
        err.close()
        if code == 404:
            return "not_found"
        is_cas = code in _CAS_CONFLICT_CODES or (code == 400 and fs_status in _CAS_400_STATUSES)
        if is_cas:
            if attempt < max_attempts - 1:
                self._sleep_within_deadline(random.uniform(0.01, 0.05) * (attempt + 1))
                return "retry"
            raise ConcurrencyConflictError(conflict_message) from err
        raise err

    def _batch_get_docs(self, doc_names: List[str]) -> Dict[str, Dict[str, Any]]:
        if not doc_names:
            return {}
        url = f"{self._api_origin}/v1/{self._db_root}:batchGet"
        resp = self._request_json("POST", url, {"documents": doc_names}, idempotent=True)
        found: Dict[str, Dict[str, Any]] = {}
        if isinstance(resp, list):
            for entry in resp:
                doc = entry.get("found")
                if doc and doc.get("name"):
                    found[doc["name"]] = doc
        return found

    def _delete_room_and_messages(
        self,
        room_id: str,
        data: Dict[str, Any],
        update_time: Optional[str] = None,
        raise_on_error: bool = False,
    ) -> None:
        # Delete message docs BEFORE deleting the room doc so partial chunk failure leaves room retryable.
        writes: List[Dict[str, Any]] = []
        for sender, ack_key, seq_key in (
            ("host", "guest_ack_seq", "host_seq"),
            ("guest", "host_ack_seq", "guest_seq"),
        ):
            start_seq = max(1, int(data.get(ack_key, 0)) + 1)
            end_seq = int(data.get(seq_key, 0))
            for s in range(start_seq, end_seq + 1):
                writes.append({"delete": self._msg_doc_name(room_id, sender, s)})

        short_code_id = data.get("short_code_lookup_id")
        if short_code_id:
            writes.append({"delete": self._short_code_doc_name(str(short_code_id))})

        room_delete: Dict[str, Any] = {"delete": self._room_doc_name(room_id)}
        if update_time:
            room_delete["currentDocument"] = {"updateTime": update_time}
        writes.append(room_delete)

        try:
            self._commit_writes_chunked(writes)
        except Exception:
            if raise_on_error:
                raise

    def _best_effort_delete_expired_mailbox(
        self,
        mailbox_id: str,
        doc: Dict[str, Any],
        data: Dict[str, Any],
        now: int,
    ) -> None:
        try:
            active_meta, expired_ids = _parse_pending_rings_meta(data.get("pending_rings_meta"), now)
            all_ids = list(dict.fromkeys([*(e["id"] for e in active_meta), *expired_ids]))
            writes: List[Dict[str, Any]] = [
                {"delete": self._ring_doc_name(mailbox_id, rid)} for rid in all_ids
            ]
            mb_delete: Dict[str, Any] = {"delete": self._mailbox_doc_name(mailbox_id)}
            if doc.get("updateTime"):
                mb_delete["currentDocument"] = {"updateTime": doc["updateTime"]}
            writes.append(mb_delete)
            with self._deadline_scope(2.0):
                self._commit_writes_chunked(writes)
        except Exception:
            pass

    def create_room(
        self,
        room_id: str,
        host_pub_fp: str,
        ttl_seconds: int = 3600,
        passphrase_required: bool = False,
    ) -> Dict[str, Any]:
        now, expires_at, host_token, join_token = _new_room_material(ttl_seconds)

        fields = self._encode_fields(
            {
                "id": room_id,
                "status": "waiting",
                "host_token_hash": _hash_token(host_token),
                "guest_token_hash": None,
                "join_token_hash": _hash_token(join_token),
                "host_pub_fp": host_pub_fp,
                "guest_pub": None,
                "passphrase_required": bool(passphrase_required),
                "host_seq": 0,
                "guest_seq": 0,
                "host_ack_seq": 0,
                "guest_ack_seq": 0,
                "host_last_msg_hash": None,
                "guest_last_msg_hash": None,
                "short_code_lookup_id": None,
                "created_at": now,
                "expires_at": expires_at,
                "expires_at_ts": _FirestoreTimestamp(expires_at),
            }
        )
        with self._deadline_scope():
            self._commit_writes(
                [
                    {
                        "update": {"name": self._room_doc_name(room_id), "fields": fields},
                        "currentDocument": {"exists": False},
                    }
                ]
            )
        return _format_created_room(room_id, host_token, join_token, expires_at, now)

    def get_room_meta(self, room_id: str, join_token: str = "") -> Optional[Dict[str, Any]]:
        if not join_token:
            return None
        now = int(time.time())
        cand_hash = _hash_token(join_token)
        with self._deadline_scope():
            active = self._get_active_room_doc(room_id, now)
        if not active:
            return None
        _doc, data, _expires_at = active
        if not _is_waiting_join_token_valid(data, cand_hash):
            return None
        return _format_room_meta(room_id, data, now)

    def join_room(
        self,
        room_id: str,
        join_token: str,
        guest_pub: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not join_token:
            return "forbidden", None
        cand_hash = _hash_token(join_token)
        guest_token = py_secrets.token_urlsafe(32)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while joining room."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                active = self._get_active_room_doc(room_id, now)
                if not active:
                    return "not_found", None
                doc, data, expires_at = active
                if not _is_waiting_join_token_valid(data, cand_hash):
                    return "forbidden", None

                update_fields = self._encode_fields(
                    {
                        "status": "paired",
                        "guest_pub": guest_pub,
                        "guest_token_hash": _hash_token(guest_token),
                        "join_token_hash": None,
                        "short_code_lookup_id": None,
                    }
                )
                join_writes: List[Dict[str, Any]] = []
                old_short_code = data.get("short_code_lookup_id")
                if old_short_code:
                    join_writes.append({"delete": self._short_code_doc_name(str(old_short_code))})
                join_writes.append(
                    {
                        "update": {"name": doc["name"], "fields": update_fields},
                        "updateMask": {
                            "fieldPaths": [
                                "status",
                                "guest_pub",
                                "guest_token_hash",
                                "join_token_hash",
                                "short_code_lookup_id",
                            ]
                        },
                        "currentDocument": {"updateTime": doc["updateTime"]},
                    }
                )
                try:
                    self._commit_writes(join_writes)
                    return "ok", {
                        "guest_token": guest_token,
                        "expires_at": expires_at,
                        "server_time": now,
                    }
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found", None
        raise ConcurrencyConflictError(conflict_msg)

    def send_message(
        self,
        room_id: str,
        auth_token: str,
        seq: int,
        ciphertext: str,
        iv: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        if len(ciphertext) > MAX_MESSAGE_CIPHERTEXT_CHARS:
            raise PayloadTooLargeError("Encrypted message exceeds maximum size.")
        msg_hash = _msg_digest(seq, iv, ciphertext)
        max_attempts = 5
        conflict_msg = "Concurrent conflict while sending chat message."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                active = self._get_active_room_doc(room_id, now)
                if not active:
                    return "not_found", None
                doc, data, expires_at = active

                role = _identify_role(data, auth_token)
                if not role:
                    return "forbidden", None
                if data.get("status") != "paired":
                    return "conflict", None

                state = _role_state(role, data)
                stored_last_hash = data.get(state.last_hash_key) or ""
                early = _evaluate_send(state, seq, msg_hash, stored_last_hash, expires_at, now)
                if early is not None:
                    return early

                msg_fields = self._encode_fields(
                    {
                        "room_id": room_id,
                        "sender": role,
                        "seq": seq,
                        "ciphertext": ciphertext,
                        "iv": iv,
                        "expires_at": expires_at,
                        "expires_at_ts": _FirestoreTimestamp(expires_at),
                    }
                )
                room_update = self._encode_fields({state.seq_key: seq, state.last_hash_key: msg_hash})
                try:
                    self._commit_writes(
                        [
                            {
                                "update": {
                                    "name": self._msg_doc_name(room_id, role, seq),
                                    "fields": msg_fields,
                                },
                                "currentDocument": {"exists": False},
                            },
                            {
                                "update": {"name": doc["name"], "fields": room_update},
                                "updateMask": {"fieldPaths": [state.seq_key, state.last_hash_key]},
                                "currentDocument": {"updateTime": doc["updateTime"]},
                            },
                        ]
                    )
                    return "ok", {"seq": seq, "expires_at": expires_at, "server_time": now}
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found", None
        raise ConcurrencyConflictError(conflict_msg)

    def poll_room(
        self,
        room_id: str,
        auth_token: str,
        ack_seq: int = 0,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        max_attempts = 4
        conflict_msg = "Concurrent conflict while polling room."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                active = self._get_active_room_doc(room_id, now)
                if not active:
                    return "not_found", None
                doc, data, expires_at = active

                role = _identify_role(data, auth_token)
                if not role:
                    return "forbidden", None

                state = _role_state(role, data)
                clamped_ack = _clamp_ack_seq(ack_seq, state.my_ack, state.peer_seq)
                if clamped_ack > state.my_ack:
                    # Cap per-commit ack batch so deletes + my_ack_key update stay atomic with updateTime.
                    clamped_ack = min(clamped_ack, state.my_ack + MAX_FIRESTORE_COMMIT_WRITES - 1)
                    # Delete acked messages BEFORE updating my_ack_key on the room doc.
                    writes: List[Dict[str, Any]] = [
                        {"delete": self._msg_doc_name(room_id, state.peer, s)}
                        for s in range(state.my_ack + 1, clamped_ack + 1)
                    ]
                    writes.append(
                        {
                            "update": {
                                "name": doc["name"],
                                "fields": self._encode_fields({state.my_ack_key: clamped_ack}),
                            },
                            "updateMask": {"fieldPaths": [state.my_ack_key]},
                            "currentDocument": {"updateTime": doc["updateTime"]},
                        }
                    )
                    try:
                        self._commit_writes(writes)
                    except urllib_error.HTTPError as e:
                        if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                            return "not_found", None
                        continue

                messages: List[Dict[str, Any]] = []
                if state.peer_seq > clamped_ack:
                    fetch_end = min(state.peer_seq, clamped_ack + POLL_MESSAGE_BATCH_LIMIT)
                    doc_names = [
                        self._msg_doc_name(room_id, state.peer, s)
                        for s in range(clamped_ack + 1, fetch_end + 1)
                    ]
                    fetched = self._batch_get_docs(doc_names)
                    total_chars = 0
                    for s, name in zip(range(clamped_ack + 1, fetch_end + 1), doc_names):
                        m_doc = fetched.get(name)
                        if not m_doc:
                            # Stop at first missing message to avoid returning sequence gaps under concurrent ack.
                            break
                        m = self._decode_fields(m_doc.get("fields", {}))
                        ct = m.get("ciphertext", "")
                        if messages and total_chars + len(ct) > POLL_MAX_BATCH_CHARS:
                            break
                        total_chars += len(ct)
                        messages.append(
                            {
                                "seq": int(m.get("seq", s)),
                                "ciphertext": ct,
                                "iv": m.get("iv", ""),
                            }
                        )
                    del fetched

                return "ok", _format_poll_response(
                    data, role, state.peer_ack, clamped_ack, messages, expires_at, now
                )

        raise ConcurrencyConflictError(conflict_msg)

    def burn_room(self, room_id: str, auth_token: str) -> str:
        if not auth_token:
            return "forbidden"
        max_attempts = 4
        conflict_msg = "Concurrent conflict while burning room."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                active = self._get_active_room_doc(room_id, now)
                if not active:
                    return "not_found"
                doc, data, _expires_at = active
                if not _identify_role(data, auth_token):
                    return "forbidden"
                try:
                    self._delete_room_and_messages(
                        room_id,
                        data,
                        update_time=doc.get("updateTime"),
                        raise_on_error=True,
                    )
                    return "ok"
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found"
        raise ConcurrencyConflictError(conflict_msg)

    def set_short_code(
        self,
        room_id: str,
        auth_token: str,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            raise PayloadTooLargeError("Short code bundle exceeds maximum size.")
        bounded_ttl = max(30, min(int(ttl_seconds), SHORT_CODE_TTL_SECONDS))
        max_attempts = 4
        conflict_msg = "Concurrent conflict while setting short code."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                active = self._get_active_room_doc(room_id, now)
                if not active:
                    return "not_found", None
                doc, data, room_expires = active
                if _identify_role(data, auth_token) != "host":
                    return "forbidden", None
                if data.get("status") != "waiting":
                    return "conflict", None

                expires_at = min(room_expires, now + bounded_ttl)
                writes: List[Dict[str, Any]] = []
                old_code = data.get("short_code_lookup_id")
                if old_code and old_code != lookup_id:
                    writes.append({"delete": self._short_code_doc_name(str(old_code))})

                code_fields = self._encode_fields(
                    {
                        "lookup_id": lookup_id,
                        "room_id": room_id,
                        "payload": payload,
                        "iv": iv,
                        "expires_at": expires_at,
                        "expires_at_ts": _FirestoreTimestamp(expires_at),
                    }
                )
                writes.append(
                    {
                        "update": {"name": self._short_code_doc_name(lookup_id), "fields": code_fields},
                        "currentDocument": {"exists": False},
                    }
                )
                writes.append(
                    {
                        "update": {
                            "name": doc["name"],
                            "fields": self._encode_fields({"short_code_lookup_id": lookup_id}),
                        },
                        "updateMask": {"fieldPaths": ["short_code_lookup_id"]},
                        "currentDocument": {"updateTime": doc["updateTime"]},
                    }
                )
                try:
                    self._commit_writes(writes)
                    return "ok", {"expires_at": expires_at, "server_time": now}
                except urllib_error.HTTPError as e:
                    code = e.code
                    fs_status = getattr(e, "_firestore_error_status", None)
                    if code == 400 and not hasattr(e, "_firestore_error_status"):
                        fs_status = self._extract_firestore_error_status(e)
                        setattr(e, "_firestore_error_status", fs_status)
                    if code == 400 and fs_status == "ALREADY_EXISTS":
                        e.close()
                        return "code_exists", None
                    if code == 409:
                        e.close()
                        # Disambiguate short-code doc collision vs room updateTime ABORTED conflict.
                        try:
                            existing = self._get_doc_by_name(self._short_code_doc_name(lookup_id))
                        except Exception:
                            existing = None
                        if existing is not None:
                            return "code_exists", None
                        if attempt < max_attempts - 1:
                            self._sleep_within_deadline(random.uniform(0.01, 0.05) * (attempt + 1))
                            continue
                        raise ConcurrencyConflictError(conflict_msg) from e
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found", None
        raise ConcurrencyConflictError(conflict_msg)

    def lookup_short_code(self, lookup_id: str) -> Optional[Dict[str, Any]]:
        doc_name = self._short_code_doc_name(lookup_id)
        with self._deadline_scope():
            for attempt in range(3):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return None
                data = self._decode_fields(doc.get("fields", {}))
                iv_str = str(data.get("iv", ""))
                if data.get("kind") == "contact" or not iv_str.startswith(("tv1c:", "tv2c:")):
                    return None
                delete_write: Dict[str, Any] = {"delete": doc_name}
                if doc.get("updateTime"):
                    delete_write["currentDocument"] = {"updateTime": doc["updateTime"]}
                try:
                    self._commit_writes([delete_write])
                except urllib_error.HTTPError as e:
                    status = self._handle_cas_error(e, attempt, 3, "Concurrent short code lookup.")
                    if status == "not_found":
                        return None
                    continue

                # Best-effort cleanup of stale room short_code_lookup_id pointer.
                room_id = data.get("room_id")
                if isinstance(room_id, str) and room_id:
                    try:
                        room_doc = self._get_doc_by_name(self._room_doc_name(room_id))
                        if room_doc and room_doc.get("updateTime"):
                            r_data = self._decode_fields(room_doc.get("fields", {}))
                            if r_data.get("short_code_lookup_id") == lookup_id:
                                self._commit_writes(
                                    [
                                        {
                                            "update": {
                                                "name": room_doc["name"],
                                                "fields": self._encode_fields({"short_code_lookup_id": None}),
                                            },
                                            "updateMask": {"fieldPaths": ["short_code_lookup_id"]},
                                            "currentDocument": {"updateTime": room_doc["updateTime"]},
                                        }
                                    ]
                                )
                    except Exception:
                        pass

                if _is_expired(data.get("expires_at", 0), now):
                    return None
                return {
                    "payload": data.get("payload", ""),
                    "iv": iv_str,
                    "expires_at": int(data.get("expires_at", 0)),
                    "server_time": now,
                }
        return None

    def register_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        fcm_token: str = "",
        ttl_seconds: int = MAILBOX_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        bounded_ttl = max(300, min(int(ttl_seconds), MAILBOX_TTL_SECONDS))
        clean_fcm = (fcm_token or "").strip()
        token_hash = _hash_token(auth_token)
        doc_name = self._mailbox_doc_name(mailbox_id)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while registering mailbox."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                expires_at = now + bounded_ttl
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    fields = self._encode_fields(
                        {
                            "mailbox_id": mailbox_id,
                            "auth_token_hash": token_hash,
                            "fcm_token": clean_fcm,
                            "pending_rings_meta": "[]",
                            "created_at": now,
                            "updated_at": now,
                            "expires_at": expires_at,
                            "expires_at_ts": _FirestoreTimestamp(expires_at),
                        }
                    )
                    try:
                        self._commit_writes(
                            [
                                {
                                    "update": {"name": doc_name, "fields": fields},
                                    "currentDocument": {"exists": False},
                                }
                            ]
                        )
                        return "ok", {"mailbox_id": mailbox_id, "expires_at": expires_at, "server_time": now}
                    except urllib_error.HTTPError as e:
                        self._handle_cas_error(e, attempt, max_attempts, conflict_msg)
                        continue

                data = self._decode_fields(doc.get("fields", {}))
                if not _is_expired(data.get("expires_at", 0), now):
                    if not _verify_mailbox_token(data, auth_token):
                        return "forbidden", None
                    update_fields = self._encode_fields(
                        {
                            "fcm_token": clean_fcm,
                            "updated_at": now,
                            "expires_at": expires_at,
                            "expires_at_ts": _FirestoreTimestamp(expires_at),
                        }
                    )
                    try:
                        self._commit_writes(
                            [
                                {
                                    "update": {"name": doc["name"], "fields": update_fields},
                                    "updateMask": {
                                        "fieldPaths": ["fcm_token", "updated_at", "expires_at", "expires_at_ts"]
                                    },
                                    "currentDocument": {"updateTime": doc["updateTime"]},
                                }
                            ]
                        )
                        return "ok", {"mailbox_id": mailbox_id, "expires_at": expires_at, "server_time": now}
                    except urllib_error.HTTPError as e:
                        if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                            continue
                        continue

                # Existing mailbox expired: clear any stale pending rings and re-register cleanly.
                active_meta, expired_ids = _parse_pending_rings_meta(data.get("pending_rings_meta"), now)
                writes: List[Dict[str, Any]] = [
                    {"delete": self._ring_doc_name(mailbox_id, rid)}
                    for rid in [*(e["id"] for e in active_meta), *expired_ids]
                ]
                new_fields = self._encode_fields(
                    {
                        "mailbox_id": mailbox_id,
                        "auth_token_hash": token_hash,
                        "fcm_token": clean_fcm,
                        "pending_rings_meta": "[]",
                        "created_at": now,
                        "updated_at": now,
                        "expires_at": expires_at,
                        "expires_at_ts": _FirestoreTimestamp(expires_at),
                    }
                )
                writes.append(
                    {
                        "update": {"name": doc["name"], "fields": new_fields},
                        "currentDocument": {"updateTime": doc["updateTime"]},
                    }
                )
                try:
                    self._commit_writes(writes)
                    return "ok", {"mailbox_id": mailbox_id, "expires_at": expires_at, "server_time": now}
                except urllib_error.HTTPError as e:
                    self._handle_cas_error(e, attempt, max_attempts, conflict_msg)
        raise ConcurrencyConflictError(conflict_msg)

    def rotate_mailbox_token(
        self,
        mailbox_id: str,
        old_auth_token: str,
        new_auth_token: str,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not old_auth_token or not new_auth_token:
            return "forbidden", None
        new_hash = _hash_token(new_auth_token)
        doc_name = self._mailbox_doc_name(mailbox_id)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while rotating mailbox token."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return "not_found", None
                data = self._decode_fields(doc.get("fields", {}))
                if _is_expired(data.get("expires_at", 0), now):
                    self._best_effort_delete_expired_mailbox(mailbox_id, doc, data, now)
                    return "not_found", None
                if not _verify_mailbox_token(data, old_auth_token):
                    return "forbidden", None
                new_exp = now + MAILBOX_TTL_SECONDS
                update_fields = self._encode_fields(
                    {
                        "auth_token_hash": new_hash,
                        "updated_at": now,
                        "expires_at": new_exp,
                        "expires_at_ts": _FirestoreTimestamp(new_exp),
                    }
                )
                try:
                    self._commit_writes(
                        [
                            {
                                "update": {"name": doc["name"], "fields": update_fields},
                                "updateMask": {
                                    "fieldPaths": ["auth_token_hash", "updated_at", "expires_at", "expires_at_ts"]
                                },
                                "currentDocument": {"updateTime": doc["updateTime"]},
                            }
                        ]
                    )
                    return "ok", {"mailbox_id": mailbox_id, "expires_at": new_exp, "server_time": now}
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found", None
        raise ConcurrencyConflictError(conflict_msg)

    def send_ring(
        self,
        mailbox_id: str,
        ring_id: str,
        ephem_pub: str,
        ciphertext: str,
        iv: str,
        ttl_seconds: int = RING_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if len(ciphertext) > MAX_RING_CIPHERTEXT_CHARS:
            raise PayloadTooLargeError("Ring payload exceeds maximum size.")
        bounded_ttl = max(30, min(int(ttl_seconds), RING_TTL_SECONDS))
        doc_name = self._mailbox_doc_name(mailbox_id)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while sending ring."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return "not_found", None
                data = self._decode_fields(doc.get("fields", {}))
                mb_expires = int(data.get("expires_at", 0))
                if _is_expired(mb_expires, now):
                    self._best_effort_delete_expired_mailbox(mailbox_id, doc, data, now)
                    return "not_found", None

                active_meta, expired_ids = _parse_pending_rings_meta(data.get("pending_rings_meta"), now)
                # Check idempotency / conflict if ring_id already active.
                if any(entry["id"] == ring_id for entry in active_meta):
                    existing_doc = self._get_doc_by_name(self._ring_doc_name(mailbox_id, ring_id))
                    if existing_doc:
                        e_data = self._decode_fields(existing_doc.get("fields", {}))
                        if (
                            e_data.get("ephem_pub") == ephem_pub
                            and e_data.get("ciphertext") == ciphertext
                            and e_data.get("iv") == iv
                        ):
                            return "ok", {
                                "ring_id": ring_id,
                                "expires_at": int(e_data.get("expires_at", 0)),
                                "server_time": now,
                                "idempotent": True,
                                "_fcm_token": str(data.get("fcm_token") or ""),
                            }
                        return "conflict", None

                remaining = [entry for entry in active_meta if entry["id"] != ring_id]
                if len(remaining) >= MAX_PENDING_RINGS_PER_MAILBOX:
                    return "queue_full", None

                reusing_expired_id = ring_id in expired_ids
                ring_exp = min(mb_expires, now + bounded_ttl)
                remaining.append({"id": ring_id, "exp": ring_exp})
                writes: List[Dict[str, Any]] = [
                    {"delete": self._ring_doc_name(mailbox_id, rid)}
                    for rid in expired_ids
                    if rid != ring_id
                ]
                ring_fields = self._encode_fields(
                    {
                        "mailbox_id": mailbox_id,
                        "ring_id": ring_id,
                        "ephem_pub": ephem_pub,
                        "ciphertext": ciphertext,
                        "iv": iv,
                        "expires_at": ring_exp,
                        "expires_at_ts": _FirestoreTimestamp(ring_exp),
                    }
                )
                ring_write: Dict[str, Any] = {
                    "update": {"name": self._ring_doc_name(mailbox_id, ring_id), "fields": ring_fields},
                }
                if not reusing_expired_id:
                    ring_write["currentDocument"] = {"exists": False}
                writes.append(ring_write)
                writes.append(
                    {
                        "update": {
                            "name": doc["name"],
                            "fields": self._encode_fields(
                                {"pending_rings_meta": json.dumps(remaining, separators=(",", ":"))}
                            ),
                        },
                        "updateMask": {"fieldPaths": ["pending_rings_meta"]},
                        "currentDocument": {"updateTime": doc["updateTime"]},
                    }
                )
                try:
                    self._commit_writes(writes)
                    return "ok", {
                        "ring_id": ring_id,
                        "expires_at": ring_exp,
                        "server_time": now,
                        "_fcm_token": str(data.get("fcm_token") or ""),
                    }
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found", None
        raise ConcurrencyConflictError(conflict_msg)

    def clear_mailbox_fcm_token(self, mailbox_id: str, stale_token: str) -> None:
        if not stale_token:
            return
        doc_name = self._mailbox_doc_name(mailbox_id)
        try:
            with self._deadline_scope(2.0):
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return
                data = self._decode_fields(doc.get("fields", {}))
                if str(data.get("fcm_token") or "") != stale_token:
                    return
                self._commit_writes(
                    [
                        {
                            "update": {
                                "name": doc["name"],
                                "fields": self._encode_fields({"fcm_token": ""}),
                            },
                            "updateMask": {"fieldPaths": ["fcm_token"]},
                            "currentDocument": {"updateTime": doc["updateTime"]},
                        }
                    ]
                )
        except Exception:
            return

    def poll_mailbox(
        self,
        mailbox_id: str,
        auth_token: str,
        ack_ring_ids: Optional[List[str]] = None,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if not auth_token:
            return "forbidden", None
        clean_acks = list(dict.fromkeys(r for r in (ack_ring_ids or []) if r))[:MAX_ACK_RING_IDS]
        doc_name = self._mailbox_doc_name(mailbox_id)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while polling mailbox."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return "not_found", None
                data = self._decode_fields(doc.get("fields", {}))
                expires_at = int(data.get("expires_at", 0))
                if _is_expired(expires_at, now):
                    self._best_effort_delete_expired_mailbox(mailbox_id, doc, data, now)
                    return "not_found", None
                if not _verify_mailbox_token(data, auth_token):
                    return "forbidden", None

                active_meta, expired_ids = _parse_pending_rings_meta(data.get("pending_rings_meta"), now)
                active_ids = {entry["id"] for entry in active_meta}
                valid_acks = [rid for rid in clean_acks if rid in active_ids]
                valid_ack_set = set(valid_acks)
                kept_meta = [entry for entry in active_meta if entry["id"] not in valid_ack_set]
                delete_ids = list(dict.fromkeys([*expired_ids, *valid_acks]))
                needs_refresh = expires_at - now < (MAILBOX_TTL_SECONDS - MAILBOX_REFRESH_THRESHOLD_SECONDS)

                if delete_ids or needs_refresh or len(kept_meta) != len(active_meta):
                    writes: List[Dict[str, Any]] = [
                        {"delete": self._ring_doc_name(mailbox_id, rid)}
                        for rid in delete_ids[: MAX_FIRESTORE_COMMIT_WRITES - 1]
                    ]
                    update_payload: Dict[str, Any] = {
                        "pending_rings_meta": json.dumps(kept_meta, separators=(",", ":"))
                    }
                    mask_paths = ["pending_rings_meta"]
                    if needs_refresh:
                        new_exp = now + MAILBOX_TTL_SECONDS
                        update_payload["updated_at"] = now
                        update_payload["expires_at"] = new_exp
                        update_payload["expires_at_ts"] = _FirestoreTimestamp(new_exp)
                        mask_paths.extend(["updated_at", "expires_at", "expires_at_ts"])
                    writes.append(
                        {
                            "update": {"name": doc["name"], "fields": self._encode_fields(update_payload)},
                            "updateMask": {"fieldPaths": mask_paths},
                            "currentDocument": {"updateTime": doc["updateTime"]},
                        }
                    )
                    try:
                        self._commit_writes(writes)
                    except urllib_error.HTTPError as e:
                        if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                            return "not_found", None
                        continue

                rings: List[Dict[str, Any]] = []
                if kept_meta:
                    ring_names = [self._ring_doc_name(mailbox_id, entry["id"]) for entry in kept_meta]
                    fetched = self._batch_get_docs(ring_names)
                    for name in ring_names:
                        r_doc = fetched.get(name)
                        if not r_doc:
                            continue
                        r_data = self._decode_fields(r_doc.get("fields", {}))
                        if _is_expired(r_data.get("expires_at", 0), now):
                            continue
                        rings.append(_format_ring_entry(r_data))
                return "ok", {"rings": rings, "server_time": now}

        raise ConcurrencyConflictError(conflict_msg)

    def delete_mailbox(self, mailbox_id: str, auth_token: str) -> str:
        if not auth_token:
            return "forbidden"
        doc_name = self._mailbox_doc_name(mailbox_id)
        max_attempts = 4
        conflict_msg = "Concurrent conflict while deleting mailbox."

        with self._deadline_scope():
            for attempt in range(max_attempts):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return "not_found"
                data = self._decode_fields(doc.get("fields", {}))
                if not _is_expired(data.get("expires_at", 0), now) and not _verify_mailbox_token(data, auth_token):
                    return "forbidden"
                active_meta, expired_ids = _parse_pending_rings_meta(data.get("pending_rings_meta"), now)
                all_ids = list(dict.fromkeys([*(e["id"] for e in active_meta), *expired_ids]))
                writes: List[Dict[str, Any]] = [
                    {"delete": self._ring_doc_name(mailbox_id, rid)} for rid in all_ids
                ]
                mb_delete: Dict[str, Any] = {"delete": doc_name}
                if doc.get("updateTime"):
                    mb_delete["currentDocument"] = {"updateTime": doc["updateTime"]}
                writes.append(mb_delete)
                try:
                    self._commit_writes_chunked(writes)
                    return "ok" if not _is_expired(data.get("expires_at", 0), now) else "not_found"
                except urllib_error.HTTPError as e:
                    if self._handle_cas_error(e, attempt, max_attempts, conflict_msg) == "not_found":
                        return "not_found"
        raise ConcurrencyConflictError(conflict_msg)

    def set_contact_code(
        self,
        lookup_id: str,
        payload: str,
        iv: str,
        ttl_seconds: int = SHORT_CODE_TTL_SECONDS,
    ) -> Tuple[str, Optional[Dict[str, Any]]]:
        if len(payload) > MAX_SHORT_CODE_PAYLOAD_CHARS:
            raise PayloadTooLargeError("Contact code bundle exceeds maximum size.")
        now = int(time.time())
        bounded_ttl = max(30, min(int(ttl_seconds), SHORT_CODE_TTL_SECONDS))
        expires_at = now + bounded_ttl
        code_fields = self._encode_fields(
            {
                "lookup_id": lookup_id,
                "kind": "contact",
                "payload": payload,
                "iv": iv,
                "expires_at": expires_at,
                "expires_at_ts": _FirestoreTimestamp(expires_at),
            }
        )
        try:
            with self._deadline_scope():
                self._commit_writes(
                    [
                        {
                            "update": {"name": self._contact_code_doc_name(lookup_id), "fields": code_fields},
                            "currentDocument": {"exists": False},
                        }
                    ]
                )
            return "ok", {"expires_at": expires_at, "server_time": now}
        except urllib_error.HTTPError as e:
            code = e.code
            fs_status = getattr(e, "_firestore_error_status", None)
            if code == 400 and not hasattr(e, "_firestore_error_status"):
                fs_status = self._extract_firestore_error_status(e)
            e.close()
            if code == 409 or (code == 400 and fs_status == "ALREADY_EXISTS"):
                return "code_exists", None
            raise

    def lookup_contact_code(self, lookup_id: str) -> Optional[Dict[str, Any]]:
        doc_name = self._contact_code_doc_name(lookup_id)
        with self._deadline_scope():
            for attempt in range(3):
                now = int(time.time())
                doc = self._get_doc_by_name(doc_name)
                if not doc:
                    return None
                data = self._decode_fields(doc.get("fields", {}))
                iv_str = str(data.get("iv", ""))
                if data.get("kind") != "contact" or not iv_str.startswith(("tv1k:", "tv2k:")):
                    return None
                delete_write: Dict[str, Any] = {"delete": doc_name}
                if doc.get("updateTime"):
                    delete_write["currentDocument"] = {"updateTime": doc["updateTime"]}
                try:
                    self._commit_writes([delete_write])
                except urllib_error.HTTPError as e:
                    status = self._handle_cas_error(e, attempt, 3, "Concurrent contact code lookup.")
                    if status == "not_found":
                        return None
                    continue
                if _is_expired(data.get("expires_at", 0), now):
                    return None
                return {
                    "payload": data.get("payload", ""),
                    "iv": iv_str,
                    "expires_at": int(data.get("expires_at", 0)),
                    "server_time": now,
                }
        return None

    def purge_expired(self) -> int:
        # Firestore native TTL on `expires_at_ts` handles background expiration.
        return 0

    def check_health(self) -> bool:
        try:
            with self._deadline_scope(seconds=3.0):
                # Reading a deterministic non-existent sentinel doc verifies OAuth token
                # acquisition, IAM permissions, and Firestore API reachability without writes.
                self._get_doc_by_name(self._room_doc_name("readyz-probe-sentinel"))
            return True
        except Exception:
            return False


def create_room_store(db_path: str = "tunnel.db") -> RoomStore:
    backend = os.environ.get("STORAGE_BACKEND", "sqlite").strip().lower()
    if backend == "firestore":
        return FirestoreRoomDB(
            project_id=os.environ.get("FIRESTORE_PROJECT"),
            rooms_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_ROOMS_COLLECTION", "tunnel_rooms"),
                "FIRESTORE_ROOMS_COLLECTION",
            ),
            messages_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_MESSAGES_COLLECTION", "tunnel_messages"),
                "FIRESTORE_MESSAGES_COLLECTION",
            ),
            short_codes_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_SHORT_CODES_COLLECTION", "tunnel_short_codes"),
                "FIRESTORE_SHORT_CODES_COLLECTION",
            ),
            contact_codes_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_CONTACT_CODES_COLLECTION", "tunnel_contact_codes"),
                "FIRESTORE_CONTACT_CODES_COLLECTION",
            ),
            mailboxes_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_MAILBOXES_COLLECTION", "tunnel_mailboxes"),
                "FIRESTORE_MAILBOXES_COLLECTION",
            ),
            rings_collection=_validate_tunnel_collection_name(
                os.environ.get("FIRESTORE_RINGS_COLLECTION", "tunnel_rings"),
                "FIRESTORE_RINGS_COLLECTION",
            ),
            database=os.environ.get("FIRESTORE_DATABASE", "(default)"),
            token_cache=SHARED_GCP_TOKEN_CACHE,
        )
    return SQLiteRoomDB(db_path=db_path)
