/**
 * Tunnel Client-Side Zero-Knowledge Crypto (tunnel-v1).
 * Ephemeral ECDH P-256 + HKDF-SHA256 (transcript-bound) + Dual Forward-Secret HMAC-SHA256 Ratchets
 * + AES-256-GCM (128-bit tag, 12-byte IV, AAD) + Bucketed Length Padding + 6-Word BIP-39 SAS.
 */
(function (root) {
  "use strict";

  const PBKDF2_ITERATIONS = 600000;
  const PAD_BUCKETS = [256, 1024, 4096, 16384, 49152, 131072, 262144, 524288, 720896];
  const MAX_TEXT_PLAINTEXT_BYTES = 48000;
  const MAX_PLAINTEXT_BYTES = 720000;
  const MAX_IMAGE_BYTES = 524288; // 512 KiB compressed photo binary
  const MAX_IMAGE_DIM = 4096;
  const IMAGE_FALLBACK_TEXT = "[Photo — update Tunnel to view]";
  const ALLOWED_IMAGE_MIMES = new Set(["image/webp", "image/jpeg"]);
  const textEncoder = new TextEncoder();
  const textDecoder = new TextDecoder();

  function getCrypto() {
    const c = (typeof globalThis !== "undefined" && globalThis.crypto) || (root && root.crypto);
    if (!c || !c.subtle || !c.getRandomValues) {
      throw new Error("Web Crypto API unavailable in this environment.");
    }
    return c;
  }

  function makeCodedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
  }

  function zeroize(buf) {
    if (buf && typeof buf.fill === "function") {
      buf.fill(0);
    }
  }

  function concatBytes(...arrays) {
    const total = arrays.reduce((sum, a) => sum + a.byteLength, 0);
    const out = new Uint8Array(total);
    let offset = 0;
    for (const arr of arrays) {
      out.set(arr, offset);
      offset += arr.byteLength;
    }
    return out;
  }

  function uint32be(num) {
    const out = new Uint8Array(4);
    new DataView(out.buffer).setUint32(0, num >>> 0, false);
    return out;
  }

  function buf2hex(buf) {
    const bytes = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
  }

  function hex2buf(hex) {
    const clean = String(hex || "").trim();
    if (!clean || clean.length % 2 !== 0 || !/^[0-9a-fA-F]+$/.test(clean)) {
      throw makeCodedError("ENVELOPE_ERROR", "Invalid hex encoding.");
    }
    const out = new Uint8Array(clean.length / 2);
    for (let i = 0; i < clean.length; i += 2) {
      out[i / 2] = parseInt(clean.slice(i, i + 2), 16);
    }
    return out;
  }

  function buf2b64(buf) {
    const bytes = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
    let bin = "";
    for (let i = 0; i < bytes.length; i += 8192) {
      bin += String.fromCharCode(...bytes.subarray(i, i + 8192));
    }
    return btoa(bin);
  }

  function b642buf(b64) {
    try {
      const bin = atob(String(b64 || "").trim());
      const out = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
      return out;
    } catch (_) {
      throw makeCodedError("ENVELOPE_ERROR", "Corrupted base64 data.");
    }
  }

  function buf2b64u(buf) {
    return buf2b64(buf).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
  }

  function b64u2buf(b64u) {
    const raw = String(b64u || "").trim();
    const unpadded = raw.replace(/=+$/g, "");
    if (!unpadded || unpadded.length % 4 === 1 || !/^[A-Za-z0-9\-_]+$/.test(unpadded)) {
      throw makeCodedError("ENVELOPE_ERROR", "Invalid base64url data.");
    }
    if (raw.length !== unpadded.length && raw.length % 4 !== 0) {
      throw makeCodedError("ENVELOPE_ERROR", "Invalid base64url padding.");
    }
    const clean = unpadded.replace(/-/g, "+").replace(/_/g, "/");
    const pad = (4 - (clean.length % 4)) % 4;
    const bytes = b642buf(clean + "=".repeat(pad));
    if (buf2b64u(bytes) !== unpadded) {
      throw makeCodedError("ENVELOPE_ERROR", "Non-canonical base64url data.");
    }
    return bytes;
  }

  async function sha256(bytes) {
    const c = getCrypto();
    const digest = await c.subtle.digest("SHA-256", bytes);
    return new Uint8Array(digest);
  }

  async function hmacSha256(keyBytes, dataBytes) {
    const c = getCrypto();
    const key = await c.subtle.importKey(
      "raw",
      keyBytes,
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"]
    );
    const sig = await c.subtle.sign("HMAC", key, dataBytes);
    return new Uint8Array(sig);
  }

  async function hkdfSha256(ikmBytes, saltBytes, infoInput, lengthBytes = 32) {
    const c = getCrypto();
    const infoBytes = infoInput instanceof Uint8Array ? infoInput : textEncoder.encode(infoInput);
    const key = await c.subtle.importKey("raw", ikmBytes, "HKDF", false, ["deriveBits"]);
    const bits = await c.subtle.deriveBits(
      {
        name: "HKDF",
        hash: "SHA-256",
        salt: saltBytes,
        info: infoBytes,
      },
      key,
      lengthBytes * 8
    );
    return new Uint8Array(bits);
  }

  async function derivePassphraseSaltMix(passphrase, roomId, hostRawPub, guestRawPub) {
    const normalized = String(passphrase || "").trim().normalize("NFC");
    if (!normalized) return null;
    const c = getCrypto();
    const passSalt = await sha256(
      concatBytes(textEncoder.encode(`tunnel-pass-v1|${roomId}|`), hostRawPub, guestRawPub)
    );
    try {
      const baseKey = await c.subtle.importKey(
        "raw",
        textEncoder.encode(normalized),
        "PBKDF2",
        false,
        ["deriveBits"]
      );
      const bits = await c.subtle.deriveBits(
        {
          name: "PBKDF2",
          hash: "SHA-256",
          salt: passSalt,
          iterations: PBKDF2_ITERATIONS,
        },
        baseKey,
        256
      );
      return new Uint8Array(bits);
    } finally {
      zeroize(passSalt);
    }
  }

  function fillRandomBytes(target) {
    const c = getCrypto();
    const maxChunk = 65536;
    for (let offset = 0; offset < target.byteLength; offset += maxChunk) {
      const end = Math.min(offset + maxChunk, target.byteLength);
      c.getRandomValues(target.subarray(offset, end));
    }
  }

  function padMessagePayload(jsonBytes) {
    if (jsonBytes.byteLength > MAX_PLAINTEXT_BYTES) {
      throw makeCodedError("PAYLOAD_TOO_LARGE", "Message exceeds maximum allowed length.");
    }
    const minNeeded = 4 + jsonBytes.byteLength;
    const bucket = PAD_BUCKETS.find((b) => b >= minNeeded) || minNeeded;
    const padded = new Uint8Array(bucket);
    padded.set(uint32be(jsonBytes.byteLength), 0);
    padded.set(jsonBytes, 4);
    const padLen = bucket - minNeeded;
    if (padLen > 0) {
      fillRandomBytes(padded.subarray(minNeeded));
    }
    return padded;
  }

  function unpadMessagePayload(paddedBytes) {
    if (paddedBytes.byteLength < 4) {
      throw makeCodedError("ENVELOPE_ERROR", "Decrypted payload too short.");
    }
    const len = new DataView(paddedBytes.buffer, paddedBytes.byteOffset, 4).getUint32(0, false);
    if (len === 0 || 4 + len > paddedBytes.byteLength) {
      throw makeCodedError("ENVELOPE_ERROR", "Corrupted message padding length.");
    }
    return paddedBytes.subarray(4, 4 + len);
  }

  function validateImageBytes(bytes, mime) {
    if (!ALLOWED_IMAGE_MIMES.has(mime)) {
      throw makeCodedError("ENVELOPE_ERROR", "Unsupported image format (only WebP and JPEG are allowed).");
    }
    if (!(bytes instanceof Uint8Array) || bytes.byteLength === 0) {
      throw makeCodedError("ENVELOPE_ERROR", "Image payload is empty.");
    }
    if (bytes.byteLength > MAX_IMAGE_BYTES) {
      throw makeCodedError("PAYLOAD_TOO_LARGE", "Compressed image exceeds 512 KB limit.");
    }
    if (mime === "image/jpeg") {
      if (bytes.byteLength < 3 || bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[2] !== 0xff) {
        throw makeCodedError("ENVELOPE_ERROR", "Invalid JPEG header bytes.");
      }
    } else if (mime === "image/webp") {
      if (
        bytes.byteLength < 12 ||
        bytes[0] !== 0x52 || bytes[1] !== 0x49 || bytes[2] !== 0x46 || bytes[3] !== 0x46 ||
        bytes[8] !== 0x57 || bytes[9] !== 0x45 || bytes[10] !== 0x42 || bytes[11] !== 0x50
      ) {
        throw makeCodedError("ENVELOPE_ERROR", "Invalid WebP header bytes.");
      }
    }
    return bytes;
  }

  function clampImageDim(val) {
    const n = Math.floor(Number(val) || 0);
    return n >= 1 && n <= MAX_IMAGE_DIM ? n : 0;
  }

  const TunnelCrypto = {
    MAX_PLAINTEXT_BYTES,
    MAX_TEXT_PLAINTEXT_BYTES,
    MAX_IMAGE_BYTES,
    MAX_IMAGE_DIM,
    IMAGE_FALLBACK_TEXT,
    ALLOWED_IMAGE_MIMES,
    validateImageBytes,
    zeroize,
    buf2hex,
    hex2buf,
    buf2b64,
    b642buf,
    buf2b64u,
    b64u2buf,

    async generateKeyPair() {
      const c = getCrypto();
      const kp = await c.subtle.generateKey(
        { name: "ECDH", namedCurve: "P-256" },
        false,
        ["deriveBits"]
      );
      const rawPub = new Uint8Array(await c.subtle.exportKey("raw", kp.publicKey));
      const fp = buf2hex(await sha256(rawPub));
      return {
        publicKeyB64u: buf2b64u(rawPub),
        privateKey: kp.privateKey,
        pubFingerprint: fp,
      };
    },

    async validateRawPublicKey(publicKeyB64u) {
      const c = getCrypto();
      const rawPub = b64u2buf(publicKeyB64u);
      if (rawPub.byteLength !== 65 || rawPub[0] !== 0x04) {
        throw makeCodedError("ENVELOPE_ERROR", "Invalid uncompressed P-256 public key.");
      }
      try {
        await c.subtle.importKey("raw", rawPub, { name: "ECDH", namedCurve: "P-256" }, false, []);
      } catch (_) {
        throw makeCodedError("ENVELOPE_ERROR", "Invalid P-256 public key curve point.");
      }
      return rawPub;
    },

    async computeFingerprint(publicKeyB64u) {
      const rawPub = b64u2buf(publicKeyB64u);
      return buf2hex(await sha256(rawPub));
    },

    async deriveSafetyCodeFromSeed(sasSeed, hostRawPub, guestRawPub, wordlist) {
      const words =
        wordlist ||
        (typeof globalThis !== "undefined" && globalThis.BURNBIN_WORDLIST) ||
        (root && root.BURNBIN_WORDLIST) ||
        (typeof require === "function" ? require("./wordlist.js") : null);
      let d = new Uint8Array(sasSeed);
      try {
        for (let iter = 0; iter < 5200; iter++) {
          const next = await sha256(concatBytes(d, hostRawPub, guestRawPub));
          zeroize(d);
          d = next;
        }
        if (!Array.isArray(words) || words.length < 2048) {
          return buf2hex(d.subarray(0, 12)).match(/.{1,4}/g).join("-");
        }
        // Extract six 11-bit indices (66 bits total) from big-endian bitstream of d[0..8]
        const indices = [];
        let bitPos = 0;
        for (let w = 0; w < 6; w++) {
          let idx = 0;
          for (let b = 0; b < 11; b++) {
            const byteIdx = bitPos >> 3;
            const bitInByte = 7 - (bitPos & 7);
            idx = (idx << 1) | ((d[byteIdx] >>> bitInByte) & 1);
            bitPos++;
          }
          indices.push(words[idx]);
        }
        return indices.join(" · ");
      } finally {
        zeroize(d);
      }
    },

    async createRatchetSession({
      role,
      roomId,
      selfPrivateKey,
      hostPubB64u,
      guestPubB64u,
      passphrase = "",
      wordlist = null,
    }) {
      if (role !== "host" && role !== "guest") {
        throw makeCodedError("ENVELOPE_ERROR", "Role must be 'host' or 'guest'.");
      }
      if (hostPubB64u === guestPubB64u) {
        throw makeCodedError("ENVELOPE_ERROR", "Peer public key must differ from self public key.");
      }
      const c = getCrypto();
      const peerRole = role === "host" ? "guest" : "host";
      const hostRawPub = await this.validateRawPublicKey(hostPubB64u);
      const guestRawPub = await this.validateRawPublicKey(guestPubB64u);
      const peerRawPub = role === "host" ? guestRawPub : hostRawPub;

      const peerPubKey = await c.subtle.importKey(
        "raw",
        peerRawPub,
        { name: "ECDH", namedCurve: "P-256" },
        false,
        []
      );

      const ecdhBits = new Uint8Array(
        await c.subtle.deriveBits({ name: "ECDH", public: peerPubKey }, selfPrivateKey, 256)
      );
      if (ecdhBits.every((b) => b === 0)) {
        zeroize(ecdhBits);
        throw makeCodedError("ENVELOPE_ERROR", "Rejected degenerate ECDH shared secret.");
      }

      let passMix = null;
      let saltBytes = null;
      let transcriptHash = null;
      let rootInfo = null;
      let rootKey = null;
      let sasSeed = null;
      let h2gChain = null;
      let g2hChain = null;
      let safetyCode = "";

      try {
        passMix = await derivePassphraseSaltMix(passphrase, roomId, hostRawPub, guestRawPub);
        saltBytes = passMix
          ? concatBytes(textEncoder.encode(roomId), passMix)
          : textEncoder.encode(roomId);
        transcriptHash = await sha256(
          concatBytes(textEncoder.encode(`tunnel-tx-v1|${roomId}|`), hostRawPub, guestRawPub)
        );
        rootInfo = concatBytes(textEncoder.encode("tunnel-v1-root|"), transcriptHash);

        rootKey = await hkdfSha256(ecdhBits, saltBytes, rootInfo, 32);
        h2gChain = await hkdfSha256(rootKey, new Uint8Array(0), "tunnel-v1-h2g", 32);
        g2hChain = await hkdfSha256(rootKey, new Uint8Array(0), "tunnel-v1-g2h", 32);
        sasSeed = await hkdfSha256(rootKey, new Uint8Array(0), "tunnel-v1-sas", 32);
        safetyCode = await this.deriveSafetyCodeFromSeed(sasSeed, hostRawPub, guestRawPub, wordlist);
      } catch (err) {
        if (h2gChain) zeroize(h2gChain);
        if (g2hChain) zeroize(g2hChain);
        throw err;
      } finally {
        zeroize(ecdhBits);
        if (passMix) zeroize(passMix);
        if (saltBytes) zeroize(saltBytes);
        if (transcriptHash) zeroize(transcriptHash);
        if (rootInfo) zeroize(rootInfo);
        if (rootKey) zeroize(rootKey);
        if (sasSeed) zeroize(sasSeed);
      }

      let sendChain = role === "host" ? h2gChain : g2hChain;
      let recvChain = role === "host" ? g2hChain : h2gChain;
      let sendSeq = 0;
      let recvSeq = 0;
      let wiped = false;

      return {
        role,
        roomId,
        safetyCode,

        getSendSeq() {
          return sendSeq;
        },

        getRecvSeq() {
          return recvSeq;
        },

        isWiped() {
          return wiped;
        },

        async encryptMessage(textOrPayload) {
          if (wiped) throw makeCodedError("SESSION_WIPED", "Chat session has been burned.");
          // Validate and pad payload BEFORE advancing ratchet or deriving message key
          let wireObj;
          let hasImage = false;
          if (textOrPayload && typeof textOrPayload === "object") {
            const caption = typeof textOrPayload.text === "string" ? textOrPayload.text : "";
            const image = textOrPayload.image || null;
            if (image) {
              hasImage = true;
              const imgBytes = validateImageBytes(image.bytes, image.mime);
              const trimmedCap = caption.trim();
              wireObj = {
                t: trimmedCap || IMAGE_FALLBACK_TEXT,
                ts: Date.now(),
                img: buf2b64(imgBytes),
                mime: image.mime,
                w: clampImageDim(image.width),
                h: clampImageDim(image.height),
                cap: Boolean(trimmedCap),
              };
            } else {
              wireObj = { t: caption, ts: Date.now() };
            }
          } else {
            wireObj = { t: String(textOrPayload), ts: Date.now() };
          }
          const jsonBytes = textEncoder.encode(JSON.stringify(wireObj));
          if (!hasImage && jsonBytes.byteLength > MAX_TEXT_PLAINTEXT_BYTES) {
            zeroize(jsonBytes);
            throw makeCodedError("PAYLOAD_TOO_LARGE", "Message exceeds maximum allowed length.");
          }
          let payloadBytes;
          try {
            payloadBytes = padMessagePayload(jsonBytes);
          } finally {
            zeroize(jsonBytes);
          }
          const nextSeq = sendSeq + 1;
          let msgKey = null;
          let nextChain = null;
          try {
            msgKey = await hmacSha256(
              sendChain,
              concatBytes(textEncoder.encode("msg|"), uint32be(nextSeq))
            );
            nextChain = await hmacSha256(sendChain, textEncoder.encode("next"));

            const ivBytes = new Uint8Array(12);
            c.getRandomValues(ivBytes);
            const aad = textEncoder.encode(`tunnel-v1|${roomId}|${role}|${nextSeq}`);

            const aesKey = await c.subtle.importKey("raw", msgKey, "AES-GCM", false, ["encrypt"]);
            const ctBuf = await c.subtle.encrypt(
              { name: "AES-GCM", iv: ivBytes, additionalData: aad, tagLength: 128 },
              aesKey,
              payloadBytes
            );

            if (wiped) {
              zeroize(nextChain);
              throw makeCodedError("SESSION_WIPED", "Chat session has been burned.");
            }
            zeroize(sendChain);
            sendChain = nextChain;
            nextChain = null;
            sendSeq = nextSeq;

            return {
              seq: nextSeq,
              ciphertext: buf2b64(new Uint8Array(ctBuf)),
              iv: `tv1:${buf2hex(ivBytes)}`,
            };
          } catch (err) {
            if (nextChain) zeroize(nextChain);
            throw err;
          } finally {
            if (msgKey) zeroize(msgKey);
            zeroize(payloadBytes);
          }
        },

        async decryptMessage({ seq, ciphertext, iv }) {
          if (wiped) throw makeCodedError("SESSION_WIPED", "Chat session has been burned.");
          if (seq !== recvSeq + 1) {
            throw makeCodedError("SEQUENCE_ERROR", `Unexpected message sequence ${seq} (expected ${recvSeq + 1}).`);
          }
          if (typeof iv !== "string" || !iv.startsWith("tv1:")) {
            throw makeCodedError("ENVELOPE_ERROR", "Unsupported Tunnel IV version.");
          }
          const ivBytes = hex2buf(iv.slice(4));
          if (ivBytes.byteLength !== 12) {
            throw makeCodedError("ENVELOPE_ERROR", "Invalid IV byte length.");
          }
          const ctBytes = b642buf(ciphertext);
          const aad = textEncoder.encode(`tunnel-v1|${roomId}|${peerRole}|${seq}`);

          const msgKey = await hmacSha256(
            recvChain,
            concatBytes(textEncoder.encode("msg|"), uint32be(seq))
          );
          let nextChain;
          try {
            nextChain = await hmacSha256(recvChain, textEncoder.encode("next"));
          } catch (err) {
            zeroize(msgKey);
            throw err;
          }

          let plainBuf;
          try {
            const aesKey = await c.subtle.importKey("raw", msgKey, "AES-GCM", false, ["decrypt"]);
            plainBuf = await c.subtle.decrypt(
              { name: "AES-GCM", iv: ivBytes, additionalData: aad, tagLength: 128 },
              aesKey,
              ctBytes
            );
          } catch (_) {
            zeroize(msgKey);
            zeroize(nextChain);
            throw makeCodedError(
              "DECRYPT_ERROR",
              "Failed to decrypt message (wrong passphrase or tampered ciphertext)."
            );
          }

          zeroize(msgKey);
          const plainBytes = new Uint8Array(plainBuf);
          let parsed;
          let decodedImage = null;
          try {
            const jsonBytes = unpadMessagePayload(plainBytes);
            parsed = JSON.parse(textDecoder.decode(jsonBytes));
            if (!parsed || typeof parsed !== "object") {
              throw makeCodedError("ENVELOPE_ERROR", "Malformed message payload object.");
            }
            if (typeof parsed.img === "string" && parsed.img.length > 0) {
              const imgBytes = validateImageBytes(b642buf(parsed.img), String(parsed.mime || ""));
              decodedImage = {
                bytes: imgBytes,
                mime: String(parsed.mime),
                width: clampImageDim(parsed.w),
                height: clampImageDim(parsed.h),
              };
            }
          } catch (err) {
            zeroize(nextChain);
            if (err && err.code) throw err;
            throw makeCodedError("ENVELOPE_ERROR", "Malformed decrypted message JSON.");
          } finally {
            zeroize(plainBytes);
          }

          if (wiped) {
            zeroize(nextChain);
            if (decodedImage) zeroize(decodedImage.bytes);
            throw makeCodedError("SESSION_WIPED", "Chat session has been burned.");
          }
          zeroize(recvChain);
          recvChain = nextChain;
          recvSeq = seq;

          const rawText = typeof parsed.t === "string" ? parsed.t : "";
          const outText = decodedImage
            ? (parsed.cap === true || (parsed.cap === undefined && rawText !== IMAGE_FALLBACK_TEXT) ? rawText : "")
            : rawText;

          return {
            seq,
            text: outText,
            ts: typeof parsed.ts === "number" ? parsed.ts : Date.now(),
            image: decodedImage,
          };
        },

        wipe() {
          wiped = true;
          zeroize(sendChain);
          zeroize(recvChain);
        },
      };
    },
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = TunnelCrypto;
  } else {
    root.TunnelCrypto = TunnelCrypto;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
