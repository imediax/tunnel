"""
Firebase Cloud Messaging (FCM HTTP v1) wake-up sender for Tunnel.
Uses shared GCP metadata token cache, HTTPS keep-alive pooling, strict deadline,
and a lightweight circuit breaker.

Security invariant:
- Never sends message text, sender identity, room IDs, or tokens in FCM payloads.
- Sends only a content-free {"type": "ring"} wake-up ping to trigger mailbox polling.
- Never logs FCM tokens, access tokens, or mailbox IDs.
"""

import json
import os
import random
import sys
import threading
import time
from typing import Callable, Optional
from urllib import error as urllib_error
from urllib import request as urllib_request
from urllib.parse import quote as url_quote

from security import GcpMetadataTokenCache, HttpsJsonPool, SHARED_GCP_TOKEN_CACHE

_FCM_API_BASE = "https://fcm.googleapis.com/v1"
_FCM_TIMEOUT_SECONDS = 2.5
_RETRYABLE_HTTP_CODES = frozenset({429, 500, 502, 503, 504})
_CIRCUIT_BREAKER_THRESHOLD = 5
_CIRCUIT_BREAKER_OPEN_SECONDS = 15.0
_ORIG_URLOPEN = urllib_request.urlopen


class FcmNotifier:
    """Thread-safe content-free FCM HTTP v1 wake-up notifier."""

    def __init__(
        self,
        project_id: str,
        api_base: str = _FCM_API_BASE,
        token_provider: Optional[Callable[[bool], Optional[str]]] = None,
        timeout_seconds: float = _FCM_TIMEOUT_SECONDS,
        token_cache: Optional[GcpMetadataTokenCache] = None,
    ):
        self.project_id = project_id.strip()
        if not self.project_id:
            raise ValueError("project_id is required for FcmNotifier.")
        self.api_base = api_base.rstrip("/")
        self._token_provider = token_provider
        self._timeout_seconds = max(0.2, float(timeout_seconds))
        self._token_cache = token_cache if token_cache is not None else SHARED_GCP_TOKEN_CACHE
        self._http_pool = HttpsJsonPool(max_per_host=8)
        self._cb_lock = threading.Lock()
        self._consecutive_failures = 0
        self._cb_open_until = 0.0

    def _get_access_token(
        self,
        force_refresh: bool = False,
        failed_token: Optional[str] = None,
        timeout: float = 2.0,
    ) -> Optional[str]:
        if self._token_provider is not None:
            return self._token_provider(force_refresh)
        env_token = os.environ.get("FCM_ACCESS_TOKEN") or os.environ.get("GOOGLE_OAUTH_ACCESS_TOKEN")
        if env_token:
            return env_token.strip()
        return self._token_cache.get_token(
            force_refresh=force_refresh,
            failed_token=failed_token,
            timeout=timeout,
        )

    def _invalidate_cached_token(self, failed_token: Optional[str] = None) -> None:
        if self._token_provider is not None:
            return
        self._token_cache.invalidate(failed_token)

    def _cb_is_open(self) -> bool:
        with self._cb_lock:
            return time.monotonic() < self._cb_open_until

    def _cb_record_success(self) -> None:
        with self._cb_lock:
            self._consecutive_failures = 0
            self._cb_open_until = 0.0

    def _cb_record_failure(self) -> None:
        with self._cb_lock:
            self._consecutive_failures += 1
            if self._consecutive_failures >= _CIRCUIT_BREAKER_THRESHOLD:
                self._cb_open_until = time.monotonic() + _CIRCUIT_BREAKER_OPEN_SECONDS

    @staticmethod
    def _is_unregistered_error(code: int, body_text: str) -> bool:
        if code == 404:
            return True
        if "UNREGISTERED" in body_text.upper():
            return True
        return False

    def close(self) -> None:
        self._http_pool.close_all()

    def send_ring_wake(self, fcm_token: str, deadline: Optional[float] = None) -> str:
        """
        Send a content-free high-priority FCM data wake-up ping.
        Returns one of: "sent", "no_token", "unregistered", "failed".
        """
        token_value = (fcm_token or "").strip()
        if not token_value:
            return "no_token"
        if self._cb_is_open():
            return "failed"

        effective_deadline = (
            deadline
            if deadline is not None
            else (time.monotonic() + self._timeout_seconds)
        )
        encoded_project = url_quote(self.project_id, safe="")
        url = f"{self.api_base}/projects/{encoded_project}/messages:send"
        payload = {
            "message": {
                "token": token_value,
                "android": {
                    "priority": "HIGH",
                    "ttl": "300s",
                },
                "data": {
                    "type": "ring",
                },
            }
        }
        body_bytes = json.dumps(payload).encode("utf-8")

        auth_refreshed = False
        failed_token: Optional[str] = None
        max_attempts = 2
        use_pool = url.startswith("https://") and urllib_request.urlopen is _ORIG_URLOPEN

        for attempt in range(max_attempts):
            rem = effective_deadline - time.monotonic()
            if rem <= 0.15:
                self._cb_record_failure()
                return "failed"
            req_timeout = min(self._timeout_seconds, rem)

            access_token = self._get_access_token(
                force_refresh=auth_refreshed,
                failed_token=failed_token,
                timeout=min(1.5, req_timeout),
            )
            auth_refreshed = False
            failed_token = None
            if not access_token:
                self._cb_record_failure()
                return "failed"

            rem = effective_deadline - time.monotonic()
            if rem <= 0.15:
                self._cb_record_failure()
                return "failed"
            req_timeout = min(self._timeout_seconds, rem)

            headers = {
                "Authorization": f"Bearer {access_token}",
                "Content-Type": "application/json; charset=utf-8",
                "Accept": "application/json",
            }
            try:
                if use_pool:
                    code, raw_bytes = self._http_pool.request_json(
                        "POST",
                        url,
                        headers=headers,
                        body_bytes=body_bytes,
                        timeout=req_timeout,
                        max_bytes=8192,
                        idempotent=False,
                    )
                    if 200 <= code < 300:
                        self._cb_record_success()
                        return "sent"
                    err_body = raw_bytes[:4096].decode("utf-8", errors="ignore")
                else:
                    req = urllib_request.Request(url, data=body_bytes, headers=headers, method="POST")
                    with urllib_request.urlopen(req, timeout=req_timeout) as resp:
                        resp.read(4096)
                        if 200 <= resp.status < 300:
                            self._cb_record_success()
                            return "sent"
                        self._cb_record_failure()
                        return "failed"
            except urllib_error.HTTPError as err:
                code = err.code
                err_body = ""
                try:
                    if err.fp is not None:
                        err_body = err.read(4096).decode("utf-8", errors="ignore")
                except Exception:
                    err_body = ""
                finally:
                    err.close()
            except Exception as exc:
                if attempt < max_attempts - 1 and (effective_deadline - time.monotonic()) > 0.3:
                    time.sleep(random.uniform(0.05, 0.12))
                    continue
                self._cb_record_failure()
                sys.stderr.write(f"fcm_error exc={type(exc).__name__}\n")
                return "failed"

            if code == 401 and attempt < max_attempts - 1 and (effective_deadline - time.monotonic()) > 0.3:
                self._invalidate_cached_token(access_token)
                auth_refreshed = True
                failed_token = access_token
                continue
            if self._is_unregistered_error(code, err_body):
                self._cb_record_success()
                return "unregistered"
            if code in _RETRYABLE_HTTP_CODES and attempt < max_attempts - 1 and (effective_deadline - time.monotonic()) > 0.3:
                time.sleep(random.uniform(0.05, 0.12))
                continue
            if code in _RETRYABLE_HTTP_CODES:
                self._cb_record_failure()
            sys.stderr.write(f"fcm_error http_status={code}\n")
            return "failed"

        self._cb_record_failure()
        return "failed"


