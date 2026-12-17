import { test } from 'node:test';
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const template = readFileSync(new URL('../webApp/src/webMain/resources/sw.js', import.meta.url), 'utf8');
const registrationSource = readFileSync(new URL('../webApp/src/webMain/resources/offline.js', import.meta.url), 'utf8');
const generator = fileURLToPath(new URL('./prepare-offline-release.py', import.meta.url));
const scope = 'https://example.test/ninefold/';

const cacheName = (release, workerScope = scope) => `ninefold-app-${encodeURIComponent(workerScope)}:${release.manifest.version}`;

function release(version = 'old') {
    const directory = mkdtempSync(`${tmpdir()}/ninefold-offline-`);
    const files = {
        'index.html': `HTML ${version}`, 'styles.css': 'styles', 'offline.js': 'registration',
        'share/index.html': readFileSync(new URL('../webApp/src/webMain/resources/share/index.html', import.meta.url), 'utf8'),
        'webApp.js': `loader ${version}`, 'chunks/runtime.mjs': `runtime ${version}`,
        'chunks/app.wasm': `wasm ${version}`, 'fonts/fallback.ttf': 'font',
    };
    try {
        for (const [path, contents] of Object.entries(files)) {
            mkdirSync(`${directory}/${path.split('/').slice(0, -1).join('/')}`, { recursive: true });
            writeFileSync(`${directory}/${path}`, contents);
        }
        writeFileSync(`${directory}/sw.js`, template);
        writeFileSync(`${directory}/webApp.js.map`, 'source map');
        execFileSync('python3', [generator, directory]);
        const source = readFileSync(`${directory}/sw.js`, 'utf8');
        const manifest = JSON.parse(source.match(/const RELEASE = (.*);/)[1]);
        return { source, manifest, files, cacheName: `ninefold-app-${encodeURIComponent(scope)}:${manifest.version}` };
    } finally {
        rmSync(directory, { recursive: true, force: true });
    }
}

function storage() {
    const entries = new Map();
    return {
        entries,
        async match(request, { cacheName } = {}) {
            return entries.get(cacheName)?.get(typeof request === 'string' ? request : request.url)?.clone();
        },
        async open(name) {
            if (!entries.has(name)) entries.set(name, new Map());
            const cache = entries.get(name);
            const key = request => typeof request === 'string' ? request : request.url;
            return {
                async match(request) { return cache.get(key(request))?.clone(); },
                async put(request, response) { cache.set(key(request), response.clone()); },
                async keys() { return [...cache.keys()]; },
                async delete(request) { return cache.delete(key(request)); },
            };
        },
        async delete(name) { return entries.delete(name); },
        async keys() { return [...entries.keys()]; },
    };
}

function worker(release, caches, network, workerScope = scope, windows = []) {
    const handlers = {};
    const requests = [];
    let activations = 0;
    vm.runInNewContext(release.source, {
        URL, Response, AbortSignal, Uint8Array, crypto: webcrypto, caches, MessageChannel, setTimeout, clearTimeout,
        fetch: async (...args) => { requests.push(args); return network(...args); },
        self: {
            clients: { matchAll: async () => windows },
            registration: { scope: workerScope }, addEventListener: (name, handler) => { handlers[name] = handler; },
            skipWaiting: async () => { activations++; },
        },
    });
    return {
        requests,
        get activations() { return activations; },
        async dispatch(name, request) {
            let result;
            handlers[name]({ request, data: name === 'message' ? request : undefined, waitUntil: promise => { result = promise; }, respondWith: promise => { result = promise; } });
            return await result;
        },
    };
}
const networkFor = (release, workerScope = scope) => async (url) => {
    const path = new URL(url).pathname.slice(new URL(workerScope).pathname.length);
    return new Response(release.files[path], { status: path in release.files ? 200 : 404 });
};
const old = release();
const next = release('new');

