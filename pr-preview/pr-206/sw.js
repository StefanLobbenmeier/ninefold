// Replaced by prepare-offline-release.py after the production distribution is built.
const RELEASE = {"version":"a8024c310c6eb7d0f42b0b07c92b00a640872195fb295b2bd7519eb80d7e5c9f","assets":[{"path":"6c56c39d16176f79727d.wasm","sha256":"53150ae84bf182a4584e868620b46867485b7874a83a7ecd9f208f96e4280acc"},{"path":"731.js","sha256":"d40adb41bd6c1d1fa2c4bc66041f20ece721410f512c5df4b1a119adb0a4b44c"},{"path":"apple-touch-icon.png","sha256":"dc0f3d482b254c410324d10828e06cd3803c0aaa8070c21fcc7d3dad5f927bb1"},{"path":"composeResources/ninefold.shared.generated.resources/drawable/compose-multiplatform.xml","sha256":"8db35d9bcb1ad5b0e61fa2fd73bb0dc6180eac708f1dd8a22860acc3cdbcec3b"},{"path":"composeResources/ninefold.shared.generated.resources/drawable/ninefold_icon.png","sha256":"6f460b1923584c698f5e71368987f54a0f281c56b2dfb69c4548aa3763d8bf7c"},{"path":"external-links.js","sha256":"4d5efa1d7193a6e02c3e5270354196e29aaf1eacc5a56d594e7104a3f34e4d47"},{"path":"favicon.ico","sha256":"e02e52ef8c95faea36e4c0f2c0a85057bacbd2833779dbad25b550cadcc05d4a"},{"path":"icons/icon-192.png","sha256":"4cb6d09f6006c2ec99312cd4285612f780abf0c162f8b70cc12e64b33fdea735"},{"path":"icons/icon-512.png","sha256":"9b967d942b5a41f9dd85a8a058f6f388b2f5c96d1dd4cd003764a8c0a37965b3"},{"path":"icons/icon-maskable-192.png","sha256":"abf42172e804b0ebfd493b900506e8435ad862e4cd882b6c8b3aa03651357afc"},{"path":"icons/icon-maskable-512.png","sha256":"caf90b19802fa96280138507a8cf356d715898a8f5d9cadb8bfa82dcac9b5724"},{"path":"index.html","sha256":"5d08d1c6ad6af6aaf3f94f21e36848f8ee0429d464f1cafeb762976535a0fd1e"},{"path":"js-skiko-reexport-symbols.mjs","sha256":"38a1e06b266f53b9d5b26561ef4620e807cbf9f192344f9e743bbb9d70573814"},{"path":"manifest.webmanifest","sha256":"420322e28bf6574eebac32c461edf49bd863b3d48cd6233787e314e0e3730448"},{"path":"offline.js","sha256":"8f770fe8d5337081b431628acb3ca984c8b623e4019a3c6576c4d1a0d6fb4db0"},{"path":"skiko.mjs","sha256":"b8962ce158037b2930e0a976133c38ae3cd836cbf2c0426cec19fb6c95a76512"},{"path":"skiko.wasm","sha256":"53150ae84bf182a4584e868620b46867485b7874a83a7ecd9f208f96e4280acc"},{"path":"skikod8.mjs","sha256":"ac3b2e8bb0be4b0190208515bda57cfae7bf594ac4b68eb10964c0a41c258eec"},{"path":"styles.css","sha256":"adeed4cf2e4f76faf945f1f0adf8a05fce135eb43b383a06ee336aa936ff9e5c"},{"path":"viewport-recovery.js","sha256":"bb56029da96cb47921d2a1ed8159cfd4b4e566203475617292f34b56ea45acc0"},{"path":"webApp.js","sha256":"78e87ee0c7dd39cc66ad77abcf3a161ee13dfbbbd4a30db28b7ba391512e725d"}]};
const scope = new URL(self.registration.scope);
// CacheStorage is shared by every worker on this origin, including PR previews.
const APP_CACHE_PREFIX = `ninefold-app-${encodeURIComponent(scope.href)}:`;
const APP_CACHE = APP_CACHE_PREFIX + RELEASE?.version;
const THUMBNAIL_CACHE = 'ninefold-thumbnails-v1';
const MAX_THUMBNAILS = 200;
const DATA_CACHE = 'ninefold-offline-data-v1';
const INDEX_URL = 'https://stefanlobbenmeier.github.io/sudoku-index/index.json';
const isLegacyPuzzle = url =>
    (url.origin === 'https://sudokupad.svencodes.com' && url.pathname.startsWith('/ctclegacy/')) ||
    (url.origin === 'https://sudokupad.app' && url.pathname.startsWith('/api/puzzle/'));
const assetUrls = new Set((RELEASE?.assets || []).map(asset => new URL(asset.path, scope).href));
const isFontAsset = url => url.origin === 'https://fonts.gstatic.com';

self.addEventListener('install', event => {
    event.waitUntil((async () => {
        if (!RELEASE) throw new Error('Offline release has not been prepared');
        const cache = await caches.open(APP_CACHE);
        // A failed install must never expose a partially downloaded release.
        try {
            for (const asset of RELEASE.assets) {
                const url = new URL(asset.path, scope).href;
                const response = await fetch(url, { cache: 'no-store' });
                if (!response.ok) throw new Error(`Failed to download ${asset.path}`);
                const bytes = await response.clone().arrayBuffer();
                const digest = await crypto.subtle.digest('SHA-256', bytes);
                const hash = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
                if (hash !== asset.sha256) throw new Error(`Release mismatch for ${asset.path}`);
                await cache.put(url, response);
            }
        } catch (error) {
            await caches.delete(APP_CACHE);
            throw error;
        }
        // A broken startup cannot display a confirmation. Only a running app can
        // withhold consent, either to show its Home prompt or to protect a game.
        const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
        const consent = await Promise.all(windows.filter(client => client.url.startsWith(scope.href)).map(client =>
            new Promise(resolve => {
                const channel = new MessageChannel();
                const finish = allowed => {
                    clearTimeout(timeout);
                    channel.port1.close();
                    channel.port2.close();
                    resolve(allowed);
                };
                const timeout = setTimeout(() => finish(true), 3000);
                channel.port1.onmessage = event => finish(event.data?.allowed === true);
                try { client.postMessage({ type: 'update-consent' }, [channel.port2]); }
                catch { finish(true); }
            })
        ));
        if (consent.every(Boolean)) await self.skipWaiting();
    })());
});

