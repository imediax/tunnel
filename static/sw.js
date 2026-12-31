const SHELL_CACHE = "tunnel-shell-v2";
const STATIC_ASSETS = [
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
];
const STATIC_ASSET_SET = new Set(STATIC_ASSETS);

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches
      .open(SHELL_CACHE)
      .then((cache) =>
        Promise.all(STATIC_ASSETS.map((url) => cache.add(new Request(url, { cache: "no-cache" }))))
      )
      .then(() => self.skipWaiting())
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(keys.filter((k) => k !== SHELL_CACHE).map((k) => caches.delete(k)))
      )
      .then(() => self.clients.claim())
  );
});

self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  // Strictly zero-knowledge: focus an existing same-origin tab without passing room IDs/tokens/text.
  event.waitUntil(
    self.clients.matchAll({ type: "window", includeUncontrolled: true }).then((clientList) => {
      for (const client of clientList) {
        if ("focus" in client) {
          return client.focus();
        }
      }
      if (self.clients.openWindow) {
        return self.clients.openWindow("/");
      }
      return undefined;
    })
  );
});

self.addEventListener("fetch", (event) => {
  if (event.request.method !== "GET") return;
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;
  if (!STATIC_ASSET_SET.has(url.pathname)) {
    return;
  }
  const cacheKey = url.pathname;
  // Network-first so crypto.js/api.js/notifications.js/chat.js security patches reach users promptly
  event.respondWith(
    fetch(event.request, { cache: "no-cache" })
      .then((resp) => {
        if (resp && resp.ok && resp.type === "basic") {
          const copy = resp.clone();
          const cacheWrite = caches
            .open(SHELL_CACHE)
            .then((c) => c.put(cacheKey, copy))
            .catch(() => {});
          if (typeof event.waitUntil === "function") {
            event.waitUntil(cacheWrite);
          }
        }
        return resp;
      })
      .catch(() => caches.match(cacheKey))
  );
});
