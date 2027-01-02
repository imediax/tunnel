# Security & Operations Architecture

This document covers operational security assumptions, proxy-hop configuration, global rate limiting, storage deletion semantics, and signing-key rotation for Tunnel.

---

## 1. Proxy Hop Configuration (`TRUST_PROXY_HOPS`)

Tunnel derives the client IP for rate limiting from `X-Forwarded-For` **right-to-left** (`parts[-TRUST_PROXY_HOPS]`), never from the spoofable leftmost entry. If `X-Forwarded-For` has fewer than `TRUST_PROXY_HOPS` entries or the selected entry is not a valid IP address, Tunnel falls back to the TCP socket peer address.

| Deployment Topology | `TRUST_PROXY_HOPS` | `X-Forwarded-For` Chain Seen by Container | Selected Client IP |
| :--- | :---: | :--- | :--- |
| **Firebase Hosting → Cloud Run** *(production)* | `2` | `[spoofed...,] <client-ip>, <hosting-fastly-edge-ip>` | `<client-ip>` (`parts[-2]`) |
| **Direct Cloud Run** *(no Hosting CDN)* | `1` | `[spoofed...,] <client-ip>` | `<client-ip>` (`parts[-1]`) |
| **Single Reverse Proxy** *(nginx / Caddy / Envoy)* | `1` | `[spoofed...,] <client-ip>` | `<client-ip>` (`parts[-1]`) |
| **Direct Local / No Proxy** | `0` | *(ignored)* | Socket peer IP |

### Operational Notes & Verification
- **Live Firebase Hosting → Cloud Run check:** Responses from `https://tunnel-me.web.app/api/config` carry both `x-served-by: cache-...` (Firebase Hosting / Fastly edge) and `server: Google Frontend` (Cloud Run GFE), confirming 2 trusted proxy hops (`_TRUST_PROXY_HOPS: '2'` in `cloudbuild.yaml`).
- **Direct `run.app` caveat:** Native Firebase Hosting `run` rewrites require Cloud Run's default `*.run.app` URL to remain enabled. Requests sent directly to `*.run.app` only traverse 1 hop (Cloud Run GFE), which means an attacker sending a forged `X-Forwarded-For` directly to `*.run.app` while `TRUST_PROXY_HOPS=2` could spoof their rate-limit bucket. For strict single-path enforcement at scale, front Cloud Run with a Global External Application Load Balancer + **Cloud Armor** (disabling direct `*.run.app` ingress via `--ingress=internal-and-cloud-load-balancing`).
- **Self-hosted reverse proxies:** Ensure your proxy appends (never blindly trusts) the socket peer IP to `X-Forwarded-For`, sets `X-Forwarded-Proto` accurately, disables response buffering on `/api/rooms/*/poll`, and matches `TRUST_PROXY_HOPS` to the exact number of trusted proxies you control.

---

## 2. Multi-Instance Rate Limiting & Cloud Armor

Tunnel's built-in `RateLimiter` (`security.py`) is an in-memory per-instance sliding window bounded to `10,000` keys. Under sustained key churn (e.g., IPv6 rotation), it avoids global lockout by evicting the oldest non-rate-limited key first (preserving active bans) before falling back to LRU eviction.

Because Cloud Run scales horizontally (`_MAX_INSTANCES: '10'` in `cloudbuild.yaml`), per-instance limits multiply by active container count. For brute-force-sensitive endpoints in production, enforce a shared edge layer (such as **Google Cloud Armor** behind an External HTTPS Load Balancer):

| Endpoint Pattern | Recommended Edge Limit | Purpose |
| :--- | :--- | :--- |
| `POST /api/codes/lookup`, `POST /api/contact-codes/lookup` | `10 req / 5 min` per IP (and global cap) | Prevent short-code brute-force |
| `GET /api/rooms/*/meta`, `POST /api/rooms/*/join` | `30 req / min` per IP | Prevent room/token probing |
| `POST /api/mailboxes`, `POST /api/mailboxes/*/ring` | `15 req / 5 min` per IP | Prevent mailbox registration / ring spam |
| `POST /api/rooms` | `20 req / min` per IP | Prevent room-creation flooding |
| `GET /readyz` | Allow probes only / `60 req / min` | Avoid external Firestore read amplification |

---

## 3. Storage Deletion & Threat Model Semantics

Tunnel never stores plaintext messages, room keys, or passphrases on the relay; all persisted room messages, short codes, contact codes, and ring envelopes are authenticated ciphertexts (`AES-256-GCM`).

- **SQLite backend (local / self-hosted):**
  - Uses `PRAGMA secure_delete = ON` so deleted SQLite pages are overwritten with zeroes.
  - Because SQLite WAL mode can retain pre-delete pages in the `-wal` file until checkpointed, `burn_room()` triggers an immediate best-effort `PRAGMA wal_checkpoint(TRUNCATE)` right after committing a burn (as well as during periodic `purge_expired()`).
  - Note: OS filesystem journaling, SSD wear-leveling, and VM snapshots remain outside SQLite's direct control; run self-hosted instances on encrypted volumes (LUKS/dm-crypt) or `tmpfs` if physical-disk forensics are in scope.