self.addEventListener('activate', event => {
    event.waitUntil((async () => {
        // skipWaiting can activate while pages still use the previous worker.
        // Keep their assets until a later activation with no open app windows.
        const data = await caches.open(DATA_CACHE);
        for (const key of await data.keys()) {
            if (isLegacyPuzzle(new URL(key.url ?? key))) await data.delete(key);
        }
        const windows = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
        if (windows.some(client => client.url.startsWith(scope.href))) return;
        for (const name of await caches.keys()) {
            if (name.startsWith(APP_CACHE_PREFIX) && name !== APP_CACHE) await caches.delete(name);
        }
    })());
});

// Fonts fetched by the first, uncontrolled page can also be saved for offline use.
self.addEventListener('message', event => {
    if (event.data?.type === 'activate-update') {
        event.waitUntil(self.skipWaiting());
        return;
    }
    if (event.data?.type !== 'cache-fonts' || !Array.isArray(event.data.urls)) return;
    event.waitUntil((async () => {
        const cache = await caches.open(DATA_CACHE);
        await Promise.allSettled(event.data.urls.filter(value => {
            try { return isFontAsset(new URL(value)); } catch { return false; }
        }).map(async url => {
            if (!await cache.match(url)) await cache.add(url);
        }));
    })());
});

self.addEventListener('fetch', event => {
    if (event.request.method !== 'GET') return;
    const url = new URL(event.request.url);
    const navigation = event.request.mode === 'navigate' && url.origin === scope.origin && url.pathname.startsWith(scope.pathname);
    if (navigation || assetUrls.has(url.href)) {
        event.respondWith((async () => {
            const cache = await caches.open(APP_CACHE);
            const saved = await cache.match(navigation ? new URL('index.html', scope).href : url.href);
            // Never combine this release's HTML with files from another release.
            return saved || new Response(navigation ? recoveryPage : 'The offline app is unavailable. Please reconnect and reopen the app.', {
                status: 503, headers: { 'Content-Type': navigation ? 'text/html; charset=utf-8' : 'text/plain' },
            });
        })());
        return;
    }
    if (url.href === INDEX_URL) {
        event.respondWith((async () => {
            const cache = await caches.open(DATA_CACHE);
            try {
                const response = await fetch(event.request, { signal: AbortSignal.timeout(8000) });
                if (response.ok) {
                    const index = await response.clone().json().catch(() => null);
                    if (index?.schemaVersion === 1 && Array.isArray(index.entries) && Array.isArray(index.sources)) {
                        try { await cache.put(INDEX_URL, response.clone()); } catch { /* Cache may be full. */ }
                        return response;
                    }
                }
            } catch { /* Fall back to the last downloaded index. */ }
            const saved = await cache.match(INDEX_URL);
            if (!saved) return new Response('Puzzle index unavailable', { status: 503 });
            return new Response(saved.body, {
                headers: { 'Content-Type': 'application/json', 'X-Ninefold-Saved-Index': 'true' },
            });
        })());
        return;
    }
    const thumbnail = url.origin === 'https://i.ytimg.com' && /^\/vi\/[A-Za-z0-9_-]{11}\/[A-Za-z0-9_-]+\.jpg$/.test(url.pathname);
    if (!isFontAsset(url) && !thumbnail) return;
    event.respondWith((async () => {
        const cache = await caches.open(thumbnail ? THUMBNAIL_CACHE : DATA_CACHE);
        const saved = await cache.match(event.request);
        if (saved) return saved;
        const response = await fetch(event.request);
        if (response.ok) {
            try {
                await cache.put(event.request, response.clone());
                if (thumbnail) {
                    const keys = await cache.keys();
                    for (const key of keys.slice(0, Math.max(0, keys.length - MAX_THUMBNAILS))) await cache.delete(key);
                }
            } catch { /* Cache may be full. */ }
        }
        return response;
    })());
});

// Standalone recovery must work even when none of the release assets remain.
const recoveryPage = `<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Repair Ninefold</title>
<h1>The offline app is unavailable</h1>
<p>Connect to the internet, then repair the app. Saved puzzles and progress will be kept.</p>
<button id="repair">Repair app</button><p id="status" role="status"></p>
<script>
document.getElementById('repair').onclick = async () => {
    const button = document.getElementById('repair');
    const status = document.getElementById('status');
    button.disabled = true;
    status.textContent = 'Checking connection…';
    try {
        // fetch is not a navigation, so it bypasses the missing shell handler.
        const response = await fetch(new URL('./?repair=' + Date.now(), location.href), { cache: 'no-store' });
        if (!response.ok) throw new Error('App server unavailable');
        const registration = await navigator.serviceWorker.getRegistration(location.href);
        if (registration) await registration.unregister();
        location.reload();
    } catch (error) {
        status.textContent = 'Repair unavailable. Check your connection and try again.';
        button.disabled = false;
    }
};
</script>`;
