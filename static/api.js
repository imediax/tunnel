/**
 * Tunnel HTTP Relay & Invite Helpers (tunnel-v1).
 * Zero-bundler browser script (window.TunnelApi) with CommonJS export for Node tests.
 */
(function (root) {
  "use strict";

  const ROOM_ID_RE = /^(?!__.*__$)[A-Za-z0-9_-]{12,64}$/;
  const INVITE_TOKEN_RE = /^[A-Za-z0-9_-]{16,128}$/;
  const PUB_B64U_RE = /^[A-Za-z0-9_-]{87}$/;
  const MAX_PLAINTEXT_BYTES = 48000;
  const MAX_TOTAL_PLAINTEXT_BYTES = 720000;
  const MAX_IMAGE_BYTES = 524288;
  const textEncoder = new TextEncoder();

  function measureEncodedPayloadBytes(text) {
    return textEncoder.encode(JSON.stringify({ t: String(text), ts: Date.now() })).byteLength;
  }

  async function readJsonSafe(res) {
    const text = await res.text();
    try {
      return text ? JSON.parse(text) : {};
    } catch (_) {
      return {};
    }
  }

  function parseInviteUrl(raw, expectedOrigin) {
    if (typeof raw !== "string") return null;
    const trimmed = raw.trim();
    if (!trimmed) return null;
    const origin =
      expectedOrigin ||
      (typeof window !== "undefined" && window.location ? window.location.origin : "");
    if (!origin) return null;
    try {
      const u = new URL(trimmed, origin);
      if (u.protocol !== "https:" && u.protocol !== "http:") return null;
      if (u.origin !== origin) return null;
      if (u.search) return null;
      const m = u.pathname.match(/^\/r\/([^/]+)$/);
      if (!m || !ROOM_ID_RE.test(m[1])) return null;
      const frag = new URLSearchParams(u.hash.replace(/^#/, ""));
      const jt = frag.get("jt") || "";
      const pub = frag.get("pub") || "";
      if (!INVITE_TOKEN_RE.test(jt) || !PUB_B64U_RE.test(pub)) return null;
      return {
        roomId: m[1],
        joinToken: jt,
        hostPubB64u: pub,
        passphraseHint: frag.get("p") === "1",
      };
    } catch (_) {
      return null;
    }
  }

  function buildInviteUrl({ origin, roomId, joinToken, hostPubB64u, passphraseRequired }) {
    const frag = new URLSearchParams({ jt: joinToken, pub: hostPubB64u });
    if (passphraseRequired) frag.set("p", "1");
    return `${origin}/r/${encodeURIComponent(roomId)}#${frag.toString()}`;
  }

  function defaultSleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function createClient(options) {
    const opts = options || {};
    const getFetch = () => opts.fetchImpl || globalThis.fetch;
    const sleep = opts.sleepImpl || defaultSleep;

    return {
      async createRoom({ ttlSeconds, hostPubFp, passphraseRequired, signal }) {
        const res = await getFetch()("/api/rooms", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            ttl_seconds: ttlSeconds,
            host_pub_fp: hostPubFp,
            passphrase_required: Boolean(passphraseRequired),
          }),
          signal,
        });
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async fetchRoomMeta({ roomId, joinToken, signal }) {
        const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}/meta`, {
          method: "GET",
          headers: { "X-Chat-Token": joinToken },
          signal,
        });
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async joinRoom({ roomId, joinToken, guestPubB64u, signal }) {
        const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}/join`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Chat-Token": joinToken,
          },
          body: JSON.stringify({ guest_pub: guestPubB64u }),
          signal,
        });
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async pollRoom({ roomId, authToken, ackSeq, signal }) {
        const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}/poll`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Chat-Token": authToken,
          },
          body: JSON.stringify({ ack_seq: ackSeq }),
          signal,
        });
        if (res.status === 404 || !res.ok) {
          return { ok: res.ok, status: res.status, data: {} };
        }
        const data = await readJsonSafe(res);
        return { ok: true, status: res.status, data };
      },

      async sendEncryptedMessage({ roomId, authToken, payload, signal }) {
        const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}/messages`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Chat-Token": authToken,
          },
          body: JSON.stringify(payload),
          signal,
        });
        if (res.status === 404) {
          return { ok: false, status: 404, data: {} };
        }
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async registerShortCode({ roomId, authToken, lookupId, payload, iv, signal }) {
        const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}/short-code`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-Chat-Token": authToken,
          },
          body: JSON.stringify({ lookup_id: lookupId, payload, iv }),
          signal,
        });
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async lookupShortCode({ lookupId, signal }) {
        const res = await getFetch()("/api/codes/lookup", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ lookup_id: lookupId }),
          signal,
        });
        const data = await readJsonSafe(res);
        return { ok: res.ok, status: res.status, data };
      },

      async burnRoomWithRetry({ roomId, authToken, maxAttempts = 3 }) {
        let confirmed = false;
        const attempts = Math.max(1, Math.floor(Number(maxAttempts) || 3));
        for (let attempt = 0; attempt < attempts; attempt++) {
          try {
            const res = await getFetch()(`/api/rooms/${encodeURIComponent(roomId)}`, {
              method: "DELETE",
              headers: { "X-Chat-Token": authToken },
              keepalive: true,
            });
            if (res.ok || res.status === 404) {
              confirmed = true;
              break;
            }
            if (res.status !== 409 && res.status !== 429 && res.status < 500) {
              break;
            }
          } catch (_) {
            // Retry transiently
          }
          if (attempt + 1 < attempts) {
            await sleep(150 * (attempt + 1));
          }
        }
        return { confirmed };
      },
    };
  }

  const defaultClient = createClient();

  const TunnelApi = {
    ROOM_ID_RE,
    INVITE_TOKEN_RE,
    PUB_B64U_RE,
    MAX_PLAINTEXT_BYTES,
    MAX_TOTAL_PLAINTEXT_BYTES,
    MAX_IMAGE_BYTES,
    measureEncodedPayloadBytes,
    readJsonSafe,
    parseInviteUrl,
    buildInviteUrl,
    createClient,
    createRoom: defaultClient.createRoom.bind(defaultClient),
    fetchRoomMeta: defaultClient.fetchRoomMeta.bind(defaultClient),
    joinRoom: defaultClient.joinRoom.bind(defaultClient),
    pollRoom: defaultClient.pollRoom.bind(defaultClient),
    sendEncryptedMessage: defaultClient.sendEncryptedMessage.bind(defaultClient),
    registerShortCode: defaultClient.registerShortCode.bind(defaultClient),
    lookupShortCode: defaultClient.lookupShortCode.bind(defaultClient),
    burnRoomWithRetry: defaultClient.burnRoomWithRetry.bind(defaultClient),
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = TunnelApi;
  } else {
    root.TunnelApi = TunnelApi;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
