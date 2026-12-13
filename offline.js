// The Compose UI subscribes after startup; retain the state for late subscribers.
window.ninefoldUpdate = (() => {
    let registration;
    let state = 'None';
    let activationTimeout;
    let paused = false;
    let reachedHome = false;
    let checkForUpdate = () => {};
    let pendingReload = false;
    const reload = () => {
        pendingReload = false;
        window.location.reload();
    };
    const listeners = new Set();
    const publish = value => {
        state = value;
        listeners.forEach(listener => listener(value));
    };
    const ready = () => {
        if (state === 'Applying') return;
        const failed = state === 'Failed';
        publish(registration?.waiting ? 'Ready' : 'None');
        // Startup must recover even if Compose never manages to show Home.
        if (!reachedHome && !failed) api.apply();
    };
    const api = {
        subscribe(listener) {
            listeners.add(listener);
            listener(state);
            return () => listeners.delete(listener);
        },
        setPaused(value) {
            // The first unpaused notification comes from a successfully composed Home.
            if (!value) reachedHome = true;
            if (paused === value) return;
            paused = value;
            if (!paused) {
                if (pendingReload) reload();
                else checkForUpdate();
            }
        },
        apply() {
            const waiting = registration?.waiting;
            if (paused || !waiting || state === 'Applying') return;
            publish('Applying');
            // Keep the action retryable if activation fails or the worker disappears.
            activationTimeout = setTimeout(() => publish('Failed'), 15000);
            try { waiting.postMessage({ type: 'activate-update' }); }
            catch { clearTimeout(activationTimeout); publish('Failed'); }
        },
    };

    if ('serviceWorker' in navigator) {
        navigator.serviceWorker.addEventListener('message', event => {
            if (event.data?.type === 'update-consent') {
                event.ports[0]?.postMessage({ allowed: !paused && !reachedHome });
            }
        });
        // All open app tabs switch together when the user accepts an update in any tab.
        // Initial installation must not reload an uncontrolled first visit.
        let controlled = Boolean(navigator.serviceWorker.controller);
        let reloading = false;
        navigator.serviceWorker.addEventListener('controllerchange', () => {
            if (!navigator.serviceWorker.controller) return;
            if (controlled && !reloading) {
                reloading = true;
                clearTimeout(activationTimeout);
                if (paused) pendingReload = true;
                else reload();
            }
            controlled = true;
        });
        navigator.serviceWorker.register('sw.js', { updateViaCache: 'none' }).then(value => {
            registration = value;
            const watchInstallation = () => {
                const worker = registration.installing;
                if (!worker) return;
                worker.addEventListener('statechange', ready);
                ready();
            };
            registration.addEventListener('updatefound', watchInstallation);
            watchInstallation();
            ready(); // An update may already be waiting from an earlier launch.

            let checking = false;
            const check = async () => {
                if (paused || checking || document.visibilityState !== 'visible') return;
                checking = true;
                try { await registration.update(); }
                catch (error) { console.warn('Update check unavailable', error); }
                finally { checking = false; ready(); }
            };
            checkForUpdate = check;
            check();
            setInterval(check, 5 * 60 * 1000);
            const resume = () => { if (document.visibilityState === 'visible') check(); };
            document.addEventListener('visibilitychange', resume);
            window.addEventListener('pageshow', resume);
            window.addEventListener('focus', resume);
        }).catch(error => console.warn('Offline cache unavailable', error));

        navigator.serviceWorker.ready.then(registration => {
            const cacheFonts = entries => registration.active?.postMessage({
                type: 'cache-fonts',
                urls: entries.map(entry => entry.name).filter(url => new URL(url).origin === 'https://fonts.gstatic.com'),
            });
            cacheFonts(performance.getEntriesByType('resource'));
            const observer = new PerformanceObserver(list => cacheFonts(list.getEntries()));
            observer.observe({ type: 'resource' });
        }).catch(error => console.warn('Font cache unavailable', error));
    }
    return api;
})();

window.ninefoldIndexCache = (() => {
    // Share the existing catalog entry with the service worker.
    const cacheName = 'ninefold-offline-data-v1';
    const url = 'https://stefanlobbenmeier.github.io/sudoku-index/index.json';
    const legacyKey = 'ninefold.sudoku-index.v1';
    const read = async () => {
        const response = await caches.match(url, { cacheName });
        return response?.ok ? await response.text() : null;
    };
    return {
        read,
        async write(payload) {
            const cache = await caches.open(cacheName);
            await cache.put(url, new Response(payload, { headers: { 'Content-Type': 'application/json' } }));
            return await read() === payload;
        },
        readLegacy: () => localStorage.getItem(legacyKey),
        removeLegacy: () => localStorage.removeItem(legacyKey),
    };
})();
