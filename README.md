# Tunnel

Paired anonymous, zero-knowledge, RAM-only burn chat.

Share a single-use invite link, QR code, or 10-character pairing code, establish a forward-secret end-to-end encrypted 1:1 session, verify your 6-word Safety Code, and burn the room completely when done.

## Security Model
- **Zero accounts / zero identity:** No logins, usernames, or phone numbers for ephemeral chats. Push notification tokens are strictly opt-in for Paired Contacts Direct Ring only.
- **Single-use invite pairing:** Ephemeral ECDH P-256 key exchange; the `join_token` is atomically burned on first join so no third party can claim the link.
- **Forward-secret dual ratchet (`tunnel-v1`):** Separate Host→Guest and Guest→Host HMAC-SHA256 ratchet chains + AES-256-GCM (128-bit tag, 12-byte IV, AAD) + bucketed length padding (`256B` up to `720KB`).
- **6-word BIP-39 Safety Code:** Out-of-band MITM verification using 66 bits stretched through 5,200 iterated SHA-256 rounds over `HKDF(root, "tunnel-v1-sas")` bound to both ephemeral public keys.
- **Zero-knowledge 10-character pairing codes (`tunnel-code-v2`):** Crockford-style 31-character alphabet (`XXXXX-XXXXX`, omitting `0/O/1/I/L`, ~8.2×10¹⁴ combinations). Both the opaque `lookup_id` and AES-256-GCM key derive via 600,000 PBKDF2-SHA256 rounds (`tv2c:` IV prefix, domain-separated from `tv2k:` contact add codes).
- **Ack-and-Burn relay:** Ciphertexts are atomically deleted from storage as soon as the peer acknowledges delivery. SQLite runs `secure_delete=ON` plus immediate best-effort `PRAGMA wal_checkpoint(TRUNCATE)` on burn; Firestore enforces immediate logical expiry (`expires_at <= now`) with eventual background physical deletion via native TTL (`expires_at_ts`, typically 24–72 hours).
- **RAM-only chat client:** Zero `localStorage`, `sessionStorage`, or `IndexedDB` writes in the web client. Reloading, closing, expiring, or tapping **Burn Room** wipes keys, messages, and photo canvases from memory.

See [SECURITY.md](SECURITY.md) for proxy-hop configuration, Cloud Armor multi-instance rate limiting, Firestore TTL threat-model semantics, and dual-signing key-rotation procedures.

