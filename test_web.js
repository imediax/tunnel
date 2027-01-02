const assert = require("assert");
const fs = require("fs");
const path = require("path");

const WORDLIST = require("./static/wordlist.js");
const TunnelCrypto = require("./static/crypto.js");
const TunnelShortCode = require("./static/shortcode.js");
const BurnBinQR = require("./static/qr.js");
const TunnelApi = require("./static/api.js");
const TunnelNotifications = require("./static/notifications.js");
const TunnelUi = require("./static/ui.js");

async function expectErrorCode(promise, expectedCode, label) {
  let caught = null;
  try {
    await promise;
  } catch (err) {
    caught = err;
  }
  assert.ok(caught, `Expected error (${expectedCode}) for ${label}, but succeeded`);
  assert.strictEqual(caught.code, expectedCode, `Expected ${expectedCode} for ${label}, got ${caught.code}`);
}

function makeMockAudioContext() {
  const events = { created: 0, resumed: 0, started: 0, stopped: 0, closed: 0, freqs: [] };
  class MockAudioContext {
    constructor() {
      events.created++;
      this.state = "suspended";
      this.currentTime = 1.0;
      this.destination = { kind: "dest" };
    }
    resume() {
      events.resumed++;
      this.state = "running";
      return Promise.resolve();
    }
    close() {
      events.closed++;
      this.state = "closed";
      return Promise.resolve();
    }
    createOscillator() {
      return {
        type: "",
        frequency: {
          setValueAtTime(v) {
            events.freqs.push(v);
          },
        },
        connect() {},
        start() {
          events.started++;
        },
        stop() {
          events.stopped++;
        },
      };
    }
    createGain() {
      return {
        gain: {
          setValueAtTime() {},
          exponentialRampToValueAtTime() {},
        },
        connect() {},
      };
    }
  }
  return { MockAudioContext, events };
}

function makeMockNotificationCtor(initialPermission = "default", nextPermission = "granted") {
  const state = {
    requestCount: 0,
    created: [],
    throwTypeError: false,
  };
  class MockNotification {
    constructor(title, options) {
      if (state.throwTypeError) {
        throw new TypeError("Illegal constructor");
      }
      this.title = title;
      this.options = options;
      this.closed = false;
      this.onclick = null;
      this.onclose = null;
      state.created.push(this);
    }
    close() {
      this.closed = true;
      if (this.onclose) this.onclose();
    }
  }
  MockNotification.permission = initialPermission;
  MockNotification.requestPermission = async () => {
    state.requestCount++;
    MockNotification.permission = nextPermission;
    return nextPermission;
  };
  return { MockNotification, state };
}