test('production manifest covers nested runtime assets and changes with the release', () => {
    assert.deepEqual(old.manifest.assets.map(asset => asset.path).sort(), Object.keys(old.files).sort());
    assert.notEqual(old.manifest.version, next.manifest.version);
});

test('startup and every runtime asset use cache without waiting for the network', async () => {
    const caches = storage();
    const installer = worker(old, caches, networkFor(old));
    await installer.dispatch('install');
    assert.equal(caches.entries.get(old.cacheName).size, Object.keys(old.files).length);
    const offline = worker(old, caches, () => { throw new Error('No internet'); });
    for (const [path, contents] of Object.entries(old.files)) {
        const response = await offline.dispatch('fetch', { method: 'GET', mode: 'cors', url: scope + path });
        assert.equal(await response.text(), contents);
    }
    const page = await offline.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope + '?puzzle=123' });
    assert.equal(await page.text(), old.files['index.html']);
    assert.equal(offline.requests.length, 0);
});

test('share page forwards the puzzle and video to the app within its deployment directory', async () => {
    const previewScope = scope + 'pr-preview/pr-42/';
    const caches = storage();
    await worker(old, caches, networkFor(old, previewScope), previewScope).dispatch('install');
    const offline = worker(old, caches, () => { throw new Error('No internet'); }, previewScope);
    for (const path of ['share', 'share/', 'share/index.html']) {
        const query = '?sp=example&yt=abcdefghijk';
        const href = previewScope + path + query;
        const response = await offline.dispatch('fetch', { method: 'GET', mode: 'navigate', url: href });
        const script = (await response.text()).match(/<script>([\s\S]*?)<\/script>/)[1];
        let destination;
        vm.runInNewContext(script, { URL, location: { href, replace: value => { destination = value; } } });
        assert.equal(destination, previewScope + query);
    }
    assert.equal(offline.requests.length, 0);
});

for (const failure of ['interrupted', 'http error', 'wrong release', 'storage full']) {
    test(`${failure} during update preserves the old complete release`, async () => {
        const caches = storage();
        await worker(old, caches, networkFor(old)).dispatch('install');
        let downloaded = 0;
        if (failure === 'storage full') {
            const open = caches.open.bind(caches);
            caches.open = async name => {
                const cache = await open(name);
                if (name === next.cacheName) cache.put = async () => { throw new Error('Quota exceeded'); };
                return cache;
            };
        }
        const updater = worker(next, caches, async url => {
            if (++downloaded === 3) {
                if (failure === 'interrupted') throw new Error('Network disconnected');
                if (failure === 'http error') return new Response('Unavailable', { status: 503 });
                if (failure === 'wrong release') return new Response('File from a different deployment');
            }
            return networkFor(next)(url);
        });
        await assert.rejects(updater.dispatch('install'));
        assert.equal(caches.entries.has(next.cacheName), false);
        assert.equal(caches.entries.get(old.cacheName).size, Object.keys(old.files).length);
    });
}

test('complete update stays separate until activation and preserves puzzle/font data', async () => {
    const caches = storage();
    await worker(old, caches, networkFor(old)).dispatch('install');
    const data = await caches.open('ninefold-offline-data-v1');
    await data.put('https://fonts.gstatic.com/font.ttf', new Response('saved font'));
    const updater = worker(next, caches, networkFor(next));
    await updater.dispatch('install');
    assert.equal(caches.entries.has(old.cacheName), true);
    const oldPage = await worker(old, caches, networkFor(next)).dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    assert.equal(await oldPage.text(), old.files['index.html']);
    await updater.dispatch('activate');
    assert.equal(caches.entries.has(old.cacheName), false);
    assert.equal(caches.entries.has('ninefold-offline-data-v1'), true);
    const newPage = await updater.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    assert.equal(await newPage.text(), next.files['index.html']);
});

