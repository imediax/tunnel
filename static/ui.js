/**
 * Tunnel RAM-Only UI Rendering, QR Canvas, Vanish Queue & Expiry Helpers.
 * Zero persistent browser storage, zero innerHTML sinks, strict CSP compatible.
 */
(function (root) {
  "use strict";

  const _cryptoMod =
    (typeof globalThis !== "undefined" && globalThis.TunnelCrypto) ||
    (root && root.TunnelCrypto) ||
    (typeof require === "function" ? require("./crypto.js") : null);
  const MAX_IMAGE_DIM = (_cryptoMod && _cryptoMod.MAX_IMAGE_DIM) || 4096;
  const MAX_RAW_IMAGE_INPUT_BYTES = 25 * 1024 * 1024;
  const TARGET_QR_PX = 220;
  const MAX_RENDERED_BUBBLES = 500;
  const SYSTEM_BANNER_TEXT =
    "End-to-end encrypted & forward-secret. Messages exist only in RAM and burn off the server on delivery.";
  const DEFAULT_BURNED_TEXT =
    "All messages, ratchet keys, and server ciphertexts have been permanently destroyed.";

  function parseJpegDimensions(bytes) {
    if (!(bytes instanceof Uint8Array) || bytes.byteLength < 4) return null;
    if (bytes[0] !== 0xff || bytes[1] !== 0xd8) return null;
    let offset = 2;
    while (offset < bytes.byteLength) {
      if (bytes[offset] !== 0xff) return null;
      while (offset < bytes.byteLength && bytes[offset] === 0xff) {
        offset++;
      }
      if (offset >= bytes.byteLength) return null;
      const marker = bytes[offset++];
      if (marker === 0x00) return null;
      if (marker === 0xd9 || marker === 0xda) return null;
      if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7) || marker === 0xd8) {
        continue;
      }
      if (offset + 2 > bytes.byteLength) return null;
      const segLen = (bytes[offset] << 8) | bytes[offset + 1];
      if (segLen < 2 || offset + segLen > bytes.byteLength) return null;
      const isSof =
        marker >= 0xc0 &&
        marker <= 0xcf &&
        marker !== 0xc4 &&
        marker !== 0xc8 &&
        marker !== 0xcc;
      if (isSof) {
        if (segLen < 7) return null;
        const height = (bytes[offset + 3] << 8) | bytes[offset + 4];
        const width = (bytes[offset + 5] << 8) | bytes[offset + 6];
        return { width, height };
      }
      offset += segLen;
    }
    return null;
  }

  function parseWebpDimensions(bytes) {
    if (!(bytes instanceof Uint8Array) || bytes.byteLength < 16) return null;
    if (
      bytes[0] !== 0x52 || bytes[1] !== 0x49 || bytes[2] !== 0x46 || bytes[3] !== 0x46 ||
      bytes[8] !== 0x57 || bytes[9] !== 0x45 || bytes[10] !== 0x42 || bytes[11] !== 0x50
    ) {
      return null;
    }
    let offset = 12;
    while (offset + 8 <= bytes.byteLength) {
      const c0 = bytes[offset];
      const c1 = bytes[offset + 1];
      const c2 = bytes[offset + 2];
      const c3 = bytes[offset + 3];
      const chunkSize =
        (bytes[offset + 4] |
          (bytes[offset + 5] << 8) |
          (bytes[offset + 6] << 16) |
          (bytes[offset + 7] << 24)) >>> 0;
      const dataStart = offset + 8;
      if (dataStart + chunkSize > bytes.byteLength) return null;

      // VP8X (extended WebP): 24-bit (width - 1) and (height - 1) at +4..+9
      if (c0 === 0x56 && c1 === 0x50 && c2 === 0x38 && c3 === 0x58) {
        if (chunkSize < 10) return null;
        const width =
          1 + (bytes[dataStart + 4] | (bytes[dataStart + 5] << 8) | (bytes[dataStart + 6] << 16));
        const height =
          1 + (bytes[dataStart + 7] | (bytes[dataStart + 8] << 8) | (bytes[dataStart + 9] << 16));
        return { width, height };
      }
      // VP8  (lossy WebP): keyframe sync 9D 01 2A at +3..+5, 14-bit LE width/height at +6..+9
      if (c0 === 0x56 && c1 === 0x50 && c2 === 0x38 && c3 === 0x20) {
        if (chunkSize < 10) return null;
        if ((bytes[dataStart] & 1) !== 0) return null;
        if (bytes[dataStart + 3] !== 0x9d || bytes[dataStart + 4] !== 0x01 || bytes[dataStart + 5] !== 0x2a) {
          return null;
        }
        const width = (bytes[dataStart + 6] | (bytes[dataStart + 7] << 8)) & 0x3fff;
        const height = (bytes[dataStart + 8] | (bytes[dataStart + 9] << 8)) & 0x3fff;
        return { width, height };
      }
      // VP8L (lossless WebP): signature 0x2F at +0, 14-bit (width-1) and 14-bit (height-1)
      if (c0 === 0x56 && c1 === 0x50 && c2 === 0x38 && c3 === 0x4c) {
        if (chunkSize < 5 || bytes[dataStart] !== 0x2f) return null;
        const bits =
          (bytes[dataStart + 1] |
            (bytes[dataStart + 2] << 8) |
            (bytes[dataStart + 3] << 16) |
            (bytes[dataStart + 4] << 24)) >>> 0;
        const width = (bits & 0x3fff) + 1;
        const height = ((bits >>> 14) & 0x3fff) + 1;
        return { width, height };
      }
      const step = 8 + chunkSize + (chunkSize & 1);
      if (step < 8) return null;
      offset += step;
    }
    return null;
  }

  function parseImageHeaderDimensions(bytes, mime) {
    if (mime === "image/jpeg") return parseJpegDimensions(bytes);
    if (mime === "image/webp") return parseWebpDimensions(bytes);
    return null;
  }

  function validateImageHeaderDimensions(bytes, mime, maxDim = MAX_IMAGE_DIM) {
    const dims = parseImageHeaderDimensions(bytes, mime);
    if (!dims) return null;
    if (
      !Number.isInteger(dims.width) ||
      !Number.isInteger(dims.height) ||
      dims.width < 1 ||
      dims.height < 1 ||
      dims.width > maxDim ||
      dims.height > maxDim
    ) {
      return null;
    }
    return dims;
  }

  function formatRemainingMs(remMs) {
    const rem = Math.max(0, Math.ceil(remMs / 1000));
    const hrs = Math.floor(rem / 3600);
    const mins = Math.floor((rem % 3600) / 60);
    const secs = rem % 60;
    if (hrs > 0) return `${hrs}h ${String(mins).padStart(2, "0")}m`;
    return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
  }

  function formatMessageTime(ts, nowMs) {
    const fallback = typeof nowMs === "number" ? nowMs : Date.now();
    const safeTs = typeof ts === "number" && Number.isFinite(ts) && ts > 0 && ts < 8.64e15
      ? ts
      : fallback;
    return new Date(safeTs).toLocaleTimeString([], {
      hour: "2-digit",
      minute: "2-digit",
    });
  }

  function computeExpiryState(expiresAtSec, serverTimeSec, monoNowMs, wallNowMs) {
    const monoNow = typeof monoNowMs === "number" ? monoNowMs : performance.now();
    const wallNow = typeof wallNowMs === "number" ? wallNowMs : Date.now();
    const baseNow = typeof serverTimeSec === "number" && serverTimeSec > 0
      ? serverTimeSec
      : Math.floor(wallNow / 1000);
    const remSec = Math.max(0, Number(expiresAtSec || 0) - baseNow);
    return {
      expiresAtMonoMs: monoNow + remSec * 1000,
      expiresAtWallMs: wallNow + remSec * 1000,
    };
  }

  function remainingRoomMs(expiry, monoNowMs, wallNowMs) {
    if (!expiry) return 0;
    const monoNow = typeof monoNowMs === "number" ? monoNowMs : performance.now();
    const wallNow = typeof wallNowMs === "number" ? wallNowMs : Date.now();
    // Use the tighter of monotonic and wall-clock remaining time so OS sleep pauses cannot extend TTL.
    return Math.min(expiry.expiresAtMonoMs - monoNow, expiry.expiresAtWallMs - wallNow);
  }

  function createViewHelper(els, qrMod) {
    let vanishTimer = null;
    let vanishQueue = [];
    let copyResetTimer = null;
    let bubbleCount = 0;

    function isPageHiddenOrUnfocused() {
      return Boolean(
        document.hidden || (typeof document.hasFocus === "function" && !document.hasFocus())
      );
    }

    function showError(msg) {
      if (msg) {
        els.globalError.textContent = msg;
        els.globalError.classList.remove("is-hidden");
      } else {
        els.globalError.textContent = "";
        els.globalError.classList.add("is-hidden");
      }
    }

    function showView(target) {
      for (const v of [
        els.viewLobby,
        els.viewJoinConfirm,
        els.viewWaiting,
        els.viewChat,
        els.viewBurned,
      ]) {
        v.classList.toggle("is-hidden", v !== target);
      }
      const inRoom = target === els.viewWaiting || target === els.viewChat;
      els.headerBurnBtn.classList.toggle("is-hidden", !inRoom);
      els.headerTimer.classList.toggle("is-hidden", !inRoom);
      if (els.navAndroidApp) {
        els.navAndroidApp.classList.toggle("is-hidden", inRoom);
      }
      els.brandHome.setAttribute("aria-disabled", "false");
      els.brandHome.removeAttribute("tabindex");
    }

    function renderAlertControls(st) {
      if (!st.supported) {
        els.notifyToggleLabel.textContent = "Alerts: N/A";
        els.notifyToggleBtn.disabled = true;
        els.notifyToggleBtn.setAttribute("aria-pressed", "false");
        els.notifyToggleBtn.setAttribute("aria-label", "Browser notifications unavailable");
        els.notifyToggleBtn.classList.remove("is-active", "is-blocked");
      } else if (st.permission === "denied") {
        els.notifyToggleLabel.textContent = "Alerts: Blocked";
        els.notifyToggleBtn.disabled = false;
        els.notifyToggleBtn.setAttribute("aria-pressed", "false");
        els.notifyToggleBtn.setAttribute("aria-label", "Browser notifications blocked in site settings");
        els.notifyToggleBtn.classList.remove("is-active");
        els.notifyToggleBtn.classList.add("is-blocked");
      } else {
        els.notifyToggleLabel.textContent = st.notificationsEnabled ? "Alerts: On" : "Alerts: Off";
        els.notifyToggleBtn.disabled = false;
        els.notifyToggleBtn.setAttribute("aria-pressed", String(st.notificationsEnabled));
        els.notifyToggleBtn.setAttribute(
          "aria-label",
          st.notificationsEnabled
            ? "Disable generic browser notifications"
            : "Enable generic browser notifications"
        );
        els.notifyToggleBtn.classList.toggle("is-active", st.notificationsEnabled);
        els.notifyToggleBtn.classList.remove("is-blocked");
      }

      if (!st.audioSupported) {
        els.soundToggleLabel.textContent = "Chime: N/A";
        els.soundToggleBtn.disabled = true;
        els.soundToggleBtn.setAttribute("aria-pressed", "false");
        els.soundToggleBtn.setAttribute("aria-label", "Synthesized chime unavailable");
        els.soundToggleBtn.classList.remove("is-active");
      } else {
        els.soundToggleLabel.textContent = st.soundEnabled ? "Chime: On" : "Chime: Off";
        els.soundToggleBtn.disabled = false;
        els.soundToggleBtn.setAttribute("aria-pressed", String(st.soundEnabled));
        els.soundToggleBtn.setAttribute(
          "aria-label",
          st.soundEnabled ? "Mute message chime" : "Enable message chime"
        );
        els.soundToggleBtn.classList.toggle("is-active", st.soundEnabled);
      }
    }

    function wipeCanvasesIn(rootEl) {
      if (!rootEl || typeof rootEl.querySelectorAll !== "function") return;
      const canvases = rootEl.querySelectorAll("canvas");
      for (const c of canvases) {
        clearCanvas(c);
      }
    }

    function resetMessagesList() {
      wipeCanvasesIn(els.messagesList);
      const banner = document.createElement("div");
      banner.className = "system-msg";
      banner.textContent = SYSTEM_BANNER_TEXT;
      els.messagesList.replaceChildren(banner);
      bubbleCount = 0;
    }

    function setPendingOutboundState(isPending) {
      els.messageInput.readOnly = Boolean(isPending);
      if (els.attachPhotoBtn) els.attachPhotoBtn.disabled = Boolean(isPending);
      els.sendBtn.textContent = isPending ? "Retry" : "Send";
      els.pendingRetryHint.classList.toggle("is-hidden", !isPending);
    }

    function setSafetyCode(code) {
      const text = code || "—";
      els.safetyCodeText.textContent = text;
      els.safetyDialogCode.textContent = text;
      if (code && els.safetyQrCanvas && qrMod) {
        const sasPayload = `tunnel-sas:${code.split(" · ").join("-")}`;
        try {
          renderQrToCanvas(els.safetyQrCanvas, sasPayload, 160);
        } catch (_) {}
      } else if (els.safetyQrCanvas) {
        clearCanvas(els.safetyQrCanvas);
      }
    }

    function setConnectionState(mode) {
      if (!els.connPill) return;
      els.connPill.classList.remove("is-reconnecting", "is-offline");
      if (mode === "reconnecting") {
        els.connPill.textContent = "Reconnecting…";
        els.connPill.classList.add("is-reconnecting");
      } else if (mode === "offline") {
        els.connPill.textContent = "Offline";
        els.connPill.classList.add("is-offline");
      } else {
        els.connPill.textContent = "Connected";
      }
    }

    function clearCanvas(canvas) {
      if (!canvas) return;
      const ctx = typeof canvas.getContext === "function" ? canvas.getContext("2d") : null;
      if (ctx) {
        ctx.clearRect(0, 0, canvas.width, canvas.height);
      }
      canvas.width = 1;
      canvas.height = 1;
    }

    function clearQrCanvas() {
      clearCanvas(els.inviteQrCanvas);
    }

    function renderImageToCanvas(canvas, image, maxW, maxH) {
      if (!canvas || !image || !(image.bytes instanceof Uint8Array) || !image.bytes.byteLength) {
        return Promise.resolve(false);
      }
      const headerDims = validateImageHeaderDimensions(image.bytes, image.mime);
      if (!headerDims) {
        clearCanvas(canvas);
        return Promise.resolve(false);
      }
      if (typeof createImageBitmap !== "function" || typeof Blob !== "function") {
        return Promise.resolve(false);
      }
      const blob = new Blob([image.bytes], { type: image.mime });
      return createImageBitmap(blob)
        .then((bitmap) => {
          try {
            if (!canvas.isConnected && canvas !== els.photoDialogCanvas && canvas !== els.photoPreviewCanvas) {
              return false;
            }
            const srcW = bitmap.width || headerDims.width;
            const srcH = bitmap.height || headerDims.height;
            if (srcW < 1 || srcH < 1 || srcW > MAX_IMAGE_DIM || srcH > MAX_IMAGE_DIM) {
              clearCanvas(canvas);
              return false;
            }
            const scale = Math.min(1, maxW / srcW, maxH / srcH);
            const drawW = Math.max(1, Math.round(srcW * scale));
            const drawH = Math.max(1, Math.round(srcH * scale));
            canvas.width = drawW;
            canvas.height = drawH;
            const ctx = canvas.getContext("2d");
            if (ctx) {
              ctx.clearRect(0, 0, drawW, drawH);
              ctx.drawImage(bitmap, 0, 0, drawW, drawH);
            }
            return true;
          } finally {
            if (typeof bitmap.close === "function") bitmap.close();
          }
        })
        .catch(() => {
          clearCanvas(canvas);
          return false;
        });
    }

    function setPendingPhotoPreview(photo) {
      if (!els.photoPreviewBar) return;
      if (!photo) {
        clearCanvas(els.photoPreviewCanvas);
        els.photoPreviewBar.classList.add("is-hidden");
        if (els.photoPreviewDetail) els.photoPreviewDetail.textContent = "";
        return;
      }
      els.photoPreviewBar.classList.remove("is-hidden");
      const kb = Math.max(1, Math.round(photo.bytes.byteLength / 1024));
      const fmt = photo.mime === "image/webp" ? "WebP" : "JPEG";
      const dims = photo.width && photo.height ? `${photo.width}×${photo.height} · ` : "";
      if (els.photoPreviewDetail) {
        els.photoPreviewDetail.textContent = `${dims}${kb} KB ${fmt} · EXIF stripped · RAM-only`;
      }
      renderImageToCanvas(els.photoPreviewCanvas, photo, 88, 88);
    }

    function closePhotoDialog() {
      if (els.photoDialogCanvas) clearCanvas(els.photoDialogCanvas);
      if (els.photoDialogCaption) {
        els.photoDialogCaption.textContent = "";
        els.photoDialogCaption.classList.add("is-hidden");
      }
      if (els.photoDialog && els.photoDialog.open) {
        els.photoDialog.close();
      }
    }

    function openPhotoDialog(image, caption) {
      if (!els.photoDialog || !image) return;
      if (els.photoDialogCaption) {
        const clean = typeof caption === "string" ? caption.trim() : "";
        els.photoDialogCaption.textContent = clean;
        els.photoDialogCaption.classList.toggle("is-hidden", !clean);
      }
      renderImageToCanvas(els.photoDialogCanvas, image, 1600, 1200);
      if (typeof els.photoDialog.showModal === "function" && !els.photoDialog.open) {
        els.photoDialog.showModal();
      }
    }

    function clearWaitingDom() {
      els.inviteUrlText.textContent = "";
      clearQrCanvas();
      if (els.shortCodeBox) els.shortCodeBox.classList.add("is-hidden");
      if (els.shortCodeDisplay) els.shortCodeDisplay.textContent = "—";
      if (els.shortCodeExpiry) els.shortCodeExpiry.textContent = "";
      if (copyResetTimer) {
        clearTimeout(copyResetTimer);
        copyResetTimer = null;
      }
      els.copyInviteBtn.textContent = "Copy Invite Link";
    }

    function flashCopiedButton() {
      els.copyInviteBtn.textContent = "Copied!";
      if (copyResetTimer) clearTimeout(copyResetTimer);
      copyResetTimer = setTimeout(() => {
        copyResetTimer = null;
        els.copyInviteBtn.textContent = "Copy Invite Link";
      }, 1500);
    }

    function renderQrToCanvas(canvas, text, targetPx) {
      if (!qrMod || !canvas) return;
      const matrix = qrMod.createMatrix(text);
      const ctx = canvas.getContext("2d");
      if (!ctx) throw new Error("Canvas 2D context unavailable.");
      const quiet = 4;
      const cells = matrix.size + quiet * 2;
      const scale = Math.floor(targetPx / cells) || 1;
      const actual = cells * scale;
      canvas.width = actual;
      canvas.height = actual;
      ctx.fillStyle = "#ffffff";
      ctx.fillRect(0, 0, actual, actual);
      ctx.fillStyle = "#000000";
      for (let r = 0; r < matrix.size; r++) {
        for (let c = 0; c < matrix.size; c++) {
          if (matrix.grid[r][c]) {
            ctx.fillRect((c + quiet) * scale, (r + quiet) * scale, scale, scale);
          }
        }
      }
    }

    function renderQr(text) {
      renderQrToCanvas(els.inviteQrCanvas, text, TARGET_QR_PX);
    }

    function flushVanishQueue() {
      if (vanishQueue.length === 0) {
        if (vanishTimer) {
          clearInterval(vanishTimer);
          vanishTimer = null;
        }
        return;
      }
      const now = Date.now();
      const keep = [];
      let hasArmed = false;
      for (const item of vanishQueue) {
        if (!item.el.isConnected) {
          if (item.body) item.body.textContent = "";
          if (item.photoCanvas) clearCanvas(item.photoCanvas);
          continue;
        }
        if (item.vanishAtMs === null) {
          keep.push(item);
          continue;
        }
        if (now >= item.vanishAtMs) {
          if (item.body) item.body.textContent = "";
          if (item.photoCanvas) clearCanvas(item.photoCanvas);
          item.el.remove();
          bubbleCount = Math.max(0, bubbleCount - 1);
        } else {
          const left = Math.max(1, Math.ceil((item.vanishAtMs - now) / 1000));
          item.vanishSpan.textContent = `burns in ${left}s`;
          hasArmed = true;
          keep.push(item);
        }
      }
      vanishQueue = keep;
      if ((!hasArmed || vanishQueue.length === 0) && vanishTimer) {
        clearInterval(vanishTimer);
        vanishTimer = null;
      }
    }

    function armPendingVanishTimers() {
      if (isPageHiddenOrUnfocused()) return;
      const now = Date.now();
      let armedAny = false;
      for (const item of vanishQueue) {
        if (item.vanishAtMs === null) {
          item.vanishAtMs = now + item.vanishSec * 1000;
          item.vanishSpan.textContent = `burns in ${item.vanishSec}s`;
          armedAny = true;
        }
      }
      if (armedAny && !vanishTimer) {
        vanishTimer = setInterval(flushVanishQueue, 1000);
      }
    }

    function clearVanishQueue() {
      if (vanishTimer) {
        clearInterval(vanishTimer);
        vanishTimer = null;
      }
      for (const item of vanishQueue) {
        if (item.body) item.body.textContent = "";
        if (item.photoCanvas) clearCanvas(item.photoCanvas);
      }
      vanishQueue = [];
    }

    function appendMessageBubble({ text, ts, isMe, seq, vanishSec, vanishAtMs, image }) {
      while (bubbleCount >= MAX_RENDERED_BUBBLES) {
        const oldest = els.messagesList.querySelector(".msg-row");
        if (!oldest) {
          bubbleCount = 0;
          break;
        }
        vanishQueue = vanishQueue.filter((item) => item.el !== oldest);
        wipeCanvasesIn(oldest);
        oldest.textContent = "";
        oldest.remove();
        bubbleCount = Math.max(0, bubbleCount - 1);
      }

      const row = document.createElement("div");
      row.className = `msg-row ${isMe ? "msg-me" : "msg-peer"}`;
      row.dataset.seq = String(seq);

      const bubble = document.createElement("div");
      bubble.className = "bubble";

      let photoCanvas = null;
      if (image && image.bytes instanceof Uint8Array && image.bytes.byteLength > 0) {
        const photoBtn = document.createElement("button");
        photoBtn.type = "button";
        photoBtn.className = "msg-photo-btn";
        photoBtn.setAttribute("aria-label", "View encrypted photo fullscreen");
        photoCanvas = document.createElement("canvas");
        photoCanvas.className = "msg-photo-canvas";
        photoCanvas.width = 1;
        photoCanvas.height = 1;
        photoBtn.appendChild(photoCanvas);
        photoBtn.addEventListener("click", () => openPhotoDialog(image, text));
        bubble.appendChild(photoBtn);
        renderImageToCanvas(photoCanvas, image, 520, 640);
      }

      const body = document.createElement("div");
      if (image) body.className = "msg-caption";
      body.textContent = text || "";
      if (!image || text) {
        bubble.appendChild(body);
      }

      const meta = document.createElement("div");
      meta.className = "msg-meta";
      const who = document.createElement("span");
      who.textContent = `${isMe ? "You" : "Peer"} · ${formatMessageTime(ts)}`;
      meta.appendChild(who);

      if (isMe) {
        const ackSpan = document.createElement("span");
        ackSpan.className = "read-tick";
        ackSpan.dataset.ackSeq = String(seq);
        ackSpan.textContent = "✓ Sent";
        meta.appendChild(ackSpan);
      }

      let vanishSpan = null;
      if (vanishSec > 0) {
        vanishSpan = document.createElement("span");
        vanishSpan.className = "vanish-pill";
        meta.appendChild(vanishSpan);
      }

      bubble.appendChild(meta);
      row.appendChild(bubble);
      els.messagesList.appendChild(row);
      bubbleCount++;
      els.messagesList.scrollTop = els.messagesList.scrollHeight;

      if (vanishSec > 0 && vanishSpan) {
        const hasExplicitDeadline = vanishAtMs !== undefined;
        const resolvedVanishAt = hasExplicitDeadline
          ? vanishAtMs
          : (!isMe && isPageHiddenOrUnfocused() ? null : Date.now() + vanishSec * 1000);
        const deferUntilRead = resolvedVanishAt === null;
        if (deferUntilRead) {
          vanishSpan.textContent = "burns when read";
        } else {
          const left = Math.max(1, Math.ceil((resolvedVanishAt - Date.now()) / 1000));
          vanishSpan.textContent = `burns in ${left}s`;
        }
        vanishQueue.push({
          el: row,
          body,
          photoCanvas,
          vanishSpan,
          vanishSec,
          vanishAtMs: resolvedVanishAt,
        });
        if (!deferUntilRead && !vanishTimer) {
          vanishTimer = setInterval(flushVanishQueue, 1000);
        }
      }
    }

    function updateAckStatus(peerAckSeq) {
      const ackNum = Math.max(0, Number(peerAckSeq) || 0);
      const badges = els.messagesList.querySelectorAll(".read-tick[data-ack-seq]");
      for (const badge of badges) {
        const seq = Number(badge.dataset.ackSeq || 0);
        if (seq > 0 && seq <= ackNum) {
          badge.textContent = "✓✓ Burned off relay";
        }
      }
    }

    return {
      showError,
      showView,
      renderAlertControls,
      resetMessagesList,
      setPendingOutboundState,
      setSafetyCode,
      setConnectionState,
      setPendingPhotoPreview,
      openPhotoDialog,
      closePhotoDialog,
      clearWaitingDom,
      flashCopiedButton,
      renderQr,
      flushVanishQueue,
      armPendingVanishTimers,
      clearVanishQueue,
      appendMessageBubble,
      updateAckStatus,
    };
  }

  function canvasToBlob(canvas, mime, quality) {
    return new Promise((resolve) => {
      canvas.toBlob((blob) => resolve(blob), mime, quality);
    });
  }

  /**
   * RAM-only adaptive photo encoder: decodes in memory, strips all EXIF/GPS metadata via canvas
   * re-encoding, and fits the result under maxBytes (default 512 KiB) using WebP or JPEG.
   */
  async function compressImageFile(file, maxBytes = 524288) {
    if (!file || typeof file.size !== "number" || file.size === 0) {
      throw new Error("Selected file is empty.");
    }
    if (file.size > MAX_RAW_IMAGE_INPUT_BYTES) {
      throw new Error("Selected image file exceeds the 25 MB source limit.");
    }
    if (file.type && !file.type.startsWith("image/")) {
      throw new Error("Please choose an image file.");
    }
    if (file.type === "image/svg+xml") {
      throw new Error("SVG files are not allowed for security.");
    }
    if (typeof createImageBitmap !== "function") {
      throw new Error("Browser image decoding API is unavailable.");
    }

    let bitmap = null;
    const canvas = document.createElement("canvas");
    try {
      bitmap = await createImageBitmap(file);
      const origW = bitmap.width || 0;
      const origH = bitmap.height || 0;
      if (origW <= 0 || origH <= 0) {
        throw new Error("Could not decode image dimensions.");
      }

      const maxEdges = [2048, 1600, 1280, 960, 720, 512];
      const qualities = [0.86, 0.78, 0.68, 0.56, 0.44];
      const preferredMimes = ["image/webp", "image/jpeg"];
      let webpSupported = null;

      for (const maxEdge of maxEdges) {
        const scale = Math.min(1, maxEdge / Math.max(origW, origH));
        const w = Math.max(1, Math.round(origW * scale));
        const h = Math.max(1, Math.round(origH * scale));
        canvas.width = w;
        canvas.height = h;
        const ctx = canvas.getContext("2d");
        if (!ctx) throw new Error("Canvas 2D context unavailable.");
        ctx.clearRect(0, 0, w, h);
        ctx.drawImage(bitmap, 0, 0, w, h);

        for (const mime of preferredMimes) {
          if (mime === "image/webp" && webpSupported === false) continue;
          for (const q of qualities) {
            const blob = await canvasToBlob(canvas, mime, q);
            if (!blob) continue;
            if (mime === "image/webp") {
              if (blob.type !== "image/webp") {
                webpSupported = false;
                break;
              }
              webpSupported = true;
            }
            if (blob.type !== "image/webp" && blob.type !== "image/jpeg") continue;
            if (blob.size > 0 && blob.size <= maxBytes) {
              const bytes = new Uint8Array(await blob.arrayBuffer());
              return { bytes, mime: blob.type, width: w, height: h };
            }
          }
        }
      }
      throw new Error("Could not compress photo under the 512 KB limit.");
    } finally {
      if (bitmap && typeof bitmap.close === "function") bitmap.close();
      const ctx = typeof canvas.getContext === "function" ? canvas.getContext("2d") : null;
      if (ctx) ctx.clearRect(0, 0, canvas.width, canvas.height);
      canvas.width = 1;
      canvas.height = 1;
    }
  }

  const TunnelUi = {
    MAX_IMAGE_DIM,
    MAX_RENDERED_BUBBLES,
    SYSTEM_BANNER_TEXT,
    DEFAULT_BURNED_TEXT,
    parseImageHeaderDimensions,
    validateImageHeaderDimensions,
    formatRemainingMs,
    formatMessageTime,
    computeExpiryState,
    remainingRoomMs,
    compressImageFile,
    createViewHelper,
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = TunnelUi;
  } else {
    root.TunnelUi = TunnelUi;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