- **Google Cloud Firestore backend (Cloud Run):**
  - **Immediate logical expiry:** Every read/join/poll/lookup operation checks `expires_at <= now`. Expired documents are immediately rejected (`404`) and eagerly deleted on access. Explicit burns and message delivery ACKs issue atomic Firestore `:commit` deletes immediately.
  - **Eventual physical deletion (Firestore Native TTL):** Unaccessed expired documents rely on Firestore TTL policies on `expires_at_ts`. Per Google Cloud Firestore TTL semantics, background physical deletion is **eventual** (typically within 24–72 hours) and underlying storage compaction/backups are managed by Google Cloud. All data at rest in Firestore remains forward-secret client-encrypted ciphertext.

---

## 4. Health & Readiness Endpoints

- `GET /health` (**Liveness**): Returns `200 {"status": "ok"}` without touching storage. Use for container liveness checks (`Dockerfile` `HEALTHCHECK`).
- `GET /readyz` (**Readiness**): Runs a lightweight storage connectivity check (`SELECT 1` on SQLite; bounded read of a deterministic non-existent sentinel doc on Firestore), cached briefly (`2s`) and rate-limited (`60/min`) to prevent probe-driven Firestore read amplification. Returns `200 {"status": "ready"}` or `503 {"status": "not_ready"}`.

---

## 5. Supply Chain & Signing-Key Rotation Policy

### Build & Dependency Integrity
- **Python:** `requirements.txt` pins exact package versions with official PyPI SHA-256 hashes; `Dockerfile` and CI enforce `pip install --require-hashes`. CI runs `pip-audit` on every push/PR.
- **GitHub Actions:** All workflow actions in `.github/workflows/ci.yml` and `.github/workflows/security.yml` are pinned to full 40-character commit SHAs, with automated CodeQL, Semgrep, and Gitleaks scans.
- **Android / Gradle:** Gradle wrapper integrity is validated in CI, Gradle dependency locking is enabled (`dependencyLocking { lockAllConfigurations() }`), and SHA-256 artifact checksums are pinned in `android/gradle/verification-metadata.xml`.
- **Container Deployment:** `Dockerfile` pins its base image by `@sha256:` digest, and `cloudbuild.yaml` resolves and deploys the immutable pushed `@sha256:` image digest to Cloud Run.

### Offline Update Manifest Key Rotation (Dual-Signing)
The Android in-app updater verifies `hosting-public/downloads/latest.json` against a pinned ECDSA P-256 public key compiled into `UpdateManifest.kt` (`android/manifest-signing-key.pem` is kept strictly offline and gitignored).

To rotate the manifest signing key without stranding existing installs:
1. **Generate the new keypair offline:** Create a fresh ECDSA P-256 key (`manifest-signing-key-next.pem`) stored in offline encrypted backup media.
2. **Release `N` (Dual-Verify Client):** Add the new public key as an accepted secondary verifier in `UpdateManifest.kt` alongside the current key, and support verifying either `manifestSig` (current key) or `manifestSigNext` (new key). Sign `latest.json` for release `N` with **both** keys (`manifestSig` via current key + `manifestSigNext` via new key).
3. **Transition Window:** Keep dual-signing `latest.json` until active clients have upgraded to `versionCode >= N`, then set `minSupportedVersionCode = N` in `latest.json`.
4. **Release `N+1` (Cutover):** Promote the new key to primary in `UpdateManifest.kt` and `scripts/sign_manifest.py`, retire the old key from `UpdateManifest.kt`, and archive/destroy the old private key.
5. **Emergency Compromise:** If the manifest signing key is ever suspected compromised, immediately publish a new APK via GitHub Releases / direct downloads with a new key pinned, revoke the old key in `UpdateManifest.kt`, and warn users via the website/release notes. (Because Android also verifies the APK's package name and pinned APK signing certificate SHA-256 before installing, a compromised manifest key alone **cannot** install a forged APK signed by an attacker.)

### Android APK Signing Key Rotation (APK Signing Scheme v3)
Android APKs are verified both by Android OS and by Tunnel's updater (`UpdateManifest.kt` pinned SHA-256 cert + `static/assetlinks.json`).

To rotate the Android release keystore:
1. **Generate rotation lineage:** Use Android SDK `apksigner rotate --out lineage.bin --old-signer ... --new-signer ...` to produce a cryptographic proof-of-rotation lineage.
2. **Release `N` (Dual-Pin Client):** Add the new signing certificate SHA-256 fingerprint to both `UpdateManifest.kt`'s allowlist and `static/assetlinks.json` (keeping the old fingerprint present for seamless App Links + upgrade verification).
3. **Release `N+1` (Rotated Signing):** Sign the release APK using APK Signing Scheme v3 with `--lineage lineage.bin` so Android 9+ devices seamlessly upgrade from the old cert to the new cert without uninstalling or losing the Hardware Keystore-backed Contacts vault.
4. **Retire Old Fingerprint:** Once clients have migrated past `N+1`, remove the retired fingerprint from `UpdateManifest.kt` and `static/assetlinks.json`.