for (const previewRelease of [old, next]) {
    test(`deployment scopes retain independent caches with ${previewRelease === old ? 'identical' : 'different'} releases`, async () => {
        const caches = storage();
        const previewScope = scope + 'pr-preview/pr-123/';
        const main = worker(old, caches, networkFor(old));
        const preview = worker(previewRelease, caches, networkFor(previewRelease, previewScope), previewScope);
        await main.dispatch('install');
        await main.dispatch('activate');
        await preview.dispatch('install');
        await preview.dispatch('activate');
        assert.equal(caches.entries.has(old.cacheName), true);
        assert.equal(caches.entries.has(cacheName(previewRelease, previewScope)), true);

        const update = worker(next, caches, networkFor(next));
        await update.dispatch('install');
        await update.dispatch('activate');
        assert.equal(caches.entries.has(old.cacheName), false);
        assert.equal(caches.entries.has(cacheName(previewRelease, previewScope)), true);
        for (const [release, workerScope] of [[next, scope], [previewRelease, previewScope]]) {
            const offline = worker(release, caches, () => { throw new Error('No internet'); }, workerScope);
            for (const [path, contents] of Object.entries(release.files)) {
                const response = await offline.dispatch('fetch', { method: 'GET', mode: 'cors', url: workerScope + path });
                assert.equal(await response.text(), contents);
            }
            const page = await offline.dispatch('fetch', { method: 'GET', mode: 'navigate', url: workerScope });
            assert.equal(await page.text(), release.files['index.html']);
            assert.equal(offline.requests.length, 0);
        }
    });
}

test('failed installation in another scope preserves an identical installed release', async () => {
    const caches = storage();
    await worker(old, caches, networkFor(old)).dispatch('install');
    const previewScope = scope + 'pr-preview/pr-123/';
    const preview = worker(old, caches, async () => new Response('Unavailable', { status: 503 }), previewScope);
    await assert.rejects(preview.dispatch('install'));
    assert.equal(caches.entries.has(cacheName(old, previewScope)), false);
    const page = await worker(old, caches, networkFor(old)).dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    assert.equal(await page.text(), old.files['index.html']);
});

test('a missing cached shell does not fall through to an incompatible online version', async () => {
    const offline = worker(old, storage(), () => { throw new Error('Should not fetch'); });
    const response = await offline.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    assert.equal(response.status, 503);
    assert.match(await response.text(), /Repair app/);
    assert.equal(offline.requests.length, 0);
});


test('catalog falls back offline and legacy remote puzzle responses are pruned', async () => {
    const caches = storage();
    const data = await caches.open('ninefold-offline-data-v1');
    const legacy = 'https://sudokupad.svencodes.com/ctclegacy/test';
    const index = 'https://stefanlobbenmeier.github.io/sudoku-index/index.json';
    const puzzle = 'https://stefanlobbenmeier.github.io/sudoku-index/puzzles/dGVzdA.json';
    const catalog = { schemaVersion: 1, generatedAt: '2026-10-12', entries: [], sources: [] };
    await data.put(legacy, new Response('old puzzle'));
    const online = worker(old, caches, () => Response.json(catalog));
    await online.dispatch('activate');
    assert.equal(await data.match(legacy), undefined);
    const request = { method: 'GET', mode: 'cors', url: index };
    assert.deepEqual(await (await online.dispatch('fetch', request)).json(), catalog);
    assert.equal(await data.match(index), undefined);
    const localStorage = new Map([['ninefold.sudoku-index.v1', JSON.stringify(catalog)], ['ninefold.settings.v1', '{}']]);
    const window = {};
    vm.runInNewContext(registrationSource, {
        window, navigator: {}, caches, Response,
        localStorage: { getItem: key => localStorage.get(key) ?? null, removeItem: key => localStorage.delete(key) },
    });
    const indexCache = window.ninefoldIndexCache;
    assert.equal(await indexCache.read(), null);
    const payload = indexCache.readLegacy();
    assert.equal(await indexCache.write(payload), true);
    assert.equal(await indexCache.read(), payload);
    indexCache.removeLegacy();
    assert.equal(indexCache.readLegacy(), null);
    assert.equal(localStorage.get('ninefold.settings.v1'), '{}');
    const offline = worker(old, caches, () => { throw new Error('Offline'); });
    const saved = await offline.dispatch('fetch', request);
    assert.deepEqual(await saved.json(), catalog);
    assert.equal(saved.headers.get('X-Ninefold-Saved-Index'), 'true');
    assert.equal(await offline.dispatch('fetch', { ...request, url: puzzle }), undefined);
});