def _fetch_project_id_from_metadata() -> Optional[str]:
    try:
        req = urllib_request.Request(
            "http://metadata.google.internal/computeMetadata/v1/project/project-id",
            headers={"Metadata-Flavor": "Google"},
        )
        with urllib_request.urlopen(req, timeout=2.0) as resp:
            return resp.read(256).decode("utf-8").strip() or None
    except Exception:
        return None


def create_fcm_notifier() -> Optional[FcmNotifier]:
    """Enable FCM automatically on Firestore backend unless FCM_ENABLED=0, or when FCM_ENABLED=1."""
    raw_flag = os.environ.get("FCM_ENABLED", "").strip().lower()
    backend = os.environ.get("STORAGE_BACKEND", "sqlite").strip().lower()
    enabled = raw_flag == "1" or (backend == "firestore" and raw_flag != "0")
    if not enabled:
        return None
    project_id = (
        os.environ.get("FCM_PROJECT")
        or os.environ.get("FIRESTORE_PROJECT")
        or os.environ.get("GOOGLE_CLOUD_PROJECT")
        or os.environ.get("GCP_PROJECT")
        or _fetch_project_id_from_metadata()
    )
    if not project_id:
        return None
    return FcmNotifier(project_id=project_id, token_cache=SHARED_GCP_TOKEN_CACHE)
