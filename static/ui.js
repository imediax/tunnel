/**
 * Tunnel RAM-Only UI Rendering, QR Canvas, Vanish Queue & Expiry Helpers.
 * Zero persistent browser storage, zero innerHTML sinks, strict CSP compatible.
 */
(function (root) {
  "use strict";

  const TARGET_QR_PX = 220;
  const MAX_RENDERED_BUBBLES = 500;
  const SYSTEM_BANNER_TEXT =
    "End-to-end encrypted & forward-secret. Messages exist only in RAM and burn off the server on delivery.";
  const DEFAULT_BURNED_TEXT =
    "All messages, ratchet keys, and server ciphertexts have been permanently destroyed.";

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
        return Promise.resolve();
      }
      if (typeof createImageBitmap !== "function" || typeof Blob !== "function") {
        return Promise.resolve();
      }
      const blob = new Blob([image.bytes], { type: image.mime || "image/jpeg" });
      return createImageBitmap(blob)
        .then((bitmap) => {
          try {
            if (!canvas.isConnected && canvas !== els.photoDialogCanvas && canvas !== els.photoPreviewCanvas) {
              return;
            }
            const srcW = bitmap.width || image.width || 1;
            const srcH = bitmap.height || image.height || 1;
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
          } finally {
            if (typeof bitmap.close === "function") bitmap.close();
          }
        })
        .catch(() => {});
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
    MAX_RENDERED_BUBBLES,
    SYSTEM_BANNER_TEXT,
    DEFAULT_BURNED_TEXT,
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