test('a running app can withhold automatic activation until explicit acceptance', async () => {
    const client = { url: scope, postMessage: (message, ports) => {
        assert.equal(message.type, 'update-consent');
        ports[0].postMessage({ allowed: false });
    } };
    const updater = worker(next, storage(), networkFor(next), scope, [client]);
    await updater.dispatch('install');
    assert.equal(updater.activations, 0);
    await updater.dispatch('message', { type: 'unrelated' });
    assert.equal(updater.activations, 0);
    await updater.dispatch('message', { type: 'activate-update' });
    assert.equal(updater.activations, 1);
});

const settle = () => new Promise(resolve => setImmediate(resolve));

async function browserUpdates({ waiting = null, controlled = true, supported = true, home = true } = {}) {
    const window = new EventTarget();
    const document = new EventTarget();
    document.visibilityState = 'visible';
    let reloads = 0;
    window.location = { reload: () => reloads++ };
    const registration = new EventTarget();
    registration.waiting = waiting;
    registration.installing = null;
    let checks = 0;
    let offline = false;
    registration.update = async () => { checks++; if (offline) throw new Error('Offline'); };
    const serviceWorker = new EventTarget();
    serviceWorker.controller = controlled ? {} : null;
    let registrationArgs;
    serviceWorker.register = async (...args) => { registrationArgs = args; return registration; };
    serviceWorker.ready = Promise.resolve(registration);
    const intervals = [];
    const timeouts = new Map();
    vm.runInNewContext(registrationSource, {
        window, document, navigator: supported ? { serviceWorker } : {}, URL,
        performance: { getEntriesByType: () => [] },
        PerformanceObserver: class { observe() {} }, console: { warn() {} },
        setInterval: (callback, delay) => intervals.push({ callback, delay }),
        setTimeout: callback => { timeouts.set(callback, callback); return callback; },
        clearTimeout: id => timeouts.delete(id),
    });
    if (home) window.ninefoldUpdate.setPaused(false);
    await settle();
    const states = [];
    const unsubscribe = window.ninefoldUpdate.subscribe(value => states.push(value));
    return {
        window, document, registration, serviceWorker, intervals, timeouts, states, unsubscribe,
        get checks() { return checks; }, get reloads() { return reloads; },
        get registrationArgs() { return registrationArgs; },
        offline: value => { offline = value; },
    };
}

test('checks on launch, every five minutes, and visible app resumes; offline checks recover', async () => {
    const page = await browserUpdates();
    assert.equal(page.registrationArgs[0], 'sw.js');
    assert.equal(page.registrationArgs[1].updateViaCache, 'none');
    assert.equal(page.checks, 1);
    assert.equal(page.intervals.length, 1);
    assert.equal(page.intervals[0].delay, 300000);
    await page.intervals[0].callback();
    assert.equal(page.checks, 2);
    page.offline(true);
    await page.intervals[0].callback();
    page.offline(false);
    await page.intervals[0].callback();
    assert.equal(page.checks, 4);
    for (const event of ['visibilitychange', 'pageshow', 'focus']) {
        const target = event === 'visibilitychange' ? page.document : page.window;
        page.document.visibilityState = 'hidden';
        target.dispatchEvent(new Event(event));
        await settle();
        const before = page.checks;
        page.document.visibilityState = 'visible';
        target.dispatchEvent(new Event(event));
        await settle();
        assert.equal(page.checks, before + 1);
    }
    assert.deepEqual([...new Set(page.states)], ['None']);
    assert.equal(page.reloads, 0);
});

