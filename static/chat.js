/**
 * Tunnel RAM-Only Web Client Controller (Multi-Chat + Panic Burn All).
 * Zero persistent browser storage — closing or reloading wipes everything.
 */
(function () {
  "use strict";

  const $ = (id) => document.getElementById(id);

  const api = window.TunnelApi;
  const cryptoMod = window.TunnelCrypto;
  const shortCodeMod = window.TunnelShortCode;
  const qrMod = window.BurnBinQR;
  const uiMod = window.TunnelUi;
  const notifications = window.TunnelNotifications.createController();

  const MAX_CONCURRENT_ROOMS = 5;
  const MAX_IMAGES_PER_ROOM = 20;
  const BACKGROUND_POLL_MS = 5000;
  const CLIPBOARD_CLEAR_SECONDS = 60;
  const PANIC_ESC_WINDOW_MS = 1500;
  const BURN_ALL_ARM_MS = 3000;

  const els = {
    viewLobby: $("view-lobby"),
    viewJoinConfirm: $("view-join-confirm"),
    viewWaiting: $("view-waiting"),
    viewChat: $("view-chat"),
    viewBurned: $("view-burned"),
    brandHome: $("brand-home"),
    headerTimer: $("header-timer"),
    headerBurnBtn: $("header-burn-btn"),
    navAndroidApp: $("nav-android-app"),
    themeToggleBtn: $("theme-toggle-btn"),
    themeIconSun: $("theme-icon-sun"),
    themeIconMoon: $("theme-icon-moon"),
    notifyToggleBtn: $("notify-toggle-btn"),
    notifyToggleLabel: $("notify-toggle-label"),
    soundToggleBtn: $("sound-toggle-btn"),
    soundToggleLabel: $("sound-toggle-label"),
    blurToggleBtn: $("blur-toggle-btn"),
    blurToggleLabel: $("blur-toggle-label"),
    roomsStrip: $("rooms-strip"),
    roomsTabs: $("rooms-tabs"),
    newRoomTabBtn: $("new-room-tab-btn"),
    panicBurnAllBtn: $("panic-burn-all-btn"),
    multiTabWarning: $("multi-tab-warning"),
    globalError: $("global-error"),
    ttlSelect: $("ttl-select"),
    vanishSelect: $("vanish-select"),
    idleBurnSelect: $("idle-burn-select"),
    usePassphraseToggle: $("use-passphrase-toggle"),
    createPassphraseInput: $("create-passphrase-input"),
    startChatBtn: $("start-chat-btn"),
    joinTabCode: $("join-tab-code"),
    joinTabLink: $("join-tab-link"),
    joinPanelCode: $("join-panel-code"),
    joinPanelLink: $("join-panel-link"),
    joinLinkForm: $("join-link-form"),
    joinLinkInput: $("join-link-input"),
    joinLinkBtn: $("join-link-btn"),
    joinCodeForm: $("join-code-form"),
    joinCodeInput: $("join-code-input"),
    joinCodeBtn: $("join-code-btn"),
    joinPassphraseWrap: $("join-passphrase-wrap"),
    joinPassphraseInput: $("join-passphrase-input"),
    joinVanishSelect: $("join-vanish-select"),
    confirmJoinBtn: $("confirm-join-btn"),
    cancelJoinBtn: $("cancel-join-btn"),
    inviteUrlText: $("invite-url-text"),
    inviteQrCanvas: $("invite-qr-canvas"),
    copyInviteBtn: $("copy-invite-btn"),
    shareInviteBtn: $("share-invite-btn"),
    shortCodeBox: $("short-code-box"),
    shortCodeDisplay: $("short-code-display"),
    copyShortCodeBtn: $("copy-short-code-btn"),
    shortCodeExpiry: $("short-code-expiry"),
    clipboardTimer: $("clipboard-timer"),
    genShortCodeBtn: $("gen-short-code-btn"),
    cancelWaitingBtn: $("cancel-waiting-btn"),
    connPill: $("conn-pill"),
    shortCodeSasBanner: $("short-code-sas-banner"),
    safetyCodeBtn: $("safety-code-btn"),
    safetyCodeText: $("safety-code-text"),
    messagesList: $("messages-list"),
    pendingRetryHint: $("pending-retry-hint"),
    photoPreviewBar: $("photo-preview-bar"),
    photoPreviewCanvas: $("photo-preview-canvas"),
    photoPreviewDetail: $("photo-preview-detail"),
    photoPreviewClear: $("photo-preview-clear"),
    photoFileInput: $("photo-file-input"),
    attachPhotoBtn: $("attach-photo-btn"),
    composerForm: $("composer-form"),
    messageInput: $("message-input"),
    sendBtn: $("send-btn"),
    panicHint: $("panic-hint"),
    burnedReason: $("burned-reason"),
    newChatBtn: $("new-chat-btn"),
    safetyDialog: $("safety-dialog"),
    safetyDialogCode: $("safety-dialog-code"),
    safetyQrCanvas: $("safety-qr-canvas"),
    closeSafetyDialog: $("close-safety-dialog"),
    photoDialog: $("photo-dialog"),
    photoDialogCanvas: $("photo-dialog-canvas"),
    photoDialogCaption: $("photo-dialog-caption"),
    closePhotoDialog: $("close-photo-dialog"),
  };

  const ui = uiMod.createViewHelper(els, qrMod);

  // Volatile RAM-only multi-room state
  const rooms = new Map();
  let selectedRoomId = null;
  let nextRoomIndex = 1;
  let pendingInvite = null;
  let countdownTimer = null;
  let clipboardInterval = null;
  let clipboardClearAtMs = 0;
  let isCreating = false;
  let isJoining = false;
  let isLookingUp = false;
  let inspectSeq = 0;
  let inspectAbortController = null;
  let privacyBlurEnabled = true;
  let lastEscapeMs = 0;
  let presenceChannel = null;
  let burnAllArmed = false;
  let burnAllArmedTimer = null;

  function getActiveRoom() {
    return selectedRoomId ? (rooms.get(selectedRoomId) || null) : null;
  }

  function allocateRoomLabel() {
    return `Room ${nextRoomIndex++}`;
  }

  function isViewVisible(el) {
    return Boolean(el && !el.classList.contains("is-hidden"));
  }

  function isViewingRoom(room) {
    return Boolean(
      room &&
      selectedRoomId === room.roomId &&
      (isViewVisible(els.viewChat) || isViewVisible(els.viewWaiting))
    );
  }

  function isChatFocusedForRoom(room) {
    return Boolean(
      room &&
      selectedRoomId === room.roomId &&
      isViewVisible(els.viewChat) &&
      !document.hidden &&
      (typeof document.hasFocus !== "function" || document.hasFocus())
    );
  }

  // Anonymous multi-tab guard (zero secrets, room IDs, or tokens broadcast)
  if (typeof BroadcastChannel === "function") {
    try {
      presenceChannel = new BroadcastChannel("tunnel-presence-v1");
      presenceChannel.addEventListener("message", (ev) => {
        if (ev && ev.data && ev.data.type === "room-active" && rooms.size > 0) {
          els.multiTabWarning.classList.remove("is-hidden");
        }
      });
    } catch (_) {
      presenceChannel = null;
    }
  }

  function saveSelectedComposerDraft() {
    const room = getActiveRoom();
    if (room && isViewVisible(els.viewChat)) {
      room.composerDraft = els.messageInput.value;
    }
  }

  function updatePrivacyCurtain() {
    if (!els.viewChat) return;
    const obscured =
      privacyBlurEnabled &&
      Boolean(getActiveRoom()) &&
      (document.hidden || !document.hasFocus());
    els.viewChat.classList.toggle("privacy-curtain-active", obscured);
  }

  function resetBurnAllArm() {
    burnAllArmed = false;
    if (burnAllArmedTimer) {
      clearTimeout(burnAllArmedTimer);
      burnAllArmedTimer = null;
    }
    if (els.panicBurnAllBtn) {
      els.panicBurnAllBtn.classList.remove("is-armed");
    }
  }

  function renderRoomsStrip() {
    if (!els.roomsStrip || !els.roomsTabs) return;
    if (rooms.size === 0) {
      resetBurnAllArm();
      els.roomsStrip.classList.add("is-hidden");
      els.roomsTabs.replaceChildren();
      return;
    }
    els.roomsStrip.classList.remove("is-hidden");
    const frag = document.createDocumentFragment();
    for (const room of rooms.values()) {
      const btn = document.createElement("button");
      btn.type = "button";
      const isActive = isViewingRoom(room);
      btn.className = `room-tab${isActive ? " is-active" : ""}`;
      btn.setAttribute("role", "tab");
      btn.setAttribute("aria-selected", String(isActive));

      const dot = document.createElement("span");
      dot.className = "room-tab-dot";
      if (room.connectionState === "offline") {
        dot.classList.add("is-offline");
      } else if (!room.session) {
        dot.classList.add("is-waiting");
      } else if (room.connectionState === "reconnecting") {
        dot.classList.add("is-reconnecting");
      }
      dot.setAttribute("aria-hidden", "true");
      btn.appendChild(dot);

      const labelSpan = document.createElement("span");
      labelSpan.textContent = room.label;
      btn.appendChild(labelSpan);

      const timerSpan = document.createElement("span");
      timerSpan.className = "room-tab-timer";
      timerSpan.dataset.roomId = room.roomId;
      timerSpan.textContent = uiMod.formatRemainingMs(uiMod.remainingRoomMs(room));
      btn.appendChild(timerSpan);

      if (room.unreadCount > 0) {
        const unreadSpan = document.createElement("span");
        unreadSpan.className = "room-tab-unread";
        unreadSpan.textContent = room.unreadCount > 99 ? "99+" : String(room.unreadCount);
        btn.appendChild(unreadSpan);
      }

      btn.addEventListener("click", () => selectRoom(room.roomId));
      frag.appendChild(btn);
    }
    els.roomsTabs.replaceChildren(frag);

    if (els.newRoomTabBtn) {
      const atLimit = rooms.size >= MAX_CONCURRENT_ROOMS;
      els.newRoomTabBtn.disabled = atLimit;
      els.newRoomTabBtn.title = atLimit
        ? `Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached`
        : "Open another encrypted room";
    }
    if (els.panicBurnAllBtn) {
      els.panicBurnAllBtn.classList.toggle("is-armed", burnAllArmed);
      if (burnAllArmed) {
        els.panicBurnAllBtn.textContent = "Confirm Burn All!";
      } else {
        els.panicBurnAllBtn.textContent = rooms.size > 1 ? `Burn All (${rooms.size})` : "Burn All";
      }
    }
  }

  function updateRoomsStripTimers() {
    if (!els.roomsTabs || rooms.size === 0) return;
    const spans = els.roomsTabs.querySelectorAll(".room-tab-timer[data-room-id]");
    if (spans.length !== rooms.size) {
      renderRoomsStrip();
      return;
    }
    for (const span of spans) {
      const room = rooms.get(span.dataset.roomId);
      if (!room) {
        renderRoomsStrip();
        return;
      }
      span.textContent = uiMod.formatRemainingMs(uiMod.remainingRoomMs(room));
    }
  }

  function clearClipboardTimer() {
    if (clipboardInterval) {
      clearInterval(clipboardInterval);
      clipboardInterval = null;
    }
    clipboardClearAtMs = 0;
    if (els.clipboardTimer) {
      els.clipboardTimer.textContent = "";
      els.clipboardTimer.classList.add("is-hidden");
    }
  }

  function startClipboardClearCountdown() {
    clearClipboardTimer();
    clipboardClearAtMs = Date.now() + CLIPBOARD_CLEAR_SECONDS * 1000;
    const tick = () => {
      const rem = Math.max(0, Math.ceil((clipboardClearAtMs - Date.now()) / 1000));
      if (rem <= 0) {
        clearClipboardTimer();
        if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
          navigator.clipboard.writeText("").catch(() => {});
        }
        return;
      }
      if (els.clipboardTimer) {
        els.clipboardTimer.textContent = `Clipboard auto-clears in ${rem}s`;
        els.clipboardTimer.classList.remove("is-hidden");
      }
    };
    tick();
    clipboardInterval = setInterval(tick, 1000);
  }

  function markUserActivity() {
    const room = getActiveRoom();
    if (room) room.lastUserActivityMs = Date.now();
  }

  if (navigator.share) {
    els.shareInviteBtn.classList.remove("is-hidden");
  }

  function cancelPendingInspect() {
    inspectSeq++;
    if (inspectAbortController) {
      inspectAbortController.abort();
      inspectAbortController = null;
    }
  }

  function wipeImageBytes(image) {
    if (image && image.bytes instanceof Uint8Array) {
      image.bytes.fill(0);
    }
  }

  function destroyRoomMemory(room) {
    if (!room) return;
    if (room.pollTimer) {
      clearTimeout(room.pollTimer);
      room.pollTimer = null;
    }
    if (room.abortController) room.abortController.abort();
    if (room.session) room.session.wipe();
    if (room.pendingPhoto) wipeImageBytes(room.pendingPhoto);
    if (room.pendingOutbound && room.pendingOutbound.image) {
      wipeImageBytes(room.pendingOutbound.image);
    }
    if (Array.isArray(room.messages)) {
      for (const m of room.messages) {
        if (m && m.image) wipeImageBytes(m.image);
      }
    }
    room.session = null;
    room.keyPair = null;
    room.hostPubB64u = "";
    room.guestPubB64u = null;
    room.passphrase = "";
    room.authToken = "";
    room.joinToken = "";
    room.inviteUrl = "";
    room.shortCodeDisplay = "";
    room.shortCodeExpirySec = 0;
    room.pendingPhoto = null;
    room.pendingOutbound = null;
    room.messages = [];
    room.composerDraft = "";
    room.isPolling = false;
    room.isSending = false;
  }

  function pushRoomMessage(room, msgRecord) {
    room.messages.push(msgRecord);
    if (room.messages.length > uiMod.MAX_RENDERED_BUBBLES) {
      const evicted = room.messages.splice(0, room.messages.length - uiMod.MAX_RENDERED_BUBBLES);
      for (const m of evicted) {
        if (m && m.image) wipeImageBytes(m.image);
      }
    }
    let imageCount = 0;
    for (const m of room.messages) {
      if (m && m.image) imageCount++;
    }
    if (imageCount > MAX_IMAGES_PER_ROOM) {
      let excess = imageCount - MAX_IMAGES_PER_ROOM;
      for (const m of room.messages) {
        if (excess <= 0) break;
        if (m && m.image) {
          wipeImageBytes(m.image);
          m.image = null;
          if (!m.text) m.text = "[Photo expired from RAM]";
          excess--;
        }
      }
    }
  }

  function renderWaitingRoom(room) {
    els.inviteUrlText.textContent = room.inviteUrl || "";
    try {
      ui.renderQr(room.inviteUrl);
      els.inviteQrCanvas.classList.remove("is-hidden");
    } catch (_) {
      els.inviteQrCanvas.classList.add("is-hidden");
    }
    if (room.shortCodeDisplay && room.shortCodeExpirySec > Math.floor(Date.now() / 1000)) {
      const left = Math.max(0, room.shortCodeExpirySec - Math.floor(Date.now() / 1000));
      els.shortCodeDisplay.textContent = room.shortCodeDisplay;
      els.shortCodeExpiry.textContent = `${Math.floor(left / 60)}:${String(left % 60).padStart(2, "0")}`;
      els.shortCodeBox.classList.remove("is-hidden");
      els.genShortCodeBtn.textContent = "Regenerate 10-Char Pairing Code (5m)";
    } else {
      els.shortCodeBox.classList.add("is-hidden");
      els.shortCodeDisplay.textContent = "—";
      els.shortCodeExpiry.textContent = "";
      els.genShortCodeBtn.textContent = "Generate 10-Char Pairing Code (5m)";
    }
    els.headerTimer.textContent = uiMod.formatRemainingMs(uiMod.remainingRoomMs(room));
    ui.showView(els.viewWaiting);
  }

  function renderChatRoom(room) {
    ui.clearVanishQueue();
    ui.resetMessagesList();
    // Make viewChat visible first so isChatFocusedForRoom & scrollHeight reflect live layout.
    ui.showView(els.viewChat);
    const shouldArmNow = isChatFocusedForRoom(room);
    const now = Date.now();
    for (const m of room.messages) {
      if (m.vanishSec > 0 && m.vanishAtMs === null && shouldArmNow) {
        m.vanishAtMs = now + m.vanishSec * 1000;
      }
      ui.appendMessageBubble({
        text: m.text,
        ts: m.ts,
        isMe: m.isMe,
        seq: m.seq,
        vanishSec: m.vanishSec,
        vanishAtMs: m.vanishAtMs,
        image: m.image || null,
      });
    }
    ui.updateAckStatus(room.peerAckSeq || 0);
    els.messageInput.value = room.composerDraft || "";
    els.sendBtn.disabled = Boolean(room.isSending);
    ui.setPendingOutboundState(Boolean(room.pendingOutbound));
    ui.setPendingPhotoPreview(room.pendingOutbound ? room.pendingOutbound.image : room.pendingPhoto);
    if (els.attachPhotoBtn) {
      els.attachPhotoBtn.disabled = Boolean(room.isSending || room.pendingOutbound);
    }
    if (els.photoPreviewClear) {
      els.photoPreviewClear.disabled = Boolean(room.isSending || room.pendingOutbound);
    }
    ui.setSafetyCode(room.session.safetyCode);
    ui.setConnectionState(room.connectionState || "connected");
    if (els.shortCodeSasBanner) {
      els.shortCodeSasBanner.classList.toggle("is-hidden", !room.joinedViaShortCode);
    }
    if (els.panicHint) {
      els.panicHint.textContent = "Press Esc twice to panic-burn room";
    }
    els.headerTimer.textContent = uiMod.formatRemainingMs(uiMod.remainingRoomMs(room));
    updatePrivacyCurtain();
  }

  function selectRoom(roomId) {
    const room = rooms.get(roomId);
    if (!room) return;
    if (selectedRoomId !== roomId) {
      saveSelectedComposerDraft();
    }
    selectedRoomId = roomId;
    room.unreadCount = 0;
    room.lastUserActivityMs = Date.now();
    lastEscapeMs = 0;
    if (els.safetyDialog && els.safetyDialog.open) {
      els.safetyDialog.close();
    }
    ui.closePhotoDialog();
    ui.showError("");
    if (room.session) {
      ui.clearWaitingDom();
      renderChatRoom(room);
      if (!document.hidden) els.messageInput.focus();
    } else {
      ui.clearVanishQueue();
      renderWaitingRoom(room);
    }
    renderRoomsStrip();
    if (!room.isPolling && !room.pollHalted) {
      scheduleNextPollFor(room, 150);
    }
  }

  function openLobbyKeepRooms() {
    saveSelectedComposerDraft();
    selectedRoomId = null;
    lastEscapeMs = 0;
    if (els.safetyDialog && els.safetyDialog.open) {
      els.safetyDialog.close();
    }
    ui.closePhotoDialog();
    ui.clearVanishQueue();
    ui.showError("");
    ui.showView(els.viewLobby);
    updatePrivacyCurtain();
    renderRoomsStrip();
  }

  function cancelPendingJoin() {
    cancelPendingInspect();
    pendingInvite = null;
    els.joinPassphraseInput.value = "";
    ui.showError("");
    const current = getActiveRoom();
    if (current) {
      selectRoom(current.roomId);
    } else {
      openLobbyKeepRooms();
    }
  }

  function stopGlobalTimersIfEmpty() {
    if (rooms.size === 0 && countdownTimer) {
      clearInterval(countdownTimer);
      countdownTimer = null;
    }
  }

  function finalizeAllRoomsEmpty(reasonText, goToBurned) {
    stopGlobalTimersIfEmpty();
    const hadClipboardCountdown = clipboardClearAtMs > 0;
    clearClipboardTimer();
    if (hadClipboardCountdown && navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText("").catch(() => {});
    }
    ui.clearVanishQueue();
    ui.closePhotoDialog();
    ui.setPendingPhotoPreview(null);
    if (els.photoFileInput) els.photoFileInput.value = "";
    if (els.attachPhotoBtn) els.attachPhotoBtn.disabled = false;
    if (els.photoPreviewClear) els.photoPreviewClear.disabled = false;
    notifications.reset();
    lastEscapeMs = 0;
    resetBurnAllArm();
    if (els.multiTabWarning) els.multiTabWarning.classList.add("is-hidden");
    if (els.shortCodeSasBanner) els.shortCodeSasBanner.classList.add("is-hidden");
    if (els.panicHint) els.panicHint.textContent = "Press Esc twice to panic-burn room";
    ui.setConnectionState("connected");
    pendingInvite = null;
    isCreating = false;
    isJoining = false;
    isLookingUp = false;
    els.sendBtn.disabled = false;
    ui.setPendingOutboundState(false);
    ui.clearWaitingDom();
    ui.setSafetyCode("—");
    if (els.safetyDialog && els.safetyDialog.open) {
      els.safetyDialog.close();
    }
    ui.resetMessagesList();
    els.joinLinkInput.value = "";
    if (els.joinCodeInput) els.joinCodeInput.value = "";
    els.messageInput.value = "";
    els.createPassphraseInput.value = "";
    els.joinPassphraseInput.value = "";
    updatePrivacyCurtain();
    renderRoomsStrip();
    if (window.location.pathname.startsWith("/r/") || window.location.hash) {
      window.history.replaceState(null, "", "/");
    }
    if (goToBurned) {
      ui.showError("");
      els.burnedReason.textContent = reasonText || uiMod.DEFAULT_BURNED_TEXT;
      ui.showView(els.viewBurned);
    } else {
      ui.showError("");
      ui.showView(els.viewLobby);
    }
  }

  function removeAndWipeRoom(roomId, reasonText) {
    const room = rooms.get(roomId);
    if (!room) return;
    const wasSelected = selectedRoomId === roomId;
    rooms.delete(roomId);
    destroyRoomMemory(room);

    if (rooms.size === 0) {
      selectedRoomId = null;
      finalizeAllRoomsEmpty(reasonText, true);
      return;
    }

    if (wasSelected) {
      ui.closePhotoDialog();
      const next = rooms.values().next().value;
      selectedRoomId = next.roomId;
      next.unreadCount = 0;
      if (next.session) {
        ui.clearWaitingDom();
        renderChatRoom(next);
      } else {
        ui.clearVanishQueue();
        renderWaitingRoom(next);
      }
    }
    renderRoomsStrip();
    if (reasonText) ui.showError(reasonText);
  }

  function wipeLocalSession(reasonText, goToBurned = true) {
    if (!goToBurned && rooms.size > 0) {
      cancelPendingJoin();
      return;
    }
    cancelPendingInspect();
    for (const room of rooms.values()) {
      destroyRoomMemory(room);
    }
    rooms.clear();
    selectedRoomId = null;
    finalizeAllRoomsEmpty(reasonText, goToBurned);
  }

  function ensureCountdownRunning() {
    if (countdownTimer || rooms.size === 0) return;
    const tick = () => {
      if (rooms.size === 0) {
        stopGlobalTimersIfEmpty();
        return;
      }
      const now = Date.now();
      const nowSec = Math.floor(now / 1000);
      for (const room of Array.from(rooms.values())) {
        const remMs = uiMod.remainingRoomMs(room);
        if (remMs <= 0) {
          removeAndWipeRoom(room.roomId, `${room.label} lifetime expired. Keys and messages have been wiped.`);
          continue;
        }
        if (room.idleBurnSec > 0) {
          const idleMs = now - (room.lastUserActivityMs || now);
          if (idleMs >= room.idleBurnSec * 1000) {
            const { roomId, authToken, label } = room;
            removeAndWipeRoom(roomId, `${label} auto-burned after idle timeout.`);
            api.burnRoomWithRetry({ roomId, authToken }).catch(() => {});
            continue;
          }
        }
        if (room.shortCodeExpirySec > 0) {
          const left = Math.max(0, room.shortCodeExpirySec - nowSec);
          if (left <= 0) {
            room.shortCodeExpirySec = 0;
            room.shortCodeDisplay = "";
            if (selectedRoomId === room.roomId && isViewVisible(els.viewWaiting)) {
              els.shortCodeBox.classList.add("is-hidden");
              els.shortCodeDisplay.textContent = "—";
            }
          } else if (selectedRoomId === room.roomId && isViewVisible(els.viewWaiting) && !els.shortCodeBox.classList.contains("is-hidden")) {
            els.shortCodeExpiry.textContent = `${Math.floor(left / 60)}:${String(left % 60).padStart(2, "0")}`;
          }
        }
        if (room.messages.length > 0) {
          const kept = [];
          for (const m of room.messages) {
            if (m.vanishAtMs === null || now < m.vanishAtMs) {
              kept.push(m);
            } else if (m.image) {
              wipeImageBytes(m.image);
            }
          }
          room.messages = kept;
        }
      }
      const current = getActiveRoom();
      if (current && isViewingRoom(current)) {
        els.headerTimer.textContent = uiMod.formatRemainingMs(uiMod.remainingRoomMs(current));
      }
      updateRoomsStripTimers();
    };
    tick();
    countdownTimer = setInterval(tick, 1000);
  }

  function scheduleNextPollFor(room, delayMs) {
    if (!room || rooms.get(room.roomId) !== room || room.pollHalted) return;
    if (room.pollTimer) clearTimeout(room.pollTimer);
    room.pollTimer = setTimeout(() => runPollOnceFor(room), delayMs);
  }

  function nextAdaptiveDelay(room) {
    if (!room) return BACKGROUND_POLL_MS;
    if (room.consecutiveErrors > 0) {
      const exp = Math.min(30_000, 2000 * Math.pow(2, room.consecutiveErrors - 1));
      const jitter = Math.floor(Math.random() * 600);
      return exp + jitter;
    }
    if (document.hidden || selectedRoomId !== room.roomId) return BACKGROUND_POLL_MS;
    if (!room.session) return 3000;
    const idleMs = Date.now() - room.lastActivityMs;
    if (idleMs < 30_000) return 2000;
    if (idleMs < 120_000) return 4000;
    return 6000;
  }

  async function runPollOnceFor(room) {
    if (!room || rooms.get(room.roomId) !== room || room.isPolling) return;
    if (uiMod.remainingRoomMs(room) <= 0) {
      removeAndWipeRoom(room.roomId, `${room.label} lifetime expired. Keys and messages have been wiped.`);
      return;
    }

    room.isPolling = true;
    let nextDelay = null;
    try {
      const { ok, status, data } = await api.pollRoom({
        roomId: room.roomId,
        authToken: room.authToken,
        ackSeq: room.lastAckSeq,
        signal: room.abortController.signal,
      });
      if (rooms.get(room.roomId) !== room) return;

      if (status === 404) {
        removeAndWipeRoom(room.roomId, `Your peer burned ${room.label} (or it expired). Keys and messages were wiped.`);
        return;
      }
      if (status === 401 || status === 403) {
        removeAndWipeRoom(room.roomId, `${room.label} authorization was rejected or revoked. Keys and messages were wiped.`);
        return;
      }
      if (!ok) {
        room.consecutiveErrors = Math.min(6, (room.consecutiveErrors || 0) + 1);
        room.connectionState = navigator.onLine === false ? "offline" : "reconnecting";
        if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
          ui.setConnectionState(room.connectionState);
        }
        renderRoomsStrip();
        nextDelay = null;
        return;
      }

      room.consecutiveErrors = 0;
      room.hasPendingAckBurn = false;
      room.connectionState = "connected";
      if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
        ui.setConnectionState("connected");
      }
      if (typeof data.peer_ack_seq === "number" && data.peer_ack_seq >= 0) {
        room.peerAckSeq = Math.max(room.peerAckSeq || 0, data.peer_ack_seq);
        if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
          ui.updateAckStatus(room.peerAckSeq);
        }
      }

      if (data.status === "paired" && !room.session && data.guest_pub) {
        let session;
        try {
          session = await cryptoMod.createRatchetSession({
            role: "host",
            roomId: room.roomId,
            selfPrivateKey: room.keyPair.privateKey,
            hostPubB64u: room.hostPubB64u,
            guestPubB64u: data.guest_pub,
            passphrase: room.passphrase,
          });
        } catch (err) {
          if (rooms.get(room.roomId) === room) {
            const { roomId, authToken, label } = room;
            const reason = (err && err.message) || "Invalid peer public key received during pairing.";
            removeAndWipeRoom(roomId, `${label}: ${reason} Room was wiped for safety.`);
            api.burnRoomWithRetry({ roomId, authToken }).catch(() => {});
          }
          return;
        }
        if (rooms.get(room.roomId) !== room) {
          session.wipe();
          return;
        }
        room.session = session;
        room.joinedViaShortCode = Boolean(room.shortCodeGenerated);
        // Destroy ephemeral ECDH key material & invite secrets immediately after deriving ratchet chains.
        room.keyPair = null;
        room.hostPubB64u = "";
        room.guestPubB64u = null;
        room.passphrase = "";
        room.joinToken = "";
        room.inviteUrl = "";
        room.shortCodeDisplay = "";
        room.shortCodeExpirySec = 0;
        room.lastActivityMs = Date.now();
        if (selectedRoomId === room.roomId && isViewVisible(els.viewWaiting)) {
          ui.clearWaitingDom();
          renderChatRoom(room);
          if (!document.hidden) els.messageInput.focus();
        } else {
          room.unreadCount += 1;
        }
        renderRoomsStrip();
        notifications.notifyEvent("paired");
      }

      if (room.session && Array.isArray(data.messages) && data.messages.length > 0) {
        let highestAck = room.lastAckSeq;
        let newPeerCount = 0;
        const canStartVanishNow = isChatFocusedForRoom(room);
        for (const msg of data.messages) {
          if (rooms.get(room.roomId) !== room) return;
          if (!msg || typeof msg !== "object" || !Number.isInteger(msg.seq) || msg.seq <= 0) continue;
          if (msg.seq <= room.session.getRecvSeq()) {
            highestAck = Math.max(highestAck, msg.seq);
            continue;
          }
          try {
            const dec = await room.session.decryptMessage(msg);
            if (rooms.get(room.roomId) !== room) return;
            const vanishAtMs = room.vanishSec > 0
              ? (canStartVanishNow ? Date.now() + room.vanishSec * 1000 : null)
              : null;
            const record = {
              text: dec.text,
              ts: dec.ts,
              isMe: false,
              seq: dec.seq,
              vanishSec: room.vanishSec,
              vanishAtMs,
              image: dec.image || null,
            };
            pushRoomMessage(room, record);
            if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
              ui.appendMessageBubble(record);
            } else {
              room.unreadCount += 1;
            }
            highestAck = Math.max(highestAck, dec.seq);
            newPeerCount++;
            room.consecutiveDecryptErrors = 0;
            room.lastActivityMs = Date.now();
          } catch (err) {
            if (rooms.get(room.roomId) === room) {
              const code = err && err.code;
              if (code === "DECRYPT_ERROR" || code === "SEQUENCE_ERROR") {
                room.consecutiveDecryptErrors = (room.consecutiveDecryptErrors || 0) + 1;
                if (room.consecutiveDecryptErrors >= 3) {
                  room.pollHalted = true;
                  ui.showError(
                    `${room.label}: Polling stopped after 3 consecutive decryption or sequence errors. Verify your passphrase or burn this room and start a new one.`
                  );
                  return;
                }
              }
              ui.showError(`${room.label}: ${(err && err.message) || "Decryption failed — verify your shared passphrase matches."}`);
            }
            break;
          }
        }
        if (newPeerCount > 0) {
          renderRoomsStrip();
          notifications.notifyEvent("message", newPeerCount);
        }
        if (highestAck > room.lastAckSeq) {
          room.lastAckSeq = highestAck;
          room.hasPendingAckBurn = true;
          // Immediate ack-and-burn poll so delivered ciphertexts vanish from server right away.
          nextDelay = 200;
          return;
        }
      }
    } catch (_) {
      if (rooms.get(room.roomId) === room) {
        room.consecutiveErrors = Math.min(6, (room.consecutiveErrors || 0) + 1);
        room.connectionState = navigator.onLine === false ? "offline" : "reconnecting";
        if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
          ui.setConnectionState(room.connectionState);
        }
        renderRoomsStrip();
      }
    } finally {
      room.isPolling = false;
      if (rooms.get(room.roomId) === room) {
        scheduleNextPollFor(room, nextDelay !== null ? nextDelay : nextAdaptiveDelay(room));
      }
    }
  }

  async function createRoom() {
    if (isCreating) return;
    if (rooms.size >= MAX_CONCURRENT_ROOMS) {
      ui.showError(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached. Burn a room or click Burn All first.`);
      return;
    }
    cancelPendingInspect();
    ui.showError("");
    const usePass = els.usePassphraseToggle.checked;
    const passphrase = usePass ? els.createPassphraseInput.value.trim() : "";
    if (usePass && !passphrase) {
      ui.showError("Enter a shared passphrase or uncheck the passphrase option.");
      return;
    }

    isCreating = true;
    els.startChatBtn.disabled = true;
    els.startChatBtn.textContent = "Generating E2EE keys…";
    try {
      const kp = await cryptoMod.generateKeyPair();
      const ttlSeconds = parseInt(els.ttlSelect.value, 10) || 3600;
      const vanishSec = parseInt(els.vanishSelect.value, 10) || 0;
      const idleBurnSec = els.idleBurnSelect ? (parseInt(els.idleBurnSelect.value, 10) || 0) : 0;
      const { ok, status, data } = await api.createRoom({
        ttlSeconds,
        hostPubFp: kp.pubFingerprint,
        passphraseRequired: usePass,
      });
      if (!ok) throw new Error(data.error || `Failed to create room (HTTP ${status}).`);

      if (rooms.size >= MAX_CONCURRENT_ROOMS) {
        api.burnRoomWithRetry({ roomId: data.room_id, authToken: data.host_token }).catch(() => {});
        throw new Error(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached.`);
      }

      const inviteUrl = api.buildInviteUrl({
        origin: window.location.origin,
        roomId: data.room_id,
        joinToken: data.join_token,
        hostPubB64u: kp.publicKeyB64u,
        passphraseRequired: usePass,
      });

      const newRoom = {
        roomId: data.room_id,
        label: allocateRoomLabel(),
        role: "host",
        authToken: data.host_token,
        joinToken: data.join_token,
        inviteUrl,
        hostPubB64u: kp.publicKeyB64u,
        guestPubB64u: null,
        keyPair: kp,
        passphrase,
        passphraseRequired: usePass,
        shortCodeGenerated: false,
        shortCodeDisplay: "",
        shortCodeExpirySec: 0,
        joinedViaShortCode: false,
        expiresAt: data.expires_at,
        ...uiMod.computeExpiryState(data.expires_at, data.server_time),
        vanishSec,
        idleBurnSec,
        session: null,
        lastAckSeq: 0,
        peerAckSeq: 0,
        lastActivityMs: Date.now(),
        lastUserActivityMs: Date.now(),
        consecutiveErrors: 0,
        consecutiveDecryptErrors: 0,
        pollHalted: false,
        hasPendingAckBurn: false,
        isPolling: false,
        isSending: false,
        pollTimer: null,
        pendingPhoto: null,
        pendingOutbound: null,
        abortController: new AbortController(),
        messages: [],
        composerDraft: "",
        unreadCount: 0,
        connectionState: "connected",
      };
      rooms.set(newRoom.roomId, newRoom);
      selectedRoomId = newRoom.roomId;
      if (presenceChannel) {
        try {
          presenceChannel.postMessage({ type: "room-active" });
        } catch (_) {}
      }
      els.createPassphraseInput.value = "";
      ui.clearVanishQueue();
      renderWaitingRoom(newRoom);
      renderRoomsStrip();
      ensureCountdownRunning();
      scheduleNextPollFor(newRoom, 1500);
    } catch (err) {
      ui.showError((err && err.message) || "Could not start room.");
    } finally {
      isCreating = false;
      els.startChatBtn.disabled = false;
      els.startChatBtn.textContent = "Create Private Room";
    }
  }

  async function inspectInvite(parsed) {
    if (rooms.has(parsed.roomId)) {
      selectRoom(parsed.roomId);
      return;
    }
    if (rooms.size >= MAX_CONCURRENT_ROOMS) {
      ui.showError(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached. Burn a room or click Burn All first.`);
      return;
    }
    cancelPendingInspect();
    const mySeq = inspectSeq;
    const ac = new AbortController();
    inspectAbortController = ac;
    els.joinLinkBtn.disabled = true;
    ui.showError("");
    try {
      await cryptoMod.validateRawPublicKey(parsed.hostPubB64u);
      if (mySeq !== inspectSeq) return;

      const { ok, status, data: meta } = await api.fetchRoomMeta({
        roomId: parsed.roomId,
        joinToken: parsed.joinToken,
        signal: ac.signal,
      });
      if (mySeq !== inspectSeq) return;
      if (!ok) throw new Error(meta.error || `Invite room not found or expired (HTTP ${status}).`);
      if (meta.status !== "waiting") {
        throw new Error("This invite link has already been claimed by someone else.");
      }
      const computedFp = await cryptoMod.computeFingerprint(parsed.hostPubB64u);
      if (mySeq !== inspectSeq) return;
      if (computedFp !== String(meta.host_pub_fp || "").toLowerCase()) {
        throw new Error("Invite public key fingerprint mismatch — link may be tampered.");
      }

      pendingInvite = {
        ...parsed,
        passphraseRequired: Boolean(meta.passphrase_required || parsed.passphraseHint),
        expiresAt: meta.expires_at,
        serverTime: meta.server_time,
      };
      els.joinPassphraseWrap.classList.toggle("is-hidden", !pendingInvite.passphraseRequired);
      els.joinPassphraseInput.value = "";
      saveSelectedComposerDraft();
      ui.showView(els.viewJoinConfirm);
    } catch (err) {
      if (mySeq === inspectSeq && (!err || err.name !== "AbortError")) {
        ui.showError((err && err.message) || "Invalid invite link.");
        if (!getActiveRoom()) ui.showView(els.viewLobby);
      }
    } finally {
      if (mySeq === inspectSeq) {
        inspectAbortController = null;
        els.joinLinkBtn.disabled = false;
      }
    }
  }

  async function confirmJoin() {
    if (!pendingInvite || isJoining) return;
    if (rooms.has(pendingInvite.roomId)) {
      const existingId = pendingInvite.roomId;
      pendingInvite = null;
      selectRoom(existingId);
      return;
    }
    if (rooms.size >= MAX_CONCURRENT_ROOMS) {
      ui.showError(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached. Burn a room or click Burn All first.`);
      return;
    }
    ui.showError("");
    const invite = pendingInvite;
    const passphrase = invite.passphraseRequired ? els.joinPassphraseInput.value.trim() : "";
    if (invite.passphraseRequired && !passphrase) {
      ui.showError("This room requires the shared passphrase.");
      return;
    }

    isJoining = true;
    els.confirmJoinBtn.disabled = true;
    els.confirmJoinBtn.textContent = "Connecting…";
    try {
      const kp = await cryptoMod.generateKeyPair();
      const { ok, status, data } = await api.joinRoom({
        roomId: invite.roomId,
        joinToken: invite.joinToken,
        guestPubB64u: kp.publicKeyB64u,
      });
      if (!ok) throw new Error(data.error || `Failed to join room (HTTP ${status}).`);

      if (rooms.size >= MAX_CONCURRENT_ROOMS) {
        api.burnRoomWithRetry({ roomId: invite.roomId, authToken: data.guest_token }).catch(() => {});
        throw new Error(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached.`);
      }

      const session = await cryptoMod.createRatchetSession({
        role: "guest",
        roomId: invite.roomId,
        selfPrivateKey: kp.privateKey,
        hostPubB64u: invite.hostPubB64u,
        guestPubB64u: kp.publicKeyB64u,
        passphrase,
      });

      const newRoom = {
        roomId: invite.roomId,
        label: allocateRoomLabel(),
        role: "guest",
        authToken: data.guest_token,
        joinToken: "",
        inviteUrl: "",
        hostPubB64u: "",
        guestPubB64u: null,
        keyPair: null,
        passphrase: "",
        passphraseRequired: false,
        shortCodeGenerated: false,
        shortCodeDisplay: "",
        shortCodeExpirySec: 0,
        joinedViaShortCode: Boolean(invite.joinedViaShortCode),
        expiresAt: data.expires_at,
        ...uiMod.computeExpiryState(data.expires_at, data.server_time),
        vanishSec: parseInt(els.joinVanishSelect.value, 10) || 0,
        idleBurnSec: els.idleBurnSelect ? (parseInt(els.idleBurnSelect.value, 10) || 0) : 0,
        session,
        lastAckSeq: 0,
        peerAckSeq: 0,
        lastActivityMs: Date.now(),
        lastUserActivityMs: Date.now(),
        consecutiveErrors: 0,
        consecutiveDecryptErrors: 0,
        pollHalted: false,
        hasPendingAckBurn: false,
        isPolling: false,
        isSending: false,
        pollTimer: null,
        pendingPhoto: null,
        pendingOutbound: null,
        abortController: new AbortController(),
        messages: [],
        composerDraft: "",
        unreadCount: 0,
        connectionState: "connected",
      };
      rooms.set(newRoom.roomId, newRoom);
      selectedRoomId = newRoom.roomId;
      pendingInvite = null;
      els.joinPassphraseInput.value = "";
      els.joinLinkInput.value = "";
      if (els.joinCodeInput) els.joinCodeInput.value = "";
      window.history.replaceState(null, "", "/");

      if (presenceChannel) {
        try {
          presenceChannel.postMessage({ type: "room-active" });
        } catch (_) {}
      }
      renderChatRoom(newRoom);
      renderRoomsStrip();
      ensureCountdownRunning();
      scheduleNextPollFor(newRoom, 800);
      if (!document.hidden) els.messageInput.focus();
    } catch (err) {
      ui.showError((err && err.message) || "Could not join room.");
    } finally {
      isJoining = false;
      els.confirmJoinBtn.disabled = false;
      els.confirmJoinBtn.textContent = "Connect Now";
    }
  }

  function clearRoomPendingPhoto(room) {
    if (!room) return;
    if (room.pendingPhoto) {
      wipeImageBytes(room.pendingPhoto);
      room.pendingPhoto = null;
    }
    if (selectedRoomId === room.roomId) {
      ui.setPendingPhotoPreview(null);
      if (els.photoFileInput) els.photoFileInput.value = "";
    }
  }

  async function handleSelectedPhotoFile(file) {
    const room = getActiveRoom();
    if (!room || !room.session || room.isSending || room.pendingOutbound) return;
    if (!file) return;
    markUserActivity();
    ui.showError("");
    if (els.attachPhotoBtn) els.attachPhotoBtn.disabled = true;
    try {
      const encoded = await uiMod.compressImageFile(file, api.MAX_IMAGE_BYTES);
      if (rooms.get(room.roomId) !== room || !room.session || room.pendingOutbound) {
        wipeImageBytes(encoded);
        return;
      }
      if (room.pendingPhoto) wipeImageBytes(room.pendingPhoto);
      room.pendingPhoto = encoded;
      if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
        ui.setPendingPhotoPreview(encoded);
      }
    } catch (err) {
      if (rooms.get(room.roomId) === room) {
        ui.showError((err && err.message) || "Could not attach photo.");
      }
    } finally {
      if (els.photoFileInput) els.photoFileInput.value = "";
      if (selectedRoomId === room.roomId && els.attachPhotoBtn) {
        els.attachPhotoBtn.disabled = Boolean(room.isSending || room.pendingOutbound);
      }
    }
  }

  async function sendMessage(e) {
    e.preventDefault();
    const room = getActiveRoom();
    if (!room || !room.session || room.isSending) return;
    if (uiMod.remainingRoomMs(room) <= 0) {
      removeAndWipeRoom(room.roomId, `${room.label} lifetime expired. Keys and messages have been wiped.`);
      return;
    }

    const text = room.pendingOutbound ? room.pendingOutbound.text : els.messageInput.value.trim();
    const photo = room.pendingOutbound ? room.pendingOutbound.image : room.pendingPhoto;
    if (!text && !photo) return;

    if (!room.pendingOutbound) {
      const encodedBytes = api.measureEncodedPayloadBytes(text);
      if (encodedBytes > api.MAX_PLAINTEXT_BYTES) {
        ui.showError(
          `Message is too large after UTF-8/JSON encoding (${encodedBytes} / ${api.MAX_PLAINTEXT_BYTES} bytes). Shorten it and try again.`
        );
        return;
      }
    }

    ui.showError("");
    room.isSending = true;
    els.sendBtn.disabled = true;
    if (els.attachPhotoBtn) els.attachPhotoBtn.disabled = true;
    if (els.photoPreviewClear) els.photoPreviewClear.disabled = true;
    try {
      if (!room.pendingOutbound) {
        const enc = await room.session.encryptMessage(photo ? { text, image: photo } : text);
        if (rooms.get(room.roomId) !== room) return;
        room.pendingOutbound = { enc, text, image: photo || null, ts: Date.now() };
        room.pendingPhoto = null;
        if (selectedRoomId === room.roomId) ui.setPendingOutboundState(true);
      }

      const outbound = room.pendingOutbound;
      const { ok, status, data } = await api.sendEncryptedMessage({
        roomId: room.roomId,
        authToken: room.authToken,
        payload: outbound.enc,
        signal: room.abortController.signal,
      });
      if (rooms.get(room.roomId) !== room) return;

      if (status === 404) {
        removeAndWipeRoom(room.roomId, `${room.label} was burned or expired while sending.`);
        return;
      }
      if (status === 401 || status === 403) {
        removeAndWipeRoom(room.roomId, `${room.label} authorization was rejected or revoked while sending.`);
        return;
      }
      if (!ok) {
        const detail = data.error || `Failed to send encrypted message (HTTP ${status}).`;
        if (status === 400 || status === 409 || status === 413) {
          throw new Error(`Send rejected (HTTP ${status}): ${detail} You can retry or burn the room.`);
        }
        throw new Error(detail);
      }

      room.pendingOutbound = null;
      room.composerDraft = "";
      const record = {
        text: outbound.text,
        ts: outbound.ts,
        isMe: true,
        seq: outbound.enc.seq,
        vanishSec: room.vanishSec,
        vanishAtMs: room.vanishSec > 0 ? Date.now() + room.vanishSec * 1000 : null,
        image: outbound.image || null,
      };
      pushRoomMessage(room, record);
      if (selectedRoomId === room.roomId && isViewVisible(els.viewChat)) {
        ui.setPendingOutboundState(false);
        ui.setPendingPhotoPreview(null);
        ui.appendMessageBubble(record);
        els.messageInput.value = "";
      }
      room.lastActivityMs = Date.now();
      room.lastUserActivityMs = Date.now();
      scheduleNextPollFor(room, 1500);
    } catch (err) {
      if (rooms.get(room.roomId) === room && (!err || err.name !== "AbortError")) {
        ui.showError((err && err.message) || "Send failed.");
      }
    } finally {
      room.isSending = false;
      if (selectedRoomId === room.roomId) {
        els.sendBtn.disabled = false;
        if (els.attachPhotoBtn) els.attachPhotoBtn.disabled = Boolean(room.pendingOutbound);
        if (els.photoPreviewClear) els.photoPreviewClear.disabled = Boolean(room.pendingOutbound);
        if (isViewVisible(els.viewChat) && !document.hidden) els.messageInput.focus();
      }
    }
  }

  async function burnActiveRoom() {
    const room = getActiveRoom();
    if (!room) return;
    const { roomId, authToken, label } = room;
    const wasLastRoom = rooms.size === 1;
    removeAndWipeRoom(roomId, `You burned ${label}. All messages and keys have been destroyed.`);

    const { confirmed } = await api.burnRoomWithRetry({ roomId, authToken });
    if (!confirmed && wasLastRoom && rooms.size === 0 && isViewVisible(els.viewBurned)) {
      els.burnedReason.textContent =
        "Local keys and messages have been wiped from RAM, though server burn confirmation timed out (room will auto-expire).";
    }
  }

  async function burnAllRooms(reasonText) {
    if (rooms.size === 0) return;
    const targets = Array.from(rooms.values()).map((r) => ({
      roomId: r.roomId,
      authToken: r.authToken,
    }));
    const count = targets.length;
    cancelPendingInspect();
    for (const room of rooms.values()) {
      destroyRoomMemory(room);
    }
    rooms.clear();
    selectedRoomId = null;
    finalizeAllRoomsEmpty(
      reasonText ||
        (count > 1
          ? `Panic Burn All: all ${count} rooms, ratchet keys, and messages were permanently destroyed.`
          : "You burned the room. All messages and keys have been destroyed."),
      true
    );

    const results = await Promise.all(
      targets.map((t) => api.burnRoomWithRetry(t).catch(() => ({ confirmed: false })))
    );
    const allConfirmed = results.every((r) => r && r.confirmed);
    if (!allConfirmed && rooms.size === 0 && isViewVisible(els.viewBurned)) {
      els.burnedReason.textContent =
        "All local keys and messages were wiped from RAM, though one or more server burn confirmations timed out (rooms will auto-expire).";
    }
  }

  function handleForegroundReturn() {
    notifications.clearUnread();
    updatePrivacyCurtain();
    if (rooms.size === 0) return;
    const now = Date.now();
    const current = getActiveRoom();
    if (current && isViewVisible(els.viewChat)) {
      markUserActivity();
      for (const m of current.messages) {
        if (m.vanishSec > 0 && m.vanishAtMs === null) {
          m.vanishAtMs = now + m.vanishSec * 1000;
        }
      }
      ui.armPendingVanishTimers();
      ui.flushVanishQueue();
    }
    for (const room of Array.from(rooms.values())) {
      if (uiMod.remainingRoomMs(room) <= 0) {
        removeAndWipeRoom(room.roomId, `${room.label} lifetime expired. Keys and messages have been wiped.`);
        continue;
      }
      scheduleNextPollFor(room, 150);
    }
  }

  async function generateAndSaveShortCode() {
    const room = getActiveRoom();
    if (!room || room.session || !shortCodeMod) return;
    els.genShortCodeBtn.disabled = true;
    els.genShortCodeBtn.textContent = "Encrypting pairing code…";
    ui.showError("");
    try {
      const code = shortCodeMod.generateShortCode();
      const bundle = await shortCodeMod.encryptBundle({
        code,
        roomId: room.roomId,
        joinToken: room.joinToken,
        hostPubB64u: room.hostPubB64u,
        passphraseRequired: Boolean(room.passphraseRequired),
      });
      if (rooms.get(room.roomId) !== room || room.session) return;
      const { ok, status, data } = await api.registerShortCode({
        roomId: room.roomId,
        authToken: room.authToken,
        lookupId: bundle.lookupId,
        payload: bundle.payload,
        iv: bundle.iv,
        signal: room.abortController.signal,
      });
      if (rooms.get(room.roomId) !== room || room.session) return;
      if (!ok) throw new Error(data.error || `Could not register short code (HTTP ${status}).`);
      room.shortCodeGenerated = true;
      room.shortCodeDisplay = bundle.displayCode;
      room.shortCodeExpirySec = Number(data.expires_at || Math.floor(Date.now() / 1000) + 300);
      if (selectedRoomId === room.roomId && isViewVisible(els.viewWaiting)) {
        els.shortCodeDisplay.textContent = bundle.displayCode;
        els.shortCodeBox.classList.remove("is-hidden");
        els.genShortCodeBtn.textContent = "Regenerate 10-Char Pairing Code (5m)";
      }
    } catch (err) {
      if (rooms.get(room.roomId) === room && (!err || err.name !== "AbortError")) {
        ui.showError((err && err.message) || "Could not create 10-char pairing code.");
        if (selectedRoomId === room.roomId) {
          els.genShortCodeBtn.textContent = "Generate 10-Char Pairing Code (5m)";
        }
      }
    } finally {
      els.genShortCodeBtn.disabled = false;
    }
  }

  async function lookupAndJoinShortCode(e) {
    e.preventDefault();
    if (isLookingUp || !shortCodeMod) return;
    if (rooms.size >= MAX_CONCURRENT_ROOMS) {
      ui.showError(`Maximum of ${MAX_CONCURRENT_ROOMS} open rooms reached. Burn a room or click Burn All first.`);
      return;
    }
    const norm = shortCodeMod.normalizeShortCode(els.joinCodeInput.value);
    if (!norm) {
      ui.showError("Enter a valid 10-character code (omitting 0/O/1/I/L).");
      return;
    }
    isLookingUp = true;
    els.joinCodeBtn.disabled = true;
    ui.showError("");
    try {
      const lookupId = await shortCodeMod.deriveLookupId(norm);
      const { ok, status, data } = await api.lookupShortCode({ lookupId });
      if (!ok) {
        throw new Error(data.error || `Pairing code not found, used, or expired (HTTP ${status}).`);
      }
      const parsed = await shortCodeMod.decryptBundle({
        code: norm,
        payload: data.payload,
        iv: data.iv,
      });
      if (!api.ROOM_ID_RE.test(parsed.roomId) || !api.INVITE_TOKEN_RE.test(parsed.joinToken)) {
        throw new Error("Decrypted pairing bundle was malformed.");
      }
      els.joinCodeInput.value = "";
      await inspectInvite(parsed);
    } catch (err) {
      ui.showError((err && err.message) || "Could not redeem pairing code.");
    } finally {
      isLookingUp = false;
      els.joinCodeBtn.disabled = false;
    }
  }

  // Event bindings
  ui.renderAlertControls(notifications.getState());

  // Strict RAM-only 2-state color theme toggle (no browser persistence)
  const colorSchemeMeta = document.querySelector('meta[name="color-scheme"]');
  const darkSchemeQuery =
    typeof window.matchMedia === "function" ? window.matchMedia("(prefers-color-scheme: dark)") : null;

  function getRenderedColorScheme() {
    const content = colorSchemeMeta ? (colorSchemeMeta.getAttribute("content") || "light dark").trim() : "light dark";
    if (content === "dark" || content === "light") return content;
    return darkSchemeQuery && darkSchemeQuery.matches ? "dark" : "light";
  }

  function syncThemeToggleUi() {
    if (!els.themeToggleBtn) return;
    const isDark = getRenderedColorScheme() === "dark";
    if (els.themeIconSun) els.themeIconSun.classList.toggle("is-hidden", !isDark);
    if (els.themeIconMoon) els.themeIconMoon.classList.toggle("is-hidden", isDark);
    const label = isDark ? "Switch to Light theme" : "Switch to Dark theme";
    els.themeToggleBtn.setAttribute("aria-label", label);
    els.themeToggleBtn.setAttribute("title", `${label} (RAM-only)`);
    const content = colorSchemeMeta ? (colorSchemeMeta.getAttribute("content") || "light dark").trim() : "light dark";
    els.themeToggleBtn.setAttribute("aria-pressed", String(content !== "light dark"));
  }

  if (els.themeToggleBtn && colorSchemeMeta) {
    syncThemeToggleUi();
    els.themeToggleBtn.addEventListener("click", () => {
      const current = (colorSchemeMeta.getAttribute("content") || "light dark").trim();
      const systemScheme = darkSchemeQuery && darkSchemeQuery.matches ? "dark" : "light";
      if (current === "light dark" || current === systemScheme) {
        colorSchemeMeta.setAttribute("content", systemScheme === "dark" ? "light" : "dark");
      } else {
        colorSchemeMeta.setAttribute("content", "light dark");
      }
      syncThemeToggleUi();
    });
    if (darkSchemeQuery && typeof darkSchemeQuery.addEventListener === "function") {
      darkSchemeQuery.addEventListener("change", syncThemeToggleUi);
    }
  }

  // Segmented Join Session tab switcher (10-Char Code vs Invite Link)
  function setActiveJoinTab(mode) {
    const isLink = mode === "link";
    if (els.joinTabCode) {
      els.joinTabCode.classList.toggle("is-active", !isLink);
      els.joinTabCode.setAttribute("aria-selected", String(!isLink));
    }
    if (els.joinTabLink) {
      els.joinTabLink.classList.toggle("is-active", isLink);
      els.joinTabLink.setAttribute("aria-selected", String(isLink));
    }
    if (els.joinPanelCode) els.joinPanelCode.classList.toggle("is-hidden", isLink);
    if (els.joinPanelLink) els.joinPanelLink.classList.toggle("is-hidden", !isLink);
  }

  if (els.joinTabCode && els.joinTabLink) {
    els.joinTabCode.addEventListener("click", () => setActiveJoinTab("code"));
    els.joinTabLink.addEventListener("click", () => setActiveJoinTab("link"));
    const onJoinTabKeydown = (e) => {
      if (e.key === "ArrowRight" || e.key === "ArrowLeft") {
        e.preventDefault();
        const nextMode = e.currentTarget === els.joinTabCode ? "link" : "code";
        setActiveJoinTab(nextMode);
        const nextBtn = nextMode === "link" ? els.joinTabLink : els.joinTabCode;
        if (nextBtn) nextBtn.focus();
      }
    };
    els.joinTabCode.addEventListener("keydown", onJoinTabKeydown);
    els.joinTabLink.addEventListener("keydown", onJoinTabKeydown);
  }

  if (els.newRoomTabBtn) {
    els.newRoomTabBtn.addEventListener("click", () => {
      if (rooms.size < MAX_CONCURRENT_ROOMS) {
        openLobbyKeepRooms();
      }
    });
  }

  if (els.panicBurnAllBtn) {
    els.panicBurnAllBtn.addEventListener("click", () => {
      if (rooms.size === 0) return;
      if (burnAllArmed) {
        resetBurnAllArm();
        burnAllRooms();
      } else {
        burnAllArmed = true;
        renderRoomsStrip();
        if (burnAllArmedTimer) clearTimeout(burnAllArmedTimer);
        burnAllArmedTimer = setTimeout(() => {
          resetBurnAllArm();
          renderRoomsStrip();
        }, BURN_ALL_ARM_MS);
      }
    });
  }

  if (els.blurToggleBtn) {
    els.blurToggleBtn.addEventListener("click", () => {
      privacyBlurEnabled = !privacyBlurEnabled;
      els.blurToggleBtn.setAttribute("aria-pressed", String(privacyBlurEnabled));
      els.blurToggleBtn.classList.toggle("is-active", privacyBlurEnabled);
      els.blurToggleLabel.textContent = privacyBlurEnabled ? "Privacy Blur: On" : "Privacy Blur: Off";
      updatePrivacyCurtain();
    });
  }

  if (els.genShortCodeBtn) {
    els.genShortCodeBtn.addEventListener("click", generateAndSaveShortCode);
  }
  if (els.copyShortCodeBtn) {
    els.copyShortCodeBtn.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(els.shortCodeDisplay.textContent || "");
        els.copyShortCodeBtn.textContent = "Copied!";
        startClipboardClearCountdown();
        setTimeout(() => {
          if (els.copyShortCodeBtn) els.copyShortCodeBtn.textContent = "Copy Code";
        }, 1500);
      } catch (_) {
        ui.showError("Could not access clipboard.");
      }
    });
  }
  if (els.joinCodeForm) {
    els.joinCodeForm.addEventListener("submit", lookupAndJoinShortCode);
  }

  els.notifyToggleBtn.addEventListener("click", async () => {
    const prev = notifications.getState();
    els.notifyToggleBtn.disabled = true;
    const next = await notifications.toggleNotifications();
    ui.renderAlertControls(next);
    if (!next.notificationsEnabled && next.permission === "denied") {
      ui.showError("Browser notifications are blocked in site settings. Enable them there to receive generic alerts.");
    } else if (prev.permission !== next.permission || next.notificationsEnabled) {
      ui.showError("");
    }
  });

  els.soundToggleBtn.addEventListener("click", () => {
    ui.renderAlertControls(notifications.toggleSound());
  });

  els.usePassphraseToggle.addEventListener("change", () => {
    els.createPassphraseInput.classList.toggle("is-hidden", !els.usePassphraseToggle.checked);
    if (!els.usePassphraseToggle.checked) els.createPassphraseInput.value = "";
  });

  els.createPassphraseInput.addEventListener("keydown", (e) => {
    if (e.isComposing || e.keyCode === 229) return;
    if (e.key === "Enter") {
      e.preventDefault();
      createRoom();
    }
  });

  els.startChatBtn.addEventListener("click", createRoom);

  els.joinLinkForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const parsed = api.parseInviteUrl(els.joinLinkInput.value, window.location.origin);
    if (!parsed) {
      ui.showError("Invalid Tunnel invite link format for this server origin.");
      return;
    }
    inspectInvite(parsed);
  });

  els.joinPassphraseInput.addEventListener("keydown", (e) => {
    if (e.isComposing || e.keyCode === 229) return;
    if (e.key === "Enter") {
      e.preventDefault();
      confirmJoin();
    }
  });

  els.confirmJoinBtn.addEventListener("click", confirmJoin);
  els.cancelJoinBtn.addEventListener("click", cancelPendingJoin);

  els.copyInviteBtn.addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText(els.inviteUrlText.textContent || "");
      ui.flashCopiedButton();
      startClipboardClearCountdown();
    } catch (_) {
      ui.showError("Could not access clipboard.");
    }
  });

  els.shareInviteBtn.addEventListener("click", async () => {
    try {
      await navigator.share({
        title: "Tunnel Private Invite",
        text: "Join my encrypted RAM-only Tunnel room:",
        url: els.inviteUrlText.textContent || "",
      });
    } catch (_) {}
  });

  els.cancelWaitingBtn.addEventListener("click", burnActiveRoom);
  els.headerBurnBtn.addEventListener("click", burnActiveRoom);
  els.composerForm.addEventListener("submit", sendMessage);

  if (els.attachPhotoBtn && els.photoFileInput) {
    els.attachPhotoBtn.addEventListener("click", () => {
      const room = getActiveRoom();
      if (!room || !room.session || room.isSending || room.pendingOutbound) return;
      els.photoFileInput.click();
    });
    els.photoFileInput.addEventListener("change", () => {
      const file = els.photoFileInput.files && els.photoFileInput.files[0];
      if (file) handleSelectedPhotoFile(file);
    });
  }
  if (els.photoPreviewClear) {
    els.photoPreviewClear.addEventListener("click", () => {
      const room = getActiveRoom();
      if (!room || room.isSending || room.pendingOutbound) return;
      clearRoomPendingPhoto(room);
    });
  }

  els.messageInput.addEventListener("input", () => {
    markUserActivity();
    const room = getActiveRoom();
    if (room) room.composerDraft = els.messageInput.value;
  });
  els.messageInput.addEventListener("paste", (e) => {
    const dt = e.clipboardData;
    if (!dt || !dt.items) return;
    for (const item of dt.items) {
      if (item.kind === "file" && item.type && item.type.startsWith("image/")) {
        const file = item.getAsFile();
        if (file) {
          e.preventDefault();
          handleSelectedPhotoFile(file);
          return;
        }
      }
    }
  });
  els.messageInput.addEventListener("keydown", (e) => {
    markUserActivity();
    if (e.isComposing || e.keyCode === 229) return;
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      els.composerForm.requestSubmit();
    }
  });

  if (els.viewChat) {
    let dragDepth = 0;
    const hasFileDrag = (e) =>
      Boolean(e.dataTransfer && Array.from(e.dataTransfer.types || []).includes("Files"));
    els.viewChat.addEventListener("dragenter", (e) => {
      if (!hasFileDrag(e)) return;
      e.preventDefault();
      dragDepth++;
      els.viewChat.classList.add("is-drag-over");
    });
    els.viewChat.addEventListener("dragover", (e) => {
      if (!hasFileDrag(e)) return;
      e.preventDefault();
      if (e.dataTransfer) e.dataTransfer.dropEffect = "copy";
    });
    els.viewChat.addEventListener("dragleave", (e) => {
      if (!hasFileDrag(e)) return;
      dragDepth = Math.max(0, dragDepth - 1);
      if (dragDepth === 0) els.viewChat.classList.remove("is-drag-over");
    });
    els.viewChat.addEventListener("drop", (e) => {
      if (!hasFileDrag(e)) return;
      e.preventDefault();
      dragDepth = 0;
      els.viewChat.classList.remove("is-drag-over");
      const file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
      if (file) handleSelectedPhotoFile(file);
    });
  }

  // Double-Escape quick panic burn when viewing a room (never fires if a dialog is open or in lobby)
  document.addEventListener("keydown", (e) => {
    const active = getActiveRoom();
    if (e.key !== "Escape" || !isViewingRoom(active)) return;
    if (els.safetyDialog && els.safetyDialog.open) return;
    if (els.photoDialog && els.photoDialog.open) return;
    const now = Date.now();
    if (now - lastEscapeMs <= PANIC_ESC_WINDOW_MS) {
      lastEscapeMs = 0;
      burnActiveRoom();
    } else {
      lastEscapeMs = now;
      if (els.panicHint) els.panicHint.textContent = "Press Esc again within 1.5s to burn room now!";
      setTimeout(() => {
        if (els.panicHint && getActiveRoom() && Date.now() - lastEscapeMs > PANIC_ESC_WINDOW_MS) {
          els.panicHint.textContent = "Press Esc twice to panic-burn room";
        }
      }, PANIC_ESC_WINDOW_MS + 100);
    }
  });

  window.addEventListener("blur", updatePrivacyCurtain);
  window.addEventListener("online", () => {
    for (const room of rooms.values()) {
      room.connectionState = "reconnecting";
      scheduleNextPollFor(room, 100);
    }
    const active = getActiveRoom();
    if (active && isViewVisible(els.viewChat)) ui.setConnectionState("reconnecting");
    renderRoomsStrip();
  });
  window.addEventListener("offline", () => {
    for (const room of rooms.values()) {
      room.connectionState = "offline";
    }
    const active = getActiveRoom();
    if (active && isViewVisible(els.viewChat)) ui.setConnectionState("offline");
    renderRoomsStrip();
  });

  els.safetyCodeBtn.addEventListener("click", () => {
    if (typeof els.safetyDialog.showModal === "function") els.safetyDialog.showModal();
  });
  els.closeSafetyDialog.addEventListener("click", () => els.safetyDialog.close());

  if (els.closePhotoDialog) {
    els.closePhotoDialog.addEventListener("click", () => ui.closePhotoDialog());
  }
  if (els.photoDialog) {
    els.photoDialog.addEventListener("close", () => ui.closePhotoDialog());
  }

  // Fallback light-dismiss for browsers without HTMLDialogElement.closedBy ("any")
  if (typeof HTMLDialogElement !== "undefined" && !("closedBy" in HTMLDialogElement.prototype)) {
    const attachBackdropDismiss = (dialogEl, onDismiss) => {
      if (!dialogEl) return;
      let startedOnBackdrop = false;
      dialogEl.addEventListener("pointerdown", (e) => {
        startedOnBackdrop = e.target === dialogEl;
      });
      dialogEl.addEventListener("pointerup", (e) => {
        if (startedOnBackdrop && e.target === dialogEl && dialogEl.open) {
          onDismiss();
        }
        startedOnBackdrop = false;
      });
    };
    attachBackdropDismiss(els.safetyDialog, () => els.safetyDialog.close());
    attachBackdropDismiss(els.photoDialog, () => ui.closePhotoDialog());
  }

  els.newChatBtn.addEventListener("click", openLobbyKeepRooms);
  els.brandHome.addEventListener("click", openLobbyKeepRooms);

  window.addEventListener("focus", handleForegroundReturn);

  document.addEventListener("visibilitychange", () => {
    updatePrivacyCurtain();
    if (!document.hidden) {
      handleForegroundReturn();
    } else {
      for (const room of rooms.values()) {
        if (!room.hasPendingAckBurn) {
          scheduleNextPollFor(room, BACKGROUND_POLL_MS);
        }
      }
    }
  });

  window.addEventListener("pageshow", (e) => {
    if (e && e.persisted) {
      const hadRooms = rooms.size > 0;
      wipeLocalSession(hadRooms ? "Session cleared after restoring page from cache." : "", hadRooms);
    }
  });

  window.addEventListener("pagehide", () => notifications.closeAllNotifications());

  window.addEventListener("beforeunload", (e) => {
    if (rooms.size > 0) {
      e.preventDefault();
      e.returnValue = "";
    }
  });

  if ("serviceWorker" in navigator) {
    navigator.serviceWorker.register("/sw.js").catch(() => {});
  }

  // Handle direct /r/<room_id>#jt=...&pub=... navigation and strip fragment immediately.
  const initialInvite = api.parseInviteUrl(window.location.href, window.location.origin);
  if (window.location.pathname.startsWith("/r/") || window.location.hash) {
    window.history.replaceState(null, "", "/");
  }
  if (initialInvite) inspectInvite(initialInvite);
})();