## v1.5.0 Inline Encrypted Photos & Hardening Highlights
- **End-to-End Encrypted Photos Inside Chat (Android & Web):** Send photos up to **512 KiB** compressed (WebP/JPEG) with optional captions directly inside the existing forward-secret `tunnel-v1` ratchet (extended bucket padding up to `720 KB`, safely under Firestore's 1 MiB document cap; backward-compatible with v1.4.0 clients).
- **Automatic EXIF/GPS Stripping & Strict Validation:** Photos are re-encoded strictly in RAM before encryption (stripping all EXIF/GPS camera metadata, with pure-Kotlin JPEG orientation preservation on Android). Both clients strictly allowlist `image/webp` and `image/jpeg` with magic-byte checks (blocking SVG and spoofed MIME types) and cap in-RAM photos at 20 per room.
- **Zero-Persistence Photo Viewing:** Web renders decrypted photos strictly via `createImageBitmap` → `<canvas>` (preserving `img-src 'self'` strict CSP with zero `blob:`/`data:` URLs) and clears canvases on vanish/eviction/burn. Android uses the zero-permission `PickVisualMedia` picker and a fullscreen RAM-only `PhotoViewerDialog` under `FLAG_SECURE` with no disk save button.
- **Reliability & Security Fixes:** Fixed `HttpsJsonPool` transient retry loop (`security.py`), fixed Firestore expired `ring_id` reuse commit collision (`db.py`), isolated `static_limiter` from `/api/rooms/*/meta`, handled `ConcurrencyConflictError` as HTTP 409 on code lookups, prevented 1-second room-tab DOM rebuilds on Web, and fixed Android pending-outbound retry & host short-code SAS reminder behavior.

## v1.4.0 Multi-Chat & Panic Burn All Highlights
- **Concurrent RAM-Only E2EE Rooms (Android & Web):** Keep up to 5 independent encrypted rooms open simultaneously with isolated ratchet sessions, polling loops, drafts, unread counts, and deferred background screen-burn timers (incoming messages stay `"burns when read"` until their room is opened while foregrounded).
- **Active Rooms Strip & Panic Burn All:** Switch rooms from a live horizontal switcher strip showing status dots, labels, countdown timers, and unread badges, with `+ New` and a pinned **2-tap Panic `Burn All` pill** (3-second arming → `"Confirm All!"`), `Burn All` modal options, and a dynamic ongoing notification action (`Burn All` when more than 1 room is active).

## v1.3.0 Redesign Highlights
- **Obsidian Glass & Alpine Porcelain Theme:** Adaptive Dark & Light design system across Android (`System` / `Dark` / `Light` in Settings with dynamic edge-to-edge system bars) and Web (`color-scheme: light dark` + `light-dark()` with RAM-only theme switching), frosted glass chrome, modular Bento Grid surfaces, and custom 24dp vector iconography.
- **Dedicated Contacts Tab:** Completely relocated Paired Contacts off the primary Lobby dashboard into a standalone searchable Contacts tab (`Rooms` | `Contacts` floating bottom nav bar) with monogram profile cards, one-tap Ring triggers, and automatic `/c/#…` deep-link / QR routing.

## v1.2.0 Hardening Highlights
- **ECDSA P-256 Proof-of-Possession (PoP) Mailboxes:** `POST /api/mailboxes` requires a signed PoP over `auth_token` (>= 43 chars), `fcm_token`, and timestamp, deriving `mailbox_id` server-side from distinct `sig_pub` and `box_pub` P-256 keys. Supports authenticated PoP token rotation via `POST /api/mailboxes/<id>/rotate-token` and returns a uniform `push: "queued"` response on ring send.
- **Signed In-App Updates:** `hosting-public/downloads/latest.json` is signed offline via ECDSA P-256 (`scripts/sign_manifest.py`). Android verifies manifest signatures on the official origin, verifies the downloaded APK's package name, `versionCode`, and official signing certificate SHA-256 before launching `PackageInstaller` with `USER_ACTION_REQUIRED` (custom unsigned relays cannot force-update).
- **Paired Contacts Hardening:** Unpaired rings default to disabled (opt-in), ring envelopes (`v2`) bind `recipientMailboxId`, `ringId`, `ephemPub`, and sender box key, `sig == box` key reuse is rejected, unknown-sender notifications never auto-join, and local sender blocking is persisted inside the Hardware Keystore-encrypted vault.
- **Backend & Hosting Hardening:** Pinned Python dependencies (`requirements.txt`), pinned base image digest, Cloud Run behind Firebase Hosting `tunnel-me` (note: native Hosting `run` rewrites require the default `run.app` URL enabled), `ENABLE_HSTS=1` with right-to-left `TRUST_PROXY_HOPS` validation, fail-closed `RateLimiter`, double-slash path rejection, static RAM caching + ETag/304, dedicated `tunnel_contact_codes` Firestore collection with TTL, strict `/downloads/**` CSP/security headers, and externalized stylesheets.

## Local Development

```bash
# Install hash-pinned backend dependencies
pip install --require-hashes -r requirements.txt

# Run server locally (SQLite backend; /health for liveness, /readyz for storage readiness)
python3 app.py --port 8080

# Run backend tests
python3 test_app.py -v

# Run WebCrypto, short-code, UI, and static hygiene tests (requires Node 20+)
node test_web.js
```

## Cloud Run + Firestore Deployment
- Live URL: `https://tunnel-me.web.app` (Firebase Hosting rewrite → Cloud Run `tunnel` in `europe-west1`; default `run.app` URL stays enabled because native Firebase Hosting `run` rewrites return `404` when `--no-default-url` is set).
- Configure Firestore TTL on `expires_at_ts` for `tunnel_rooms`, `tunnel_messages`, `tunnel_short_codes`, `tunnel_mailboxes`, `tunnel_rings`, and `tunnel_contact_codes` (never pass `--force` to `firestore:indexes` on co-tenant databases).
- Deploy backend with `cloudbuild.yaml` (`STORAGE_BACKEND=firestore`, `ENABLE_HSTS=1`, immutable `@sha256:` digest deploy, `_TRUST_PROXY_HOPS=2` for Firebase Hosting → Cloud Run).
- **Proxy hops & reverse proxy note:** Set `TRUST_PROXY_HOPS=2` for Firebase Hosting → Cloud Run, `1` for direct Cloud Run or a single reverse proxy (nginx/Caddy), and `0` for direct local runs. Disable request/response buffering for API polling routes and preserve `X-Forwarded-Proto` accurately (see [SECURITY.md](SECURITY.md)).

## Android App (`android/`)
- Package ID: `com.imediax.tunnel` (`v1.5.0`, `versionCode = 7`; Jetpack Compose, Obsidian Glass / Alpine Porcelain adaptive Dark & Light themes, inline E2EE photos via zero-permission `PickVisualMedia`, dedicated Contacts tab, always-on `FLAG_SECURE`, optional Biometric/PIN App Lock, ZXing QR scanner, Android App Links for `/r/` and `/c/`, Gradle dependency locking, strictly RAM-only chat `ViewModel`).
- Cross-platform `tunnel-v1` crypto (`SecretCrypto.kt`) and `tunnel-code-v2` short codes (`ShortCodeCrypto.kt`) are verified bit-for-bit against WebCrypto vectors from `static/crypto.js` and `static/shortcode.js`.

```bash
cd android
./gradlew testDebugUnitTest lintDebug assembleDebug
```

For signed release builds, provide `android/keystore.properties` (gitignored) or set `TUNNEL_KEYSTORE_PATH`, `TUNNEL_KEYSTORE_PASSWORD`, `TUNNEL_KEY_ALIAS`, and `TUNNEL_KEY_PASSWORD`. Offline update manifest signing uses `android/manifest-signing-key.pem` (gitignored) via `python3 scripts/sign_manifest.py`.

## License
Copyright © 2026 imediax. **All Rights Reserved.** See [LICENSE](LICENSE) for full terms. Third-party dependencies remain subject to their respective open-source licenses.