test('prompts only after a complete update, accepts explicitly, and reloads once on takeover', async () => {
    const page = await browserUpdates();
    const messages = [];
    const installing = new EventTarget();
    installing.postMessage = message => messages.push(message.type);
    page.registration.installing = installing;
    page.registration.dispatchEvent(new Event('updatefound'));
    installing.state = 'installing';
    installing.dispatchEvent(new Event('statechange'));
    assert.equal(page.states.at(-1), 'None');
    // A failed/interrupted install never becomes a waiting worker.
    installing.state = 'redundant';
    installing.dispatchEvent(new Event('statechange'));
    assert.equal(page.states.at(-1), 'None');
    page.registration.waiting = installing;
    installing.state = 'installed';
    installing.dispatchEvent(new Event('statechange'));
    assert.equal(page.states.at(-1), 'Ready');
    assert.deepEqual(messages, []);
    page.window.ninefoldUpdate.apply();
    page.window.ninefoldUpdate.apply();
    assert.deepEqual(messages, ['activate-update']);
    assert.equal(page.states.at(-1), 'Applying');
    assert.equal(page.reloads, 0);
    page.serviceWorker.dispatchEvent(new Event('controllerchange'));
    page.serviceWorker.dispatchEvent(new Event('controllerchange'));
    assert.equal(page.reloads, 1);
    assert.equal(page.timeouts.size, 0);
});

test('an update already waiting at launch is available to late subscribers and can retry activation', async () => {
    const messages = [];
    const page = await browserUpdates({ waiting: { postMessage: message => messages.push(message.type) } });
    assert.deepEqual(page.states, ['Ready']);
    page.window.ninefoldUpdate.apply();
    for (const callback of page.timeouts.values()) callback();
    assert.equal(page.states.at(-1), 'Failed');
    page.window.ninefoldUpdate.apply();
    assert.equal(page.states.at(-1), 'Applying');
    assert.deepEqual(messages, ['activate-update', 'activate-update']);
    page.unsubscribe();
    for (const callback of page.timeouts.values()) callback();
    assert.equal(page.states.at(-1), 'Applying');
});

test('startup assumes consent until Home is reached, including a late waiting update', async () => {
    for (const alreadyWaiting of [false, true]) {
        const messages = [];
        const waiting = { postMessage: message => messages.push(message.type) };
        const page = await browserUpdates({ home: false, waiting: alreadyWaiting ? waiting : null });
        if (!alreadyWaiting) {
            page.registration.waiting = waiting;
            page.registration.dispatchEvent(new Event('updatefound'));
            await page.intervals[0].callback();
        }
        assert.deepEqual(messages, ['activate-update']);
        assert.equal(page.states.at(-1), 'Applying');
        page.serviceWorker.dispatchEvent(new Event('controllerchange'));
        assert.equal(page.reloads, 1);
    }
});

test('worker consent follows startup, playing, and Home state', async () => {
    const page = await browserUpdates({ home: false });
    const consent = () => {
        let allowed;
        const event = new Event('message');
        event.data = { type: 'update-consent' };
        event.ports = [{ postMessage: reply => { allowed = reply.allowed; } }];
        page.serviceWorker.dispatchEvent(event);
        return allowed;
    };
    assert.equal(consent(), true);
    page.window.ninefoldUpdate.setPaused(true);
    assert.equal(consent(), false);
    page.window.ninefoldUpdate.setPaused(false);
    assert.equal(consent(), false);
});

