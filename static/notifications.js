/**
 * Tunnel Zero-Knowledge Notifications & Synthesized Chime.
 * STRICT PRIVACY: Never includes message plaintext, room IDs, or tokens in titles, bodies, or tags.
 * Zero persistence (RAM-only state), zero external audio files, zero network calls.
 */
(function (root) {
  "use strict";

  const DEFAULT_BASE_TITLE = "Tunnel — Paired Anonymous Burn Chat";
  const NOTIFICATION_TITLE = "Tunnel";
  const NOTIFICATION_TAG = "tunnel-alert";
  const NOTIFICATION_ICON = "/static/icon.svg";
  const EVENT_BODIES = Object.freeze({
    message: "New encrypted message",
    paired: "Peer joined your private room",
  });

  function formatTitle(baseTitle, unreadCount) {
    const cleanBase = typeof baseTitle === "string" && baseTitle.trim()
      ? baseTitle.trim()
      : DEFAULT_BASE_TITLE;
    const count = Math.max(0, Math.floor(Number(unreadCount) || 0));
    return count > 0 ? `(${count}) ${cleanBase}` : cleanBase;
  }

  function buildNotificationPayload(kind) {
    // Only allow static, whitelisted event kinds so caller bugs can never leak plaintext/IDs/tokens.
    if (!Object.prototype.hasOwnProperty.call(EVENT_BODIES, kind)) {
      return null;
    }
    return {
      title: NOTIFICATION_TITLE,
      options: {
        body: EVENT_BODIES[kind],
        tag: NOTIFICATION_TAG,
        icon: NOTIFICATION_ICON,
        silent: true,
      },
    };
  }

  function createController(deps) {
    const opts = deps || {};
    const doc = opts.document !== undefined
      ? opts.document
      : (typeof document !== "undefined" ? document : null);
    const win = opts.window !== undefined
      ? opts.window
      : (typeof window !== "undefined" ? window : null);
    const NotificationCtor = opts.Notification !== undefined
      ? opts.Notification
      : (win && "Notification" in win ? win.Notification : null);
    const nav = opts.navigator !== undefined
      ? opts.navigator
      : (typeof navigator !== "undefined" ? navigator : null);
    const AudioContextCtor = opts.AudioContext !== undefined
      ? opts.AudioContext
      : (win ? (win.AudioContext || win.webkitAudioContext || null) : null);

    const baseTitle = typeof opts.baseTitle === "string" && opts.baseTitle.trim()
      ? opts.baseTitle.trim()
      : ((doc && typeof doc.title === "string" && doc.title.trim()) || DEFAULT_BASE_TITLE);

    let unreadCount = 0;
    let notificationsEnabled = false;
    let soundEnabled = false;
    let activeNotifications = new Set();
    let usedServiceWorkerNotification = false;
    let audioCtx = null;
    let alertEpoch = 0;
    let disposed = false;

    function getPermission() {
      if (!NotificationCtor || typeof NotificationCtor.requestPermission !== "function") {
        return "unsupported";
      }
      const p = NotificationCtor.permission;
      return p === "granted" || p === "denied" || p === "default" ? p : "default";
    }

    function getState() {
      const permission = getPermission();
      if (permission !== "granted" && notificationsEnabled) {
        notificationsEnabled = false;
      }
      return {
        unreadCount,
        notificationsEnabled,
        soundEnabled,
        permission,
        supported: permission !== "unsupported",
        audioSupported: Boolean(AudioContextCtor),
      };
    }

    function syncTitle() {
      if (doc) {
        doc.title = formatTitle(baseTitle, unreadCount);
      }
    }

    function ensureAudioContext() {
      if (!AudioContextCtor || disposed) return null;
      try {
        if (!audioCtx || audioCtx.state === "closed") {
          audioCtx = new AudioContextCtor();
        }
        if (audioCtx && audioCtx.state === "suspended" && typeof audioCtx.resume === "function") {
          const maybePromise = audioCtx.resume();
          if (maybePromise && typeof maybePromise.catch === "function") {
            maybePromise.catch(() => {});
          }
        }
        return audioCtx;
      } catch (_) {
        return null;
      }
    }

    function playChime() {
      if (disposed || !AudioContextCtor) return false;
      const ctx = ensureAudioContext();
      if (!ctx) return false;
      try {
        const now = Number(ctx.currentTime) || 0;
        const osc = ctx.createOscillator();
        const gain = ctx.createGain();
        osc.type = "sine";
        osc.frequency.setValueAtTime(587.33, now);
        osc.frequency.setValueAtTime(880, now + 0.085);

        gain.gain.setValueAtTime(0.0001, now);
        gain.gain.exponentialRampToValueAtTime(0.055, now + 0.015);
        gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.2);

        osc.connect(gain);
        gain.connect(ctx.destination);
        osc.start(now);
        osc.stop(now + 0.21);
        return true;
      } catch (_) {
        return false;
      }
    }

    function closeAllNotifications() {
      for (const n of Array.from(activeNotifications)) {
        try {
          if (n && typeof n.close === "function") n.close();
        } catch (_) {}
      }
      activeNotifications.clear();

      if (
        usedServiceWorkerNotification &&
        nav &&
        nav.serviceWorker &&
        nav.serviceWorker.ready &&
        typeof nav.serviceWorker.ready.then === "function"
      ) {
        usedServiceWorkerNotification = false;
        nav.serviceWorker.ready
          .then((reg) => {
            if (!reg || typeof reg.getNotifications !== "function") return null;
            return reg.getNotifications({ tag: NOTIFICATION_TAG });
          })
          .then((list) => {
            if (!Array.isArray(list)) return;
            for (const item of list) {
              try {
                if (item && typeof item.close === "function") item.close();
              } catch (_) {}
            }
          })
          .catch(() => {});
      }
    }

    function clearUnread() {
      alertEpoch++;
      unreadCount = 0;
      syncTitle();
      closeAllNotifications();
    }

    function showGenericNotification(kind) {
      const payload = buildNotificationPayload(kind);
      if (!payload || !notificationsEnabled || getPermission() !== "granted") return false;
      const myEpoch = alertEpoch;

      // Close previous tracked notifications before replacing so burn/focus always cleans up cleanly.
      for (const old of Array.from(activeNotifications)) {
        try {
          if (old && typeof old.close === "function") old.close();
        } catch (_) {}
      }
      activeNotifications.clear();

      const showViaServiceWorker = () => {
        if (
          !nav ||
          !nav.serviceWorker ||
          !nav.serviceWorker.ready ||
          typeof nav.serviceWorker.ready.then !== "function"
        ) {
          return false;
        }
        nav.serviceWorker.ready
          .then((reg) => {
            if (disposed || alertEpoch !== myEpoch || !doc || !doc.hidden) return null;
            if (!notificationsEnabled || getPermission() !== "granted") return null;
            if (!reg || typeof reg.showNotification !== "function") return null;
            usedServiceWorkerNotification = true;
            return reg.showNotification(payload.title, payload.options);
          })
          .catch(() => {});
        return true;
      };

      const showViaWindowNotification = () => {
        const notif = new NotificationCtor(payload.title, payload.options);
        activeNotifications.add(notif);
        notif.onclick = () => {
          try {
            if (win && typeof win.focus === "function") win.focus();
          } catch (_) {}
          clearUnread();
          try {
            if (typeof notif.close === "function") notif.close();
          } catch (_) {}
        };
        notif.onclose = () => {
          activeNotifications.delete(notif);
        };
        return true;
      };

      // Prefer registration.showNotification() when an active SW controls the page (handles mobile Chrome PWAs cleanly).
      if (nav && nav.serviceWorker && nav.serviceWorker.controller && nav.serviceWorker.ready) {
        return showViaServiceWorker();
      }
      try {
        return showViaWindowNotification();
      } catch (_) {
        // Fallback for browsers where `new Notification()` throws TypeError without an active controller yet.
        return showViaServiceWorker();
      }
    }

    async function toggleNotifications() {
      if (disposed) return getState();
      if (notificationsEnabled) {
        notificationsEnabled = false;
        closeAllNotifications();
        return getState();
      }
      const perm = getPermission();
      if (perm === "unsupported" || perm === "denied") {
        notificationsEnabled = false;
        return getState();
      }
      if (perm === "granted") {
        notificationsEnabled = true;
        return getState();
      }
      try {
        const result = await NotificationCtor.requestPermission();
        notificationsEnabled = result === "granted";
      } catch (_) {
        notificationsEnabled = false;
      }
      return getState();
    }

    function toggleSound() {
      if (disposed || !AudioContextCtor) {
        soundEnabled = false;
        return getState();
      }
      soundEnabled = !soundEnabled;
      if (soundEnabled) {
        // Play a soft confirmation chime inside the click gesture to unlock AudioContext.
        playChime();
      }
      return getState();
    }

    function notifyEvent(kind, count) {
      if (disposed) return;
      if (!buildNotificationPayload(kind)) return;

      const hidden = Boolean(doc && doc.hidden);
      const increment = kind === "message"
        ? Math.max(1, Math.floor(Number(count) || 1))
        : 0;

      if (hidden && increment > 0) {
        unreadCount += increment;
        syncTitle();
      }
      if (soundEnabled) {
        playChime();
      }
      if (hidden && notificationsEnabled && getPermission() === "granted") {
        showGenericNotification(kind);
      }
    }

    function reset() {
      clearUnread();
    }

    function dispose() {
      disposed = true;
      clearUnread();
      if (audioCtx && typeof audioCtx.close === "function") {
        try {
          const maybePromise = audioCtx.close();
          if (maybePromise && typeof maybePromise.catch === "function") {
            maybePromise.catch(() => {});
          }
        } catch (_) {}
      }
      audioCtx = null;
    }

    return {
      getState,
      getPermission,
      toggleNotifications,
      toggleSound,
      notifyEvent,
      clearUnread,
      closeAllNotifications,
      playChime,
      reset,
      dispose,
    };
  }

  const TunnelNotifications = {
    DEFAULT_BASE_TITLE,
    NOTIFICATION_TITLE,
    NOTIFICATION_TAG,
    NOTIFICATION_ICON,
    EVENT_BODIES,
    formatTitle,
    buildNotificationPayload,
    createController,
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = TunnelNotifications;
  } else {
    root.TunnelNotifications = TunnelNotifications;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