async function runApiTests(roomId, hostPubB64u) {
  console.log("Running Tunnel API & invite helper tests...");

  const origin = "https://tunnel.example.com";
  const jt = "J".repeat(43);
  const built = TunnelApi.buildInviteUrl({
    origin,
    roomId,
    joinToken: jt,
    hostPubB64u,
    passphraseRequired: true,
  });
  const parsed = TunnelApi.parseInviteUrl(built, origin);
  assert.deepStrictEqual(parsed, {
    roomId,
    joinToken: jt,
    hostPubB64u,
    passphraseHint: true,
  });

  const builtNoPass = TunnelApi.buildInviteUrl({
    origin,
    roomId,
    joinToken: jt,
    hostPubB64u,
    passphraseRequired: false,
  });
  assert.strictEqual(TunnelApi.parseInviteUrl(builtNoPass, origin).passphraseHint, false);

  // Reject unsafe/malformed invite URLs
  assert.strictEqual(TunnelApi.parseInviteUrl(`https://evil.example.com/r/${roomId}#jt=${jt}&pub=${hostPubB64u}`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl(`${origin}/r/${roomId}?leak=1#jt=${jt}&pub=${hostPubB64u}`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl(`${origin}/r/__reserved123__#jt=${jt}&pub=${hostPubB64u}`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl(`${origin}/r/short#jt=${jt}&pub=${hostPubB64u}`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl(`${origin}/r/${roomId}#jt=bad&pub=${hostPubB64u}`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl(`${origin}/r/${roomId}#jt=${jt}&pub=bad`, origin), null);
  assert.strictEqual(TunnelApi.parseInviteUrl("javascript:alert(1)", origin), null);

  // readJsonSafe
  assert.deepStrictEqual(await TunnelApi.readJsonSafe({ text: async () => '{"ok":true}' }), { ok: true });
  assert.deepStrictEqual(await TunnelApi.readJsonSafe({ text: async () => "" }), {});
  assert.deepStrictEqual(await TunnelApi.readJsonSafe({ text: async () => "not-json" }), {});

  // UTF-8/JSON encoded payload byte guard
  assert.ok(TunnelApi.measureEncodedPayloadBytes("hello") < TunnelApi.MAX_PLAINTEXT_BYTES);
  assert.ok(TunnelApi.measureEncodedPayloadBytes("\u4e2d".repeat(16000)) > TunnelApi.MAX_PLAINTEXT_BYTES);

  // createClient methods
  const calls = [];
  const client = TunnelApi.createClient({
    fetchImpl: async (url, init) => {
      calls.push({ url, init });
      if (url === "/api/rooms") {
        return { ok: true, status: 201, text: async () => JSON.stringify({ room_id: roomId }) };
      }
      if (url.endsWith("/meta")) {
        return { ok: true, status: 200, text: async () => JSON.stringify({ status: "waiting" }) };
      }
      if (url.endsWith("/join")) {
        return { ok: true, status: 200, text: async () => JSON.stringify({ guest_token: "g".repeat(43) }) };
      }
      if (url.endsWith("/poll")) {
        return { ok: false, status: 404, text: async () => "" };
      }
      if (url.endsWith("/messages")) {
        return { ok: true, status: 200, text: async () => JSON.stringify({ seq: 1 }) };
      }
      throw new Error(`Unexpected URL: ${url}`);
    },
    sleepImpl: async () => {},
  });

  assert.strictEqual((await client.createRoom({ ttlSeconds: 900, hostPubFp: "a".repeat(64), passphraseRequired: true })).status, 201);
  assert.strictEqual((await client.fetchRoomMeta({ roomId, joinToken: jt })).data.status, "waiting");
  assert.strictEqual((await client.joinRoom({ roomId, joinToken: jt, guestPubB64u: hostPubB64u })).ok, true);
  assert.strictEqual((await client.pollRoom({ roomId, authToken: "tok", ackSeq: 0 })).status, 404);
  assert.strictEqual((await client.sendEncryptedMessage({ roomId, authToken: "tok", payload: { seq: 1 } })).ok, true);
  assert.strictEqual(calls[0].init.method, "POST");
  assert.strictEqual(calls[1].init.headers["X-Chat-Token"], jt);

  // burnRoomWithRetry behavior
  const burnStatuses = [503, 429, 200];
  let burnIdx = 0;
  let sleeps = [];
  const retryClient = TunnelApi.createClient({
    fetchImpl: async (url, init) => {
      assert.strictEqual(init.method, "DELETE");
      assert.strictEqual(init.keepalive, true);
      assert.strictEqual(init.headers["X-Chat-Token"], "burn-tok");
      const status = burnStatuses[burnIdx++];
      return { ok: status >= 200 && status < 300, status, text: async () => "" };
    },
    sleepImpl: async (ms) => {
      sleeps.push(ms);
    },
  });
  assert.deepStrictEqual(await retryClient.burnRoomWithRetry({ roomId, authToken: "burn-tok" }), { confirmed: true });
  assert.strictEqual(burnIdx, 3);
  assert.deepStrictEqual(sleeps, [150, 300]);

  let authFailCount = 0;
  const authFailClient = TunnelApi.createClient({
    fetchImpl: async () => {
      authFailCount++;
      return { ok: false, status: 403, text: async () => "" };
    },
    sleepImpl: async () => {},
  });
  assert.deepStrictEqual(await authFailClient.burnRoomWithRetry({ roomId, authToken: "wrong" }), { confirmed: false });
  assert.strictEqual(authFailCount, 1);

  console.log("  [ok] API invite validation, client wrappers & burn retry");
}

async function runNotificationTests() {
  console.log("Running Tunnel zero-knowledge notification tests...");

  const baseTitle = "Tunnel — Paired Anonymous Burn Chat";
  assert.strictEqual(TunnelNotifications.formatTitle(baseTitle, 0), baseTitle);
  assert.strictEqual(TunnelNotifications.formatTitle(baseTitle, -3), baseTitle);
  assert.strictEqual(TunnelNotifications.formatTitle(baseTitle, NaN), baseTitle);
  assert.strictEqual(TunnelNotifications.formatTitle(baseTitle, 4), `(4) ${baseTitle}`);

  const msgPayload = TunnelNotifications.buildNotificationPayload("message", "SECRET_PLAINTEXT", "room-secret");
  assert.deepStrictEqual(msgPayload, {
    title: "Tunnel",
    options: {
      body: "New encrypted message",
      tag: "tunnel-alert",
      icon: "/static/icon.svg",
      silent: true,
    },
  });
  const pairPayload = TunnelNotifications.buildNotificationPayload("paired", "room-secret");
  assert.strictEqual(pairPayload.options.body, "Peer joined your private room");
  assert.strictEqual(pairPayload.options.tag, "tunnel-alert");
  assert.strictEqual(TunnelNotifications.buildNotificationPayload("SECRET_PLAINTEXT"), null);
  assert.strictEqual(TunnelNotifications.buildNotificationPayload("toString"), null);

  // Controller tests: permission never requested on init
  const doc = { title: baseTitle, hidden: true };
  let focusedCount = 0;
  const win = { focus() { focusedCount++; } };
  const notifMock = makeMockNotificationCtor("default", "granted");
  const audioMock = makeMockAudioContext();

  const ctrl = TunnelNotifications.createController({
    document: doc,
    window: win,
    Notification: notifMock.MockNotification,
    navigator: null,
    AudioContext: audioMock.MockAudioContext,
    baseTitle,
  });

  assert.strictEqual(notifMock.state.requestCount, 0);
  assert.strictEqual(audioMock.events.created, 0);
  assert.strictEqual(ctrl.getState().notificationsEnabled, false);
  assert.strictEqual(ctrl.getState().soundEnabled, false);

  // While disabled, hidden messages still update unread count in title without firing OS alert or chime
  const canaryText = "CANARY_PLAINTEXT_DO_NOT_LEAK";
  const canaryRoom = "CANARY_ROOM_ID_99999";
  const canaryTok = "CANARY_TOKEN_SECRET";
  ctrl.notifyEvent("message", 2, canaryText, canaryRoom, canaryTok);
  assert.strictEqual(doc.title, `(2) ${baseTitle}`);
  assert.strictEqual(notifMock.state.created.length, 0);
  assert.strictEqual(audioMock.events.started, 0);

  // Clear unread resets title
  ctrl.clearUnread();
  assert.strictEqual(doc.title, baseTitle);
  assert.strictEqual(ctrl.getState().unreadCount, 0);

  // Opt-in notifications requests permission ONLY on toggle click
  const enabledState = await ctrl.toggleNotifications();
  assert.strictEqual(notifMock.state.requestCount, 1);
  assert.strictEqual(enabledState.notificationsEnabled, true);

  // Opt-in sound lazily creates AudioContext and plays preview chime
  const soundOn = ctrl.toggleSound();
  assert.strictEqual(soundOn.soundEnabled, true);
  assert.strictEqual(audioMock.events.created, 1);
  assert.strictEqual(audioMock.events.started, 1);

  // Hidden batch of 3 messages increments title by 3, fires 1 generic notification & 1 chime
  ctrl.notifyEvent("message", 3, canaryText, canaryRoom, canaryTok);
  assert.strictEqual(doc.title, `(3) ${baseTitle}`);
  assert.strictEqual(notifMock.state.created.length, 1);
  assert.strictEqual(audioMock.events.started, 2);

  const n1 = notifMock.state.created[0];
  const serialized = JSON.stringify({ title: n1.title, options: n1.options, docTitle: doc.title });
  assert.ok(!serialized.includes(canaryText), "Notification leaked message plaintext!");
  assert.ok(!serialized.includes(canaryRoom), "Notification leaked room ID!");
  assert.ok(!serialized.includes(canaryTok), "Notification leaked auth token!");
  assert.strictEqual(n1.title, "Tunnel");
  assert.strictEqual(n1.options.body, "New encrypted message");
  assert.strictEqual(n1.options.tag, "tunnel-alert");

  // Notification onclick focuses window, clears unread title, closes notification
  n1.onclick();
  assert.strictEqual(focusedCount, 1);
  assert.strictEqual(doc.title, baseTitle);
  assert.strictEqual(n1.closed, true);

  // Pairing while hidden fires generic paired alert without incrementing unread count
  ctrl.notifyEvent("paired", 1, canaryRoom);
  assert.strictEqual(doc.title, baseTitle);
  assert.strictEqual(ctrl.getState().unreadCount, 0);
  const n2 = notifMock.state.created[1];
  assert.strictEqual(n2.options.body, "Peer joined your private room");
  assert.ok(!JSON.stringify(n2.options).includes(canaryRoom));

  // reset() (burn) closes active OS notification
  ctrl.reset();
  assert.strictEqual(n2.closed, true);

  // Visible tab does not increment unread count or fire OS notification, chime still plays if opted in
  doc.hidden = false;
  ctrl.notifyEvent("message", 1);
  assert.strictEqual(doc.title, baseTitle);
  assert.strictEqual(notifMock.state.created.length, 2);
  assert.strictEqual(audioMock.events.started, 4);

  // Denied permission blocks opt-in
  const deniedMock = makeMockNotificationCtor("default", "denied");
  const deniedCtrl = TunnelNotifications.createController({
    document: { title: baseTitle, hidden: true },
    window: {},
    Notification: deniedMock.MockNotification,
    navigator: null,
    AudioContext: null,
  });
  const deniedSt = await deniedCtrl.toggleNotifications();
  assert.strictEqual(deniedSt.permission, "denied");
  assert.strictEqual(deniedSt.notificationsEnabled, false);
  assert.strictEqual(deniedSt.audioSupported, false);
  assert.strictEqual(deniedCtrl.toggleSound().soundEnabled, false);

  // Unsupported Notification API
  const unsupCtrl = TunnelNotifications.createController({
    document: { title: baseTitle, hidden: true },
    window: {},
    Notification: null,
    navigator: null,
    AudioContext: null,
  });
  assert.strictEqual(unsupCtrl.getState().supported, false);
  assert.strictEqual((await unsupCtrl.toggleNotifications()).notificationsEnabled, false);

  // Mobile SW fallback & epoch guard against stale notification after burn
  const swNotifMock = makeMockNotificationCtor("granted", "granted");
  swNotifMock.state.throwTypeError = true;
  const swShown = [];
  let swClosed = false;
  let resolveReady;
  const swReady = new Promise((r) => {
    resolveReady = r;
  });
  const swDoc = { title: baseTitle, hidden: true };
  const swCtrl = TunnelNotifications.createController({
    document: swDoc,
    window: {},
    Notification: swNotifMock.MockNotification,
    navigator: { serviceWorker: { ready: swReady } },
    AudioContext: null,
  });
  await swCtrl.toggleNotifications();
  swCtrl.notifyEvent("message", 1);
  swCtrl.reset(); // burn BEFORE SW ready resolves
  resolveReady({
    showNotification: async (t, o) => {
      swShown.push({ t, o });
    },
    getNotifications: async () => [{ close() { swClosed = true; } }],
  });
  await new Promise((r) => setTimeout(r, 10));
  assert.strictEqual(swShown.length, 0, "Stale SW notification must not fire after burn");

  // Fresh SW notification closes on clearUnread
  swCtrl.notifyEvent("message", 1);
  await new Promise((r) => setTimeout(r, 10));
  assert.strictEqual(swShown.length, 1);
  assert.strictEqual(swShown[0].o.body, "New encrypted message");
  swCtrl.clearUnread();
  await new Promise((r) => setTimeout(r, 10));
  assert.strictEqual(swClosed, true);

  // Active SW controller prefers registration.showNotification() even when new Notification() works
  const prefNotifMock = makeMockNotificationCtor("granted", "granted");
  const prefShown = [];
  const prefCtrl = TunnelNotifications.createController({
    document: { title: baseTitle, hidden: true },
    window: {},
    Notification: prefNotifMock.MockNotification,
    navigator: {
      serviceWorker: {
        controller: {},
        ready: Promise.resolve({
          showNotification: async (t, o) => prefShown.push({ t, o }),
          getNotifications: async () => [],
        }),
      },
    },
    AudioContext: null,
  });
  await prefCtrl.toggleNotifications();
  prefCtrl.notifyEvent("message", 1);
  await new Promise((r) => setTimeout(r, 10));
  assert.strictEqual(prefNotifMock.state.created.length, 0);
  assert.strictEqual(prefShown.length, 1);
  assert.strictEqual(prefShown[0].o.tag, "tunnel-alert");

  // dispose closes AudioContext and stops alerts
  ctrl.dispose();
  assert.strictEqual(audioMock.events.closed, 1);
  doc.hidden = true;
  ctrl.notifyEvent("message", 1);
  assert.strictEqual(doc.title, baseTitle);

  console.log("  [ok] zero-knowledge notifications, title badge, SW fallback & Web Audio chime");
}

function runUiHelperTests() {
  console.log("Running Tunnel UI helper tests...");

  assert.strictEqual(TunnelUi.formatRemainingMs(0), "00:00");
  assert.strictEqual(TunnelUi.formatRemainingMs(-500), "00:00");
  assert.strictEqual(TunnelUi.formatRemainingMs(61_000), "01:01");
  assert.strictEqual(TunnelUi.formatRemainingMs(3_660_000), "1h 01m");

  const validTime = TunnelUi.formatMessageTime(1700000000000, 1700000000000);
  assert.strictEqual(TunnelUi.formatMessageTime(NaN, 1700000000000), validTime);
  assert.strictEqual(TunnelUi.formatMessageTime(1e20, 1700000000000), validTime);
  assert.strictEqual(TunnelUi.formatMessageTime(-100, 1700000000000), validTime);
  assert.ok(!validTime.includes("Invalid"), "Timestamp formatting must never produce Invalid Date");

  // OS sleep guard: monotonic clock paused at +10s while wall clock jumped +3700s -> expired
  const exp = TunnelUi.computeExpiryState(10_000 + 3600, 10_000, 1000, 1_000_000);
  assert.strictEqual(TunnelUi.remainingRoomMs(exp, 11_000, 1_010_000), 3_590_000);
  assert.ok(TunnelUi.remainingRoomMs(exp, 11_000, 1_000_000 + 3_700_000) <= 0);

  // Server clock skew: room created with server_time ahead of local clock still keeps full TTL
  const skewed = TunnelUi.computeExpiryState(50_000 + 900, 50_000, 2000, 1_000_000);
  assert.strictEqual(TunnelUi.remainingRoomMs(skewed, 2000, 1_000_000), 900_000);

  // Explicit vanishAtMs preservation when replaying messages across room switches
  const makeFakeEl = (tag) => {
    const el = {
      tagName: String(tag || "div").toUpperCase(),
      className: "",
      textContent: "",
      dataset: {},
      children: [],
      isConnected: true,
      scrollTop: 0,
      scrollHeight: 100,
      appendChild(child) {
        this.children.push(child);
        return child;
      },
      remove() {
        this.isConnected = false;
      },
      querySelector() {
        return null;
      },
    };
    return el;
  };
  const origDoc = global.document;
  global.document = {
    createElement: makeFakeEl,
    hidden: false,
    hasFocus: () => true,
  };
  try {
    const messagesList = makeFakeEl("div");
    const helper = TunnelUi.createViewHelper({ messagesList }, null);

    // 1. Deferred unread message (vanishAtMs === null) stays "burns when read" even while focused
    helper.appendMessageBubble({
      text: "Deferred secret",
      ts: 1700000000000,
      isMe: false,
      seq: 1,
      vanishSec: 30,
      vanishAtMs: null,
    });
    const deferredVanishSpan = messagesList.children[0].children[0].children[1].children[1];
    assert.strictEqual(deferredVanishSpan.textContent, "burns when read");

    // 2. Armed message with explicit future vanishAtMs keeps its remaining countdown
    const now = Date.now();
    helper.appendMessageBubble({
      text: "Armed secret",
      ts: now,
      isMe: false,
      seq: 2,
      vanishSec: 30,
      vanishAtMs: now + 12_000,
    });
    const armedVanishSpan = messagesList.children[1].children[0].children[1].children[1];
    const match = /^burns in (\d+)s$/.exec(armedVanishSpan.textContent);
    assert.ok(match, `Expected countdown text, got: ${armedVanishSpan.textContent}`);
    const secs = Number(match[1]);
    assert.ok(secs >= 10 && secs <= 13, `Expected preserved ~12s countdown, got: ${secs}s`);

    helper.clearVanishQueue();
  } finally {
    global.document = origDoc;
  }

  // Shared MAX_IMAGE_DIM and header-level JPEG/WebP decompression-bomb protection before createImageBitmap
  assert.strictEqual(TunnelUi.MAX_IMAGE_DIM, TunnelCrypto.MAX_IMAGE_DIM);
  assert.strictEqual(TunnelUi.MAX_IMAGE_DIM, 4096);

  const makeJpegHeader = (w, h, marker = 0xc0) =>
    new Uint8Array([
      0xff, 0xd8, // SOI
      0xff, 0xe0, 0x00, 0x04, 0x00, 0x00, // minimal APP0 segment (skipped)
      0xff, marker, 0x00, 0x0b, 0x08, // SOF0/SOF2 len=11, precision=8
      (h >> 8) & 0xff, h & 0xff,
      (w >> 8) & 0xff, w & 0xff,
      0x01, 0x01, 0x11, 0x00,
    ]);

  const makeWebpVp8 = (w, h) => {
    const out = new Uint8Array(30);
    out.set([0x52, 0x49, 0x46, 0x46, 22, 0, 0, 0, 0x57, 0x45, 0x42, 0x50], 0); // RIFF + WEBP
    out.set([0x56, 0x50, 0x38, 0x20, 10, 0, 0, 0], 12); // VP8  chunk (10 bytes)
    out.set([0x00, 0x00, 0x00, 0x9d, 0x01, 0x2a, w & 0xff, (w >> 8) & 0x3f, h & 0xff, (h >> 8) & 0x3f], 20);
    return out;
  };

  const makeWebpVp8l = (w, h) => {
    const out = new Uint8Array(26);
    out.set([0x52, 0x49, 0x46, 0x46, 18, 0, 0, 0, 0x57, 0x45, 0x42, 0x50], 0);
    out.set([0x56, 0x50, 0x38, 0x4c, 5, 0, 0, 0], 12); // VP8L chunk (5 bytes, padded to 6)
    const bits = (((w - 1) & 0x3fff) | (((h - 1) & 0x3fff) << 14)) >>> 0;
    out.set([0x2f, bits & 0xff, (bits >>> 8) & 0xff, (bits >>> 16) & 0xff, (bits >>> 24) & 0xff, 0], 20);
    return out;
  };

  const makeWebpVp8x = (w, h) => {
    const out = new Uint8Array(30);
    out.set([0x52, 0x49, 0x46, 0x46, 22, 0, 0, 0, 0x57, 0x45, 0x42, 0x50], 0);
    out.set([0x56, 0x50, 0x38, 0x58, 10, 0, 0, 0], 12); // VP8X chunk (10 bytes)
    const wm1 = w - 1;
    const hm1 = h - 1;
    out.set(
      [0, 0, 0, 0, wm1 & 0xff, (wm1 >> 8) & 0xff, (wm1 >> 16) & 0xff, hm1 & 0xff, (hm1 >> 8) & 0xff, (hm1 >> 16) & 0xff],
      20
    );
    return out;
  };

  assert.deepStrictEqual(TunnelUi.validateImageHeaderDimensions(makeJpegHeader(1600, 1200, 0xc0), "image/jpeg"), {
    width: 1600,
    height: 1200,
  });
  assert.deepStrictEqual(TunnelUi.validateImageHeaderDimensions(makeJpegHeader(4096, 4096, 0xc2), "image/jpeg"), {
    width: 4096,
    height: 4096,
  });
  assert.deepStrictEqual(TunnelUi.validateImageHeaderDimensions(makeWebpVp8(1280, 720), "image/webp"), {
    width: 1280,
    height: 720,
  });
  assert.deepStrictEqual(TunnelUi.validateImageHeaderDimensions(makeWebpVp8l(2048, 1024), "image/webp"), {
    width: 2048,
    height: 1024,
  });
  assert.deepStrictEqual(TunnelUi.validateImageHeaderDimensions(makeWebpVp8x(4096, 2160), "image/webp"), {
    width: 4096,
    height: 2160,
  });

  // Malicious oversized / zero / truncated / mismatched headers must be rejected before decode
  const maliciousCases = [
    [makeJpegHeader(4097, 100), "image/jpeg", "JPEG width > MAX_IMAGE_DIM"],
    [makeJpegHeader(100, 65535), "image/jpeg", "JPEG height 65535 bomb"],
    [makeJpegHeader(0, 100), "image/jpeg", "JPEG zero width"],
    [new Uint8Array([0xff, 0xd8, 0xff, 0xc0, 0x00, 0x04]), "image/jpeg", "truncated JPEG SOF"],
    [makeWebpVp8(4097, 512), "image/webp", "WebP VP8 width > MAX_IMAGE_DIM"],
    [makeWebpVp8l(5000, 5000), "image/webp", "WebP VP8L 5000x5000 bomb"],
    [makeWebpVp8x(16000, 16000), "image/webp", "WebP VP8X 16000x16000 bomb"],
    [makeWebpVp8(800, 600), "image/jpeg", "MIME mismatch WebP as JPEG"],
    [makeJpegHeader(800, 600), "image/svg+xml", "disallowed SVG MIME"],
  ];
  for (const [bytes, mime, label] of maliciousCases) {
    assert.strictEqual(TunnelUi.validateImageHeaderDimensions(bytes, mime), null, `Expected rejection for ${label}`);
  }

  // Verify appendMessageBubble / renderImageToCanvas NEVER calls createImageBitmap for malicious dimensions
  const origDocForImg = global.document;
  const origCreateImageBitmap = global.createImageBitmap;
  let decodeCalls = 0;
  const makeImgFakeEl = (tag) => ({
    tagName: String(tag || "div").toUpperCase(),
    className: "",
    textContent: "",
    dataset: {},
    children: [],
    width: 0,
    height: 0,
    isConnected: true,
    scrollTop: 0,
    scrollHeight: 100,
    setAttribute() {},
    addEventListener() {},
    getContext() {
      return { clearRect() {}, drawImage() {} };
    },
    appendChild(child) {
      this.children.push(child);
      return child;
    },
    remove() {
      this.isConnected = false;
    },
    querySelector() {
      return null;
    },
  });
  global.document = { createElement: makeImgFakeEl, hidden: false, hasFocus: () => true };
  global.createImageBitmap = () => {
    decodeCalls++;
    return Promise.resolve({ width: 100, height: 100, close() {} });
  };
  try {
    const messagesList = makeImgFakeEl("div");
    const helper = TunnelUi.createViewHelper({ messagesList }, null);
    helper.appendMessageBubble({
      text: "bomb jpeg",
      ts: Date.now(),
      isMe: false,
      seq: 1,
      vanishSec: 0,
      image: { bytes: makeJpegHeader(12000, 12000), mime: "image/jpeg", width: 100, height: 100 },
    });
    helper.appendMessageBubble({
      text: "bomb webp",
      ts: Date.now(),
      isMe: false,
      seq: 2,
      vanishSec: 0,
      image: { bytes: makeWebpVp8x(16384, 16384), mime: "image/webp", width: 100, height: 100 },
    });
    assert.strictEqual(decodeCalls, 0, "createImageBitmap must NOT be called for oversized image headers");
    helper.appendMessageBubble({
      text: "valid webp",
      ts: Date.now(),
      isMe: false,
      seq: 3,
      vanishSec: 0,
      image: { bytes: makeWebpVp8(640, 480), mime: "image/webp", width: 640, height: 480 },
    });
    assert.strictEqual(decodeCalls, 1, "createImageBitmap should be called for valid image headers");
  } finally {
    global.document = origDocForImg;
    if (origCreateImageBitmap === undefined) {
      delete global.createImageBitmap;
    } else {
      global.createImageBitmap = origCreateImageBitmap;
    }
  }

  console.log("  [ok] UI formatting, invalid timestamp safety, dual-clock expiry, vanishAtMs replay & header dimension guards");
}

function runStaticHygieneTests() {
  console.log("Running static CSP, SW & zero-persistence hygiene checks...");

  const indexHtml = fs.readFileSync(path.join(__dirname, "static/index.html"), "utf8");
  const swJs = fs.readFileSync(path.join(__dirname, "static/sw.js"), "utf8");
  const shortCodeJs = fs.readFileSync(path.join(__dirname, "static/shortcode.js"), "utf8");
  const apiJs = fs.readFileSync(path.join(__dirname, "static/api.js"), "utf8");
  const notifJs = fs.readFileSync(path.join(__dirname, "static/notifications.js"), "utf8");
  const uiJs = fs.readFileSync(path.join(__dirname, "static/ui.js"), "utf8");
  const chatJs = fs.readFileSync(path.join(__dirname, "static/chat.js"), "utf8");
  const qrJs = fs.readFileSync(path.join(__dirname, "static/qr.js"), "utf8");
  const styleCss = fs.readFileSync(path.join(__dirname, "static/style.css"), "utf8");

  // SW cache version, required precache list, same-origin basic check & notificationclick
  assert.ok(swJs.includes('"tunnel-shell-v2"'), "sw.js must use tunnel-shell-v2");
  assert.ok(swJs.includes("STATIC_ASSET_SET.has(url.pathname)"), "sw.js must enforce STATIC_ASSET_SET allowlist");
  assert.ok(swJs.includes('resp.type === "basic"'), "sw.js must only cache basic same-origin responses");
  assert.ok(swJs.includes("event.waitUntil(cacheWrite)"), "sw.js must waitUntil cache writes");
  for (const asset of [
    "/static/style.css",
    "/static/contact-link.css",
    "/static/wordlist.js",
    "/static/qr.js",
    "/static/crypto.js",
    "/static/shortcode.js",
    "/static/api.js",
    "/static/notifications.js",
    "/static/ui.js",
    "/static/chat.js",
    "/static/icon.svg",
    "/manifest.webmanifest",
  ]) {
    assert.ok(swJs.includes(`"${asset}"`), `sw.js missing precache asset: ${asset}`);
  }
  assert.ok(swJs.includes('"notificationclick"'), "sw.js must handle notificationclick");

  // Strict CSP & accessibility compliance in index.html, qr.js, style.css
  const scriptTags = indexHtml.match(/<script\b[^>]*>/gi) || [];
  assert.ok(scriptTags.length >= 8, "Expected modular deferred script tags");
  for (const tag of scriptTags) {
    assert.ok(/\bdefer\b/i.test(tag), `Script tag must use defer: ${tag}`);
    assert.ok(/\bsrc="\/static\/[a-z]+\.js"/i.test(tag), `Script must be same-origin /static/*.js: ${tag}`);
  }
  assert.ok(!/\son[a-z]+\s*=/i.test(indexHtml), "index.html must not contain inline event handlers");
  assert.ok(!/\bstyle\s*=/i.test(indexHtml), "index.html must not contain inline style attributes");
  assert.ok(!/<style\b/i.test(indexHtml), "index.html must not contain inline style tags");
  assert.ok(!/(?:src|href)="https?:\/\//i.test(indexHtml), "index.html must not load external origins");
  assert.ok(indexHtml.includes('role="log"'), "messages list must expose role=log");
  assert.ok(indexHtml.includes('aria-labelledby="safety-dialog-title"'), "safety dialog must have aria-labelledby");
  assert.ok(indexHtml.includes('id="attach-photo-btn"') && indexHtml.includes('id="photo-dialog"'), "index.html must expose photo attach & lightbox controls");
  assert.ok(indexHtml.includes('closedby="any"'), "dialogs should support native light-dismiss via closedby=any");
  assert.ok(indexHtml.includes('id="notify-toggle-btn"') && indexHtml.includes('id="sound-toggle-btn"'));
  assert.ok(
    indexHtml.includes('id="rooms-strip"') &&
      indexHtml.includes('id="rooms-tabs"') &&
      indexHtml.includes('id="new-room-tab-btn"') &&
      indexHtml.includes('id="panic-burn-all-btn"'),
    "index.html must expose multi-chat strip and Panic Burn All controls"
  );
  assert.ok(qrJs.includes("QR code for Tunnel invite link") && !qrJs.includes("BurnBin secret link"));
  assert.ok(styleCss.includes("image-rendering: pixelated;"));

  // Key chat.js/ui.js resilience & privacy guards
  assert.ok(chatJs.includes("MAX_CONCURRENT_ROOMS = 5"), "chat.js must enforce MAX_CONCURRENT_ROOMS = 5");
  assert.ok(chatJs.includes("MAX_IMAGES_PER_ROOM = 20"), "chat.js must enforce MAX_IMAGES_PER_ROOM = 20");
  assert.ok(chatJs.includes("updateRoomsStripTimers"), "chat.js must update room tab timers in place");
  assert.ok(chatJs.includes("burnAllRooms"), "chat.js must expose Panic Burn All handler");
  assert.ok(uiJs.includes("armPendingVanishTimers"), "ui.js must defer vanish timers until read");
  assert.ok(uiJs.includes("isPageHiddenOrUnfocused"), "ui.js must defer vanish timers when hidden or unfocused");
  assert.ok(uiJs.includes("bubbleCount"), "ui.js must track bubbleCount without scanning all bubbles");
  assert.ok(uiJs.includes("validateImageHeaderDimensions"), "ui.js must validate JPEG/WebP dimensions before decode");
  assert.ok(uiJs.includes("remainingRoomMs"), "ui.js must guard OS sleep expiry via wall+monotonic clock");
  assert.ok(chatJs.includes('"pageshow"'), "chat.js must clear state on bfcache restore");
  assert.ok(chatJs.includes("status === 401 || status === 403"), "chat.js must wipe session on 401/403");
  assert.ok(chatJs.includes("isComposing || e.keyCode === 229"), "chat.js must guard IME composition on Enter");
  assert.ok(chatJs.includes("hasPendingAckBurn"), "chat.js must preserve 200ms ack-burn poll across visibilitychange");
  assert.ok(chatJs.includes("consecutiveDecryptErrors >= 3"), "chat.js must halt polling after 3 decrypt errors");
  assert.ok(chatJs.includes("isCreating") && chatJs.includes("isJoining") && chatJs.includes("isLookingUp"));

  // Zero persistence & zero dangerous sinks across JS modules (strip comments first)
  const stripComments = (src) => src.replace(/\/\*[\s\S]*?\*\//g, "").replace(/\/\/.*$/gm, "");
  for (const [name, src] of [
    ["shortcode.js", shortCodeJs],
    ["api.js", apiJs],
    ["notifications.js", notifJs],
    ["ui.js", uiJs],
    ["chat.js", chatJs],
  ]) {
    const code = stripComments(src);
    assert.ok(!/\b(?:localStorage|sessionStorage|indexedDB)\b/.test(code), `${name} must not use browser storage`);
    assert.ok(!/\.innerHTML\b/.test(code), `${name} must not use innerHTML`);
    assert.ok(!/\beval\s*\(/.test(code), `${name} must not use eval()`);
    assert.ok(!/\bnew\s+Function\b/.test(code), `${name} must not use new Function`);
  }

  console.log("  [ok] sw.js tunnel-shell-v2, strict CSP, a11y, deferred scripts & zero-persistence checks");
}

async function runShortCodeTests(roomId, hostPubB64u) {
  console.log("Running Tunnel short pairing code v2 tests...");
  const code = TunnelShortCode.generateShortCode();
  assert.strictEqual(code.length, 10);
  assert.ok(/^[2-9A-HJ-KM-NP-Z]{10}$/.test(code));
  assert.strictEqual(TunnelShortCode.normalizeShortCode("  k7p4m - 9x2nq "), "K7P4M9X2NQ");
  assert.strictEqual(TunnelShortCode.formatShortCode("k7p4m9x2nq"), "K7P4M-9X2NQ");
  for (const bad of ["0123456789", "OOOOOOOOOO", "IIIIIIIIII", "LLLLLLLLLL", "K7P4M9", "K7P4M9X2NQX", ""]) {
    assert.strictEqual(TunnelShortCode.normalizeShortCode(bad), "", `Should reject ${bad}`);
  }

  // Cross-platform deterministic v2 vector (matches ShortCodeCryptoTest.kt)
  const vecLookup = await TunnelShortCode.deriveLookupId("K7P4M-9X2NQ");
  assert.strictEqual(vecLookup, "9a6fb208f5a8b0af0ea3ee5b66b1f59f55b332f0c266e53be12eafc551fd8cd0");
  const vecDec = await TunnelShortCode.decryptBundle({
    code: "k7p4m 9x2nq",
    payload: "T2MBH5z+kiVUyB19kgHZzoOYAMGwnyHsmp+O0kS+Qsb2nYU3lITGSSVS8rTGR5Y7RLsR05uEhbcvyURtCvZMgEffSUq/B19KTliTH801QQr9encrDxBl331HSszN7sIforJhCOS/RqPl/oyfnidOK4rXlfWNPA0HP90W0ftLrbXw15TXeqaopUILoc59WosusFC/ruh/o3VO+iNO5iPX59H2HOkv/KWulzN/ikc2rKFO272N",
    iv: "tv2c:ad09154d5234f81a0d52f2ef",
  });
  assert.strictEqual(vecDec.roomId, "room_vector_tunnel_v2");
  assert.strictEqual(vecDec.joinToken, "JoinTok_Vector_1234567890");
  assert.strictEqual(vecDec.passphraseHint, true);

  const bundle = await TunnelShortCode.encryptBundle({
    code: "K7P4M-9X2NQ",
    roomId,
    joinToken: "JoinTok_1234567890_ABCDEF",
    hostPubB64u,
    passphraseRequired: true,
  });
  assert.ok(bundle.iv.startsWith("tv2c:"));
  assert.ok(/^[0-9a-f]{64}$/.test(bundle.lookupId));
  assert.ok(!bundle.payload.includes(roomId), "Bundle payload must be encrypted");

  const dec = await TunnelShortCode.decryptBundle({
    code: "k7p4m 9x2nq",
    payload: bundle.payload,
    iv: bundle.iv,
  });
  assert.strictEqual(dec.roomId, roomId);
  assert.strictEqual(dec.joinToken, "JoinTok_1234567890_ABCDEF");
  assert.strictEqual(dec.hostPubB64u, hostPubB64u);
  assert.strictEqual(dec.passphraseHint, true);
  assert.strictEqual(dec.joinedViaShortCode, true);

  let wrongCodeFailed = false;
  try {
    await TunnelShortCode.decryptBundle({ code: "Z9Y8X-7W6V5", payload: bundle.payload, iv: bundle.iv });
  } catch (_) {
    wrongCodeFailed = true;
  }
  assert.ok(wrongCodeFailed, "Wrong short code must fail decryption");

  // Legacy tv1c: bundle must be rejected
  let legacyFailed = false;
  try {
    await TunnelShortCode.decryptBundle({ code: "K7P4M-9X2NQ", payload: bundle.payload, iv: "tv1c:ad09154d5234f81a0d52f2ef" });
  } catch (_) {
    legacyFailed = true;
  }
  assert.ok(legacyFailed, "Legacy tv1c: bundle must be rejected");
  console.log("  [ok] 10-char v2 short pairing code CSPRNG, 600k PBKDF2 vector & E2EE round-trip");
}

async function runTests() {
  console.log("Running Tunnel WebCrypto & QR (tunnel-v1) tests...");

  const hostKp = await TunnelCrypto.generateKeyPair();
  const guestKp = await TunnelCrypto.generateKeyPair();
  assert.strictEqual(hostKp.pubFingerprint.length, 64);
  assert.strictEqual(
    await TunnelCrypto.computeFingerprint(hostKp.publicKeyB64u),
    hostKp.pubFingerprint
  );

  // Key extractability disabled for non-exportable session keys
  assert.strictEqual(hostKp.privateKey.extractable, false);

  const roomId = "RoomTestId1234567890";
  const hostSession = await TunnelCrypto.createRatchetSession({
    role: "host",
    roomId,
    selfPrivateKey: hostKp.privateKey,
    hostPubB64u: hostKp.publicKeyB64u,
    guestPubB64u: guestKp.publicKeyB64u,
    passphrase: "caf\u00e9-burn-pass",
    wordlist: WORDLIST,
  });
  const guestSession = await TunnelCrypto.createRatchetSession({
    role: "guest",
    roomId,
    selfPrivateKey: guestKp.privateKey,
    hostPubB64u: hostKp.publicKeyB64u,
    guestPubB64u: guestKp.publicKeyB64u,
    passphrase: "  cafe\u0301-burn-pass  ", // NFD normalizes to NFC
    wordlist: WORDLIST,
  });

  // 1. Deterministic 6-word Safety Code matches identically on both peers
  assert.strictEqual(hostSession.safetyCode, guestSession.safetyCode);
  assert.strictEqual(hostSession.safetyCode.split(" · ").length, 6);
  console.log(`  [ok] 6-word Safety Code matched: ${hostSession.safetyCode}`);

  // 2. Bidirectional forward-secret ratchet messages
  const m1 = await hostSession.encryptMessage("Hello from Host 🔥");
  const m2 = await hostSession.encryptMessage("Second message in sequence");
  const g1 = await guestSession.encryptMessage("Reply from Guest!");

  assert.strictEqual(m1.seq, 1);
  assert.strictEqual(m2.seq, 2);
  assert.strictEqual(g1.seq, 1);
  assert.ok(m1.iv.startsWith("tv1:"));

  const d1 = await guestSession.decryptMessage(m1);
  assert.strictEqual(d1.text, "Hello from Host 🔥");
  const d2 = await guestSession.decryptMessage(m2);
  assert.strictEqual(d2.text, "Second message in sequence");
  const dg1 = await hostSession.decryptMessage(g1);
  assert.strictEqual(dg1.text, "Reply from Guest!");
  console.log("  [ok] bidirectional dual-chain forward-secret tunnel-v1 ratchet");

  // 3. Replay, out-of-order & legacy v1 IV rejection
  await expectErrorCode(guestSession.decryptMessage(m1), "SEQUENCE_ERROR", "replayed message");
  await expectErrorCode(
    guestSession.decryptMessage({ seq: 5, ciphertext: m2.ciphertext, iv: m2.iv }),
    "SEQUENCE_ERROR",
    "skipped sequence"
  );
  await expectErrorCode(
    guestSession.decryptMessage({ seq: 3, ciphertext: m2.ciphertext, iv: "bc1:" + "00".repeat(12) }),
    "ENVELOPE_ERROR",
    "legacy bc1 IV rejected"
  );

  // 4. Tampered ciphertext rejected without corrupting ratchet state
  const m3 = await hostSession.encryptMessage("Intact after failed tamper");
  const tampered = { ...m3, ciphertext: "A".repeat(m3.ciphertext.length) };
  await expectErrorCode(guestSession.decryptMessage(tampered), "DECRYPT_ERROR", "tampered ciphertext");
  const d3 = await guestSession.decryptMessage(m3);
  assert.strictEqual(d3.text, "Intact after failed tamper");
  console.log("  [ok] replay/tamper rejection preserves ratchet state");

  // 5. Wrong passphrase diverges Safety Code AND fails decryption cleanly
  const badGuest = await TunnelCrypto.createRatchetSession({
    role: "guest",
    roomId,
    selfPrivateKey: guestKp.privateKey,
    hostPubB64u: hostKp.publicKeyB64u,
    guestPubB64u: guestKp.publicKeyB64u,
    passphrase: "wrong-passphrase",
    wordlist: WORDLIST,
  });
  assert.notStrictEqual(badGuest.safetyCode, hostSession.safetyCode);
  await expectErrorCode(badGuest.decryptMessage(m1), "DECRYPT_ERROR", "wrong passphrase");

  // 6. Invalid P-256 public key & self-ECDH rejection
  await expectErrorCode(
    TunnelCrypto.createRatchetSession({
      role: "host",
      roomId,
      selfPrivateKey: hostKp.privateKey,
      hostPubB64u: hostKp.publicKeyB64u,
      guestPubB64u: hostKp.publicKeyB64u,
      passphrase: "",
      wordlist: WORDLIST,
    }),
    "ENVELOPE_ERROR",
    "self-ECDH reflection rejected"
  );
  await expectErrorCode(
    TunnelCrypto.validateRawPublicKey("A".repeat(87)),
    "ENVELOPE_ERROR",
    "non-0x04 raw public key rejected"
  );
  const offCurve = new Uint8Array(65);
  offCurve[0] = 0x04;
  offCurve[1] = 1;
  offCurve[33] = 1;
  await expectErrorCode(
    TunnelCrypto.validateRawPublicKey(TunnelCrypto.buf2b64u(offCurve)),
    "ENVELOPE_ERROR",
    "off-curve P-256 public key rejected"
  );

  // 7. Oversized plaintext rejected before mutating ratchet sequence
  const seqBeforeOversize = hostSession.getSendSeq();
  await expectErrorCode(
    hostSession.encryptMessage("X".repeat(48000 + 100)),
    "PAYLOAD_TOO_LARGE",
    "oversized payload"
  );
  assert.strictEqual(hostSession.getSendSeq(), seqBeforeOversize);

  // 7b. Inline E2EE photo attachment round-trip, captionless fallback, large 512 KB bucket & magic-byte validation
  const fakeWebp = new Uint8Array(64);
  fakeWebp.set([0x52, 0x49, 0x46, 0x46, 0x38, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50, 0x38, 0x20], 0);
  const fakeJpeg = new Uint8Array(400_000);
  fakeJpeg.set([0xff, 0xd8, 0xff, 0xe0], 0);
  fakeJpeg[fakeJpeg.length - 2] = 0xff;
  fakeJpeg[fakeJpeg.length - 1] = 0xd9;

  const p1 = await hostSession.encryptMessage({
    text: "Check this out",
    image: { bytes: fakeWebp, mime: "image/webp", width: 800, height: 600 },
  });
  const dp1 = await guestSession.decryptMessage(p1);
  assert.strictEqual(dp1.text, "Check this out");
  assert.ok(dp1.image, "Expected decrypted WebP image");
  assert.strictEqual(dp1.image.mime, "image/webp");
  assert.strictEqual(dp1.image.width, 800);
  assert.strictEqual(dp1.image.height, 600);
  assert.deepStrictEqual(Array.from(dp1.image.bytes), Array.from(fakeWebp));

  // Captionless large ~400 KB JPEG fits within 720,896 pad bucket (<= 970,000 ciphertext chars) and strips fallback text
  const p2 = await hostSession.encryptMessage({
    text: "",
    image: { bytes: fakeJpeg, mime: "image/jpeg", width: 1600, height: 1200 },
  });
  assert.ok(p2.ciphertext.length <= 970_000, `Ciphertext exceeded 970,000 chars: ${p2.ciphertext.length}`);
  const dp2 = await guestSession.decryptMessage(p2);
  assert.strictEqual(dp2.text, "");
  assert.ok(dp2.image, "Expected decrypted large JPEG image");
  assert.strictEqual(dp2.image.mime, "image/jpeg");
  assert.strictEqual(dp2.image.bytes.length, fakeJpeg.length);
  assert.strictEqual(dp2.image.bytes[0], 0xff);
  assert.strictEqual(dp2.image.bytes[dp2.image.bytes.length - 1], 0xd9);

  // Reject SVG, bad magic bytes, and oversized (> 512 KiB) images without advancing send sequence
  const seqBeforeBadImg = hostSession.getSendSeq();
  await expectErrorCode(
    hostSession.encryptMessage({
      text: "svg",
      image: { bytes: new TextEncoder().encode("<svg></svg>"), mime: "image/svg+xml", width: 100, height: 100 },
    }),
    "ENVELOPE_ERROR",
    "SVG MIME rejected"
  );
  await expectErrorCode(
    hostSession.encryptMessage({
      text: "spoofed",
      image: { bytes: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0]), mime: "image/jpeg", width: 100, height: 100 },
    }),
    "ENVELOPE_ERROR",
    "PNG bytes labeled image/jpeg rejected"
  );
  const oversizeJpeg = new Uint8Array(TunnelCrypto.MAX_IMAGE_BYTES + 1);
  oversizeJpeg.set([0xff, 0xd8, 0xff], 0);
  await expectErrorCode(
    hostSession.encryptMessage({
      text: "huge",
      image: { bytes: oversizeJpeg, mime: "image/jpeg", width: 100, height: 100 },
    }),
    "PAYLOAD_TOO_LARGE",
    "oversized image (> 512 KiB) rejected"
  );
  assert.strictEqual(hostSession.getSendSeq(), seqBeforeBadImg);
  console.log("  [ok] inline E2EE photo round-trip, 720 KB bucket & magic-byte validation");

  // 8. Wipe destroys session for both encrypt and decrypt
  hostSession.wipe();
  assert.strictEqual(hostSession.isWiped(), true);
  await expectErrorCode(hostSession.encryptMessage("after wipe"), "SESSION_WIPED", "encrypt after wipe");
  await expectErrorCode(
    hostSession.decryptMessage({ seq: 2, ciphertext: "AAAA", iv: "tv1:" + "00".repeat(12) }),
    "SESSION_WIPED",
    "decrypt after wipe"
  );

  // 9. Invite QR code generation
  const inviteUrl = `https://tunnel.example.com/r/${roomId}#jt=${"J".repeat(43)}&pub=${hostKp.publicKeyB64u}`;
  const matrix = BurnBinQR.createMatrix(inviteUrl);
  assert.ok(matrix.version >= 1 && matrix.version <= 22 && matrix.grid.length === matrix.size);
  console.log("  [ok] self-ECDH, oversized guard, session wipe & QR generation");

  // Canonical base64url enforcement
  assert.deepStrictEqual(Array.from(TunnelCrypto.b64u2buf("AA")), [0]);
  for (const badB64u of ["AB", "AA=", "A+B", "A/B", "A"]) {
    assert.throws(() => TunnelCrypto.b64u2buf(badB64u), (e) => e && e.code === "ENVELOPE_ERROR");
  }

  // 10. Modular API, Notification privacy/logic, UI helpers & static hygiene checks
  await runShortCodeTests(roomId, hostKp.publicKeyB64u);
  await runApiTests(roomId, hostKp.publicKeyB64u);
  await runNotificationTests();
  runUiHelperTests();
  runStaticHygieneTests();

  console.log("All Tunnel Web JS tests passed!");
}

runTests().catch((err) => {
  console.error(err);
  process.exit(1);
});