test('opening a puzzle before Home prevents automatic activation', async () => {
    const messages = [];
    const page = await browserUpdates({ home: false });
    page.window.ninefoldUpdate.setPaused(true);
    page.registration.waiting = { postMessage: message => messages.push(message.type) };
    const installing = new EventTarget();
    page.registration.installing = installing;
    page.registration.dispatchEvent(new Event('updatefound'));
    installing.dispatchEvent(new Event('statechange'));
    assert.deepEqual(messages, []);
    page.window.ninefoldUpdate.setPaused(false);
    await settle();
    assert.equal(page.states.at(-1), 'Ready');
    assert.deepEqual(messages, []);
});

test('one running app withholds consent even when another startup allows it', async () => {
    const clients = [true, false].map(allowed => ({
        url: scope, postMessage: (_, ports) => ports[0].postMessage({ allowed }),
    }));
    const updater = worker(next, storage(), networkFor(next), scope, clients);
    await updater.dispatch('install');
    assert.equal(updater.activations, 0);
});

test('a complete worker activates when startup is broken or every page consents', async () => {
    for (const clients of [[], [{ url: scope, postMessage() {} }], [{
        url: scope, postMessage: (_, ports) => ports[0].postMessage({ allowed: true }),
    }]]) {
        const updater = worker(next, storage(), networkFor(next), scope, clients);
        await updater.dispatch('install');
        assert.equal(updater.activations, 1);
    }
});

test('initial installation and unsupported browsers do not prompt or reload', async () => {
    const page = await browserUpdates({ controlled: false });
    page.serviceWorker.controller = {};
    page.serviceWorker.dispatchEvent(new Event('controllerchange'));
    assert.equal(page.reloads, 0);
    assert.equal(page.states.at(-1), 'None');
    const unsupported = await browserUpdates({ supported: false });
    assert.deepEqual(unsupported.states, ['None']);
    assert.equal(unsupported.intervals.length, 0);
});


test('accepted update preserves assets for pages still controlled by the previous worker', async () => {
    const caches = storage();
    const previous = worker(old, caches, networkFor(old));
    await previous.dispatch('install');
    const updater = worker(next, caches, networkFor(next), scope, [{ url: scope + '?puzzle=synthetic' }]);
    await updater.dispatch('install');
    await updater.dispatch('message', { type: 'activate-update' });
    await updater.dispatch('activate');
    const page = await previous.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    assert.equal(await page.text(), old.files['index.html']);
    for (const [path, contents] of Object.entries(old.files)) {
        const asset = await previous.dispatch('fetch', { method: 'GET', mode: 'cors', url: scope + path });
        assert.equal(await asset.text(), contents);
    }
    assert.equal(await (await updater.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope })).text(), next.files['index.html']);
});

test('repair checks the network before unregistering and never clears stored data', async () => {
    const broken = worker(old, storage(), () => { throw new Error('Offline'); });
    const response = await broken.dispatch('fetch', { method: 'GET', mode: 'navigate', url: scope });
    const html = await response.text();
    const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
    for (const online of [false, true]) {
        const button = {};
        const status = {};
        const calls = [];
        vm.runInNewContext(script, {
            URL, Date,
            document: { getElementById: id => id === 'repair' ? button : status },
            location: { href: scope + '?puzzle=synthetic', reload: () => calls.push('reload') },
            navigator: { serviceWorker: { getRegistration: async () => ({ unregister: async () => calls.push('unregister') }) } },
            fetch: async (url, options) => {
                calls.push('fetch');
                assert.equal(url.pathname, '/ninefold/');
                assert.equal(options.cache, 'no-store');
                return { ok: online };
            },
        });
        await button.onclick();
        assert.deepEqual(calls, online ? ['fetch', 'unregister', 'reload'] : ['fetch']);
        if (!online) {
            assert.equal(button.disabled, false);
            assert.match(status.textContent, /try again/);
        }
    }
});

