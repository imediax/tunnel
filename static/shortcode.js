/**
 * Tunnel Zero-Knowledge 10-Character Short Pairing Codes (`tunnel-code-v2`).
 * Crockford-style 31-char alphabet omitting ambiguous 0/O/1/I/L (~8.2e14 combinations).
 * Encrypts the invite bundle client-side so the relay only stores an opaque ciphertext
 * keyed by PBKDF2-SHA256(code, SHA-256("tunnel-code-lookup-v2|"), 600000).
 */
(function (root) {
  "use strict";

  const CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
  const CODE_LENGTH = 10;
  const CODE_RE = /^[2-9A-HJ-KM-NP-Z]{10}$/;
  const CODE_PBKDF2_ITERATIONS = 600000;
  const textEncoder = new TextEncoder();
  const textDecoder = new TextDecoder();

  function getCrypto() {
    const c = (typeof globalThis !== "undefined" && globalThis.crypto) || (root && root.crypto);
    if (!c || !c.subtle || !c.getRandomValues) {
      throw new Error("Web Crypto API unavailable.");
    }
    return c;
  }

  function getCryptoMod() {
    return (
      (typeof globalThis !== "undefined" && globalThis.TunnelCrypto) ||
      (root && root.TunnelCrypto) ||
      (typeof require === "function" ? require("./crypto.js") : null)
    );
  }

  function normalizeShortCode(raw) {
    if (typeof raw !== "string") return "";
    const cleaned = raw.toUpperCase().replace(/[\s-]+/g, "");
    return CODE_RE.test(cleaned) ? cleaned : "";
  }

  function formatShortCode(code) {
    const norm = normalizeShortCode(code);
    if (!norm) return "";
    return `${norm.slice(0, 5)}-${norm.slice(5)}`;
  }

  function generateShortCode() {
    const c = getCrypto();
    const len = CODE_ALPHABET.length; // 31
    const limit = Math.floor(256 / len) * len; // 248 (zero modulo bias)
    let out = "";
    const buf = new Uint8Array(16);
    while (out.length < CODE_LENGTH) {
      c.getRandomValues(buf);
      for (let i = 0; i < buf.length && out.length < CODE_LENGTH; i++) {
        if (buf[i] < limit) {
          out += CODE_ALPHABET[buf[i] % len];
        }
      }
    }
    buf.fill(0);
    return out;
  }

  async function sha256Bytes(bytes) {
    const c = getCrypto();
    const digest = await c.subtle.digest("SHA-256", bytes);
    return new Uint8Array(digest);
  }

  async function deriveLookupId(rawCode) {
    const code = normalizeShortCode(rawCode);
    if (!code) throw new Error("Enter a valid 10-character code (omitting 0/O/1/I/L).");
    const c = getCrypto();
    const cryptoMod = getCryptoMod();
    const salt = await sha256Bytes(textEncoder.encode("tunnel-code-lookup-v2|"));
    try {
      const baseKey = await c.subtle.importKey(
        "raw",
        textEncoder.encode(code),
        "PBKDF2",
        false,
        ["deriveBits"]
      );
      const bits = await c.subtle.deriveBits(
        {
          name: "PBKDF2",
          hash: "SHA-256",
          salt,
          iterations: CODE_PBKDF2_ITERATIONS,
        },
        baseKey,
        256
      );
      return cryptoMod.buf2hex(new Uint8Array(bits));
    } finally {
      salt.fill(0);
    }
  }

  async function deriveCodeAesKey(code, usage) {
    const c = getCrypto();
    const salt = await sha256Bytes(textEncoder.encode(`tunnel-code-enc-v2|${code}`));
    try {
      const baseKey = await c.subtle.importKey(
        "raw",
        textEncoder.encode(code),
        "PBKDF2",
        false,
        ["deriveKey"]
      );
      return await c.subtle.deriveKey(
        {
          name: "PBKDF2",
          hash: "SHA-256",
          salt,
          iterations: CODE_PBKDF2_ITERATIONS,
        },
        baseKey,
        { name: "AES-GCM", length: 256 },
        false,
        [usage]
      );
    } finally {
      salt.fill(0);
    }
  }

  async function encryptBundle({ code, roomId, joinToken, hostPubB64u, passphraseRequired }) {
    const norm = normalizeShortCode(code);
    if (!norm) throw new Error("Invalid short pairing code.");
    const c = getCrypto();
    const cryptoMod = getCryptoMod();
    const lookupId = await deriveLookupId(norm);
    const aesKey = await deriveCodeAesKey(norm, "encrypt");
    const ivBytes = new Uint8Array(12);
    c.getRandomValues(ivBytes);
    const aad = textEncoder.encode(`tunnel-code-v2|${lookupId}`);
    const plaintext = textEncoder.encode(
      JSON.stringify({
        r: String(roomId),
        jt: String(joinToken),
        pub: String(hostPubB64u),
        p: passphraseRequired ? 1 : 0,
      })
    );
    try {
      const ctBuf = await c.subtle.encrypt(
        { name: "AES-GCM", iv: ivBytes, additionalData: aad, tagLength: 128 },
        aesKey,
        plaintext
      );
      return {
        code: norm,
        displayCode: formatShortCode(norm),
        lookupId,
        payload: cryptoMod.buf2b64(new Uint8Array(ctBuf)),
        iv: `tv2c:${cryptoMod.buf2hex(ivBytes)}`,
      };
    } finally {
      plaintext.fill(0);
    }
  }

  async function decryptBundle({ code, payload, iv }) {
    const norm = normalizeShortCode(code);
    if (!norm) throw new Error("Invalid short pairing code.");
    if (typeof iv !== "string" || !iv.startsWith("tv2c:")) {
      throw new Error("Unsupported short code bundle version.");
    }
    const c = getCrypto();
    const cryptoMod = getCryptoMod();
    const lookupId = await deriveLookupId(norm);
    const ivBytes = cryptoMod.hex2buf(iv.slice(5));
    if (ivBytes.byteLength !== 12) {
      throw new Error("Invalid short code bundle IV.");
    }
    const ctBytes = cryptoMod.b642buf(payload);
    const aesKey = await deriveCodeAesKey(norm, "decrypt");
    const aad = textEncoder.encode(`tunnel-code-v2|${lookupId}`);
    let plainBuf;
    try {
      plainBuf = await c.subtle.decrypt(
        { name: "AES-GCM", iv: ivBytes, additionalData: aad, tagLength: 128 },
        aesKey,
        ctBytes
      );
    } catch (_) {
      throw new Error("Could not decrypt pairing bundle for that code.");
    }
    const plainBytes = new Uint8Array(plainBuf);
    try {
      const parsed = JSON.parse(textDecoder.decode(plainBytes));
      if (!parsed || typeof parsed !== "object") throw new Error("Malformed pairing bundle.");
      const roomId = String(parsed.r || "");
      const joinToken = String(parsed.jt || "");
      const hostPubB64u = String(parsed.pub || "");
      if (!roomId || !joinToken || !hostPubB64u) {
        throw new Error("Malformed pairing bundle.");
      }
      return {
        roomId,
        joinToken,
        hostPubB64u,
        passphraseHint: parsed.p === 1,
        joinedViaShortCode: true,
      };
    } finally {
      plainBytes.fill(0);
    }
  }

  const TunnelShortCode = {
    CODE_ALPHABET,
    CODE_LENGTH,
    CODE_RE,
    normalizeShortCode,
    formatShortCode,
    generateShortCode,
    deriveLookupId,
    encryptBundle,
    decryptBundle,
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = TunnelShortCode;
  } else {
    root.TunnelShortCode = TunnelShortCode;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