test('playing pauses update checks and defers cross-tab reload until browsing', async () => {
    const page = await browserUpdates();
    page.window.ninefoldUpdate.setPaused(true);
    await page.intervals[0].callback();
    for (const event of ['focus', 'pageshow']) page.window.dispatchEvent(new Event(event));
    page.document.dispatchEvent(new Event('visibilitychange'));
    await settle();
    assert.equal(page.checks, 1);
    page.window.ninefoldUpdate.setPaused(false);
    await settle();
    assert.equal(page.checks, 2);
    page.window.ninefoldUpdate.setPaused(true);
    page.serviceWorker.dispatchEvent(new Event('controllerchange'));
    page.serviceWorker.dispatchEvent(new Event('controllerchange'));
    assert.equal(page.reloads, 0);
    page.window.ninefoldUpdate.setPaused(false);
    assert.equal(page.reloads, 1);
});


function browserThumbnails(caches, fetch) {
    const window = {};
    vm.runInNewContext(registrationSource, {
        window, navigator: {}, URL, caches, fetch,
        FileReader: class {
            async readAsDataURL(blob) {
                this.result = `data:${blob.type};base64,${Buffer.from(await blob.arrayBuffer()).toString('base64')}`;
                this.onload();
            }
        },
    });
    return window.ninefoldThumbnailCache;
}

const thumbnailResponse = () => new Response('synthetic thumbnail', { headers: { 'Content-Type': 'image/jpeg' } });
const thumbnailData = 'data:image/jpeg;base64,' + Buffer.from('synthetic thumbnail').toString('base64');

test('Browse saves thumbnails on the first visit and reads them before refreshing', async () => {
    const caches = storage();
    const url = 'https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg';
    const missing = 'https://i.ytimg.com/vi/bbbbbbbbbbb/hqdefault.jpg';
    const requests = [];
    const firstVisit = browserThumbnails(caches, request => {
        requests.push(request);
        return request === url ? thumbnailResponse() : new Response('missing', { status: 404 });
    });
    assert.equal(await firstVisit.resolve(url, false), thumbnailData);
    assert.equal(await firstVisit.resolve(missing, false), null);
    assert.deepEqual(requests, [url, missing]);
    const saved = await caches.open('ninefold-thumbnails-v1');
    assert.equal(await saved.match(missing), undefined);

    const offlineRequests = [];
    const returningVisit = browserThumbnails(caches, request => {
        offlineRequests.push(request);
        throw new Error('No internet');
    });
    assert.equal(await returningVisit.resolve(url, true), thumbnailData);
    assert.equal(await returningVisit.resolve(missing, true), null);
    assert.equal(await returningVisit.resolve(url, false), thumbnailData);
    assert.deepEqual(offlineRequests, []);
});

test('thumbnail cache is bounded and unrelated images keep their original URLs', async () => {
    const caches = storage();
    const thumbnails = browserThumbnails(caches, thumbnailResponse);
    const cache = await caches.open('ninefold-thumbnails-v1');
    const oldest = 'https://i.ytimg.com/vi/00000000000/hqdefault.jpg';
    await cache.put(oldest, thumbnailResponse());
    assert.equal(await thumbnails.resolve(oldest, true), thumbnailData);
    for (let i = 1; i < 201; i++) {
        await thumbnails.resolve(`https://i.ytimg.com/vi/${String(i).padStart(11, '0')}/hqdefault.jpg`, false);
    }
    assert.equal((await cache.keys()).length, 200);
    assert.equal(await cache.match(oldest), undefined);
    const unrelated = 'https://example.test/unrelated.jpg';
    assert.equal(await thumbnails.resolve(unrelated, false), unrelated);
    assert.equal(await thumbnails.resolve(unrelated, true), null);
});

test('unavailable Cache Storage still allows Browse to load thumbnails after refresh', async () => {
    const thumbnails = browserThumbnails({
        async match() { throw new Error('Storage disabled'); },
        async open() { throw new Error('Storage disabled'); },
    }, thumbnailResponse);
    assert.equal(await thumbnails.resolve('https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg', false), thumbnailData);
});
