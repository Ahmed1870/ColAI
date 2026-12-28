'use strict';
/*
 * Route Guard spike — per-tab fail-closed proxy routing for GeckoView.
 *
 * Truth ownership:
 *   - The app owns identity -> {route, epoch} and pushes it over native
 *     messaging (background port, nativeApp "monzoma_route_guard").
 *   - The extension owns tabId -> identityId, learned from tabs.onCreated /
 *     tabs.onUpdated / tabs.query cookieStoreId ("firefox-container-<contextId>")
 *     and/or an explicit bindTab native message. The app has no GeckoView API
 *     to learn a session's tabId, so the extension reports every binding back
 *     ({type:"tabBound"}) and the app must not navigate a session until the
 *     binding for its identity is acked. Unknown tab => reject, never direct.
 *   - cookieStoreId inside proxy.onRequest details is NOT used (Bug 1948114:
 *     it reports "firefox-default" on GeckoView).
 *
 * Fail-closed layers:
 *   1. webRequest.onBeforeRequest (blocking) cancels any http/https/ws/wss
 *      request whose tab is unknown, tabId is -1/missing (speculative,
 *      service-worker and speculation-rules requests land here), the identity
 *      has no route, or the guard is poisoned.
 *   2. proxy.onRequest returns [routerSocks, blackholeSocks, null].
 *      - The local router is always the first hop, including for the explicit
 *        "direct" route (username encodes route+epoch). {type:"direct"} is
 *        never returned: it falls back to browser-defined proxy settings.
 *      - The blackhole is a second always-listening local SOCKS endpoint that
 *        rejects every CONNECT. It only gets used if the router endpoint is
 *        unreachable, so a dead router cannot fall through to direct.
 *      - The trailing null suppresses failover to any browser-defined proxy
 *        (MDN proxy.onRequest). NOTE: null itself means a direct connection,
 *        so it is only reachable if BOTH local endpoints are unreachable.
 *        That residual case must be proven on device (kill both listeners)
 *        and is why layer 1 + app-side navigation gating exist. The router
 *        must answer a dead exit with a SOCKS error reply, never by closing
 *        its listener, so Gecko never failovers past a reachable router.
 *   3. proxy.onError (invalid ProxyInfo => Gecko would connect directly,
 *      Bug 1528873 pattern) poisons the guard: everything is cancelled until
 *      the app explicitly resets it over native messaging.
 *
 * Epochs: setIdentityRoute with epoch <= current epoch for that identity is
 * ignored as stale, unless it carries a new bootId (app restart), which
 * resets the whole map. connectionIsolationKey embeds identity+epoch so a
 * route switch cannot reuse connections from the previous exit.
 */

const NATIVE_APP = 'monzoma_route_guard';
const CONTAINER_PREFIX = 'firefox-container-';

function createRouter(config) {
  const cfg = Object.assign(
    {
      routerHost: '127.0.0.1',
      routerPort: 18080, // local SOCKS5 router (sing-box/Arti front door)
      blackholeHost: '127.0.0.1',
      blackholePort: 18081, // always-listening reject-only SOCKS5 endpoint
      failoverTimeoutSec: 3,
    },
    config || {}
  );

  let bootId = null;
  // Ahmed's simplification (28 Dec 2026): direct is the product, his
  // external VPN is the exit. Direct mode is therefore the DEFAULT and
  // requests pass untouched; the app only turns it off when advanced
  // per-tab routing is explicitly enabled, and routed navigation stays
  // gated app-side until routes are pushed+acked, so a routed tab can
  // never leak through this default.
  let directMode = true;
  let poisoned = false;
  let poisonReason = null;
  const identityRoutes = new Map(); // identityId -> {routeId, epoch, username, password}
  const tabIdentity = new Map(); // tabId -> identityId
  const stats = { proxied: 0, rejected: 0, cancelled: 0, staleIgnored: 0 };

  function socksInfo(host, port, username, password, isolationKey) {
    const info = {
      type: 'socks',
      host,
      port,
      username,
      proxyDNS: true, // ProxyInfo.proxyDNS defaults to false; must opt in
      failoverTimeout: cfg.failoverTimeoutSec,
      connectionIsolationKey: isolationKey,
    };
    if (password) info.password = password;
    return info;
  }

  function rejectArray(reason) {
    stats.rejected += 1;
    return [
      socksInfo(cfg.blackholeHost, cfg.blackholePort, 'reject:' + reason, null, 'reject'),
      socksInfo(cfg.blackholeHost, cfg.blackholePort, 'reject:' + reason, null, 'reject'),
      null,
    ];
  }

  function routeForTab(tabId) {
    if (!Number.isInteger(tabId) || tabId < 0) return null;
    const identityId = tabIdentity.get(tabId);
    if (!identityId) return null;
    const route = identityRoutes.get(identityId);
    if (!route) return null;
    return { identityId, route };
  }

  // --- native-message / app-driven state -----------------------------------

  function applyNativeMessage(msg) {
    if (!msg || typeof msg.type !== 'string') return { ok: false, error: 'bad-message' };
    switch (msg.type) {
      case 'hello': {
        // New app boot: previous map is void. Routes must be re-pushed
        // before any navigation is allowed (unknown => reject meanwhile).
        if (msg.bootId && msg.bootId !== bootId) {
          bootId = msg.bootId;
          identityRoutes.clear();
          poisoned = false;
          poisonReason = null;
        }
        return { ok: true, bootId };
      }
      case 'setIdentityRoute': {
        const { identityId, routeId, epoch, username, password } = msg;
        if (!identityId || !routeId || !Number.isInteger(epoch) || !username) {
          return { ok: false, error: 'bad-route' };
        }
        const current = identityRoutes.get(identityId);
        if (current && epoch === current.epoch &&
            current.username === username && current.routeId === routeId) {
          // Idempotent re-push (app re-prepares every navigation and after
          // a port reconnect the app cleared its ack map): re-ack instead
          // of deadlocking the gate on a stale-epoch refusal.
          return { ok: true, identityId, epoch, idempotent: true };
        }
        if (current && epoch <= current.epoch) {
          stats.staleIgnored += 1;
          return { ok: false, error: 'stale-epoch', identityId, epoch, currentEpoch: current.epoch };
        }
        identityRoutes.set(identityId, { routeId, epoch, username, password: password || null });
        return { ok: true, identityId, epoch };
      }
      case 'setDirectMode': {
        directMode = msg.enabled !== false;
        if (directMode) { poisoned = false; poisonReason = null; }
        return { ok: true, directMode };
      }
      case 'removeIdentityRoute': {
        identityRoutes.delete(msg.identityId);
        return { ok: true };
      }
      case 'bindTab': {
        if (!Number.isInteger(msg.tabId) || msg.tabId < 0 || !msg.identityId) {
          return { ok: false, error: 'bad-bind' };
        }
        tabIdentity.set(msg.tabId, msg.identityId);
        return { ok: true, tabId: msg.tabId, identityId: msg.identityId };
      }
      case 'unbindTab': {
        tabIdentity.delete(msg.tabId);
        return { ok: true };
      }
      case 'resetPoison': {
        poisoned = false;
        poisonReason = null;
        return { ok: true };
      }
      case 'snapshot': {
        return {
          ok: true,
          bootId,
          poisoned,
          poisonReason,
          directMode,
          identities: Array.from(identityRoutes.entries()).map(([id, r]) => ({
            identityId: id, routeId: r.routeId, epoch: r.epoch,
          })),
          tabs: Array.from(tabIdentity.entries()).map(([tabId, identityId]) => ({ tabId, identityId })),
          stats: Object.assign({}, stats),
        };
      }
      default:
        return { ok: false, error: 'unknown-type' };
    }
  }

  // Learn tabId -> identity from the tabs API. cookieStoreId on a Tab object
  // is the documented workaround for Bug 1948114; the value inside
  // proxy.onRequest details is the broken one and is never read here.
  function learnTab(tab) {
    if (!tab || !Number.isInteger(tab.id) || tab.id < 0) return null;
    const store = tab.cookieStoreId || '';
    if (!store.startsWith(CONTAINER_PREFIX)) return null;
    const identityId = store.slice(CONTAINER_PREFIX.length);
    if (!identityId || identityId === 'default') return null;
    const previous = tabIdentity.get(tab.id);
    tabIdentity.set(tab.id, identityId);
    return previous === identityId ? null : { tabId: tab.id, identityId };
  }

  function forgetTab(tabId) {
    tabIdentity.delete(tabId);
  }

  // --- request path (synchronous; no awaits, no tabs.get per request) -----

  function handleProxyRequest(details) {
    if (directMode) { stats.proxied += 1; return [{ type: 'direct' }]; }
    if (poisoned) return rejectArray('poisoned');
    const found = routeForTab(details && details.tabId);
    if (!found) return rejectArray('unknown-tab');
    stats.proxied += 1;
    const { identityId, route } = found;
    return [
      socksInfo(
        cfg.routerHost, cfg.routerPort, route.username, route.password,
        identityId + ':' + route.epoch
      ),
      socksInfo(cfg.blackholeHost, cfg.blackholePort, 'reject:router-down', null, 'reject'),
      null,
    ];
  }

  function handleBeforeRequest(details) {
    if (directMode) return {};
    if (poisoned) { stats.cancelled += 1; return { cancel: true }; }
    if (!routeForTab(details && details.tabId)) {
      stats.cancelled += 1;
      return { cancel: true };
    }
    return {};
  }

  function handleProxyError(error) {
    if (directMode) return { poisoned: false, poisonReason: null };
    poisoned = true;
    poisonReason = String((error && error.message) || error || 'proxy-error');
    return { poisoned, poisonReason };
  }

  return {
    config: cfg,
    applyNativeMessage,
    learnTab,
    forgetTab,
    handleProxyRequest,
    handleBeforeRequest,
    handleProxyError,
    routeForTab,
    isPoisoned: () => poisoned,
    isDirectMode: () => directMode,
  };
}

// --- Gecko wiring (skipped under Node tests that inject a mock) ------------

function initInBrowser(browserApi) {
  const router = createRouter();
  let nativePort = null;

  function postNative(msg) {
    try { if (nativePort) nativePort.postMessage(msg); } catch (e) { /* app gone; guard stays fail-closed */ }
  }

  function connectNative() {
    try {
      nativePort = browserApi.runtime.connectNative(NATIVE_APP);
    } catch (e) {
      nativePort = null;
      return;
    }
    nativePort.onMessage.addListener((msg) => {
      const reply = router.applyNativeMessage(msg);
      postNative({ type: 'ack', inReplyTo: msg && msg.type, reply });
      if (msg && msg.type === 'hello') {
        // App (re)started with an empty binding map while this background
        // page may have survived: re-report every known tab binding, or
        // the navigation gate waits forever for a tabBound that already
        // happened in a previous app process.
        const snap = router.applyNativeMessage({ type: 'snapshot' });
        (snap.tabs || []).forEach((t) =>
          postNative({ type: 'tabBound', tabId: t.tabId, identityId: t.identityId }));
        if (browserApi.tabs && browserApi.tabs.query) {
          browserApi.tabs.query({}).then((tabs) => tabs.forEach(onTab)).catch(() => {});
        }
      }
    });
    nativePort.onDisconnect.addListener(() => {
      nativePort = null;
      // Do not clear routes on disconnect: in-flight tabs keep their last
      // known route; new/unknown tabs still reject. Reconnect lazily.
      setTimeout(connectNative, 1000);
    });
    postNative({ type: 'ready', snapshot: router.applyNativeMessage({ type: 'snapshot' }) });
  }

  browserApi.proxy.onRequest.addListener(
    (details) => router.handleProxyRequest(details),
    { urls: ['<all_urls>'] }
  );
  if (browserApi.proxy.onError) {
    browserApi.proxy.onError.addListener((error) => {
      const state = router.handleProxyError(error);
      postNative({ type: 'poisoned', reason: state.poisonReason });
    });
  }
  browserApi.webRequest.onBeforeRequest.addListener(
    (details) => router.handleBeforeRequest(details),
    { urls: ['http://*/*', 'https://*/*', 'ws://*/*', 'wss://*/*'] },
    ['blocking']
  );

  if (browserApi.tabs) {
    const onTab = (tab) => {
      const bound = router.learnTab(tab);
      // Always report, even when unchanged: the app may have restarted
      // and lost its binding map while this page kept it.
      if (bound) {
        postNative({ type: 'tabBound', tabId: bound.tabId, identityId: bound.identityId });
      } else if (tab && Number.isInteger(tab.id)) {
        const snap = router.applyNativeMessage({ type: 'snapshot' });
        const known = (snap.tabs || []).find((t) => t.tabId === tab.id);
        if (known) postNative({ type: 'tabBound', tabId: known.tabId, identityId: known.identityId });
      }
    };
    if (browserApi.tabs.onCreated) browserApi.tabs.onCreated.addListener(onTab);
    if (browserApi.tabs.onUpdated) {
      browserApi.tabs.onUpdated.addListener((tabId, changeInfo, tab) => onTab(tab));
    }
    if (browserApi.tabs.onRemoved) {
      browserApi.tabs.onRemoved.addListener((tabId) => router.forgetTab(tabId));
    }
    if (browserApi.tabs.query) {
      const queryTabs = () =>
        browserApi.tabs.query({}).then((tabs) => tabs.forEach(onTab)).catch(() => {});
      queryTabs();
      // Tabs created before this background page finished starting may
      // miss onCreated; re-query so binding cannot silently never happen.
      setInterval(queryTabs, 2000);
    }
  }

  // Global (not per-tab) privacy settings. Read back and report; a failed
  // set must be visible to the app, never silently assumed.
  async function applyPrivacy() {
    const report = { type: 'privacyReport' };
    try {
      const net = browserApi.privacy && browserApi.privacy.network;
      if (!net) { report.error = 'privacy.network unavailable'; postNative(report); return; }
      if (net.webRTCIPHandlingPolicy) {
        await net.webRTCIPHandlingPolicy.set({ value: 'disable_non_proxied_udp' });
        report.webRTCIPHandlingPolicy = await net.webRTCIPHandlingPolicy.get({});
      }
      if (net.networkPredictionEnabled) {
        await net.networkPredictionEnabled.set({ value: false });
        report.networkPredictionEnabled = await net.networkPredictionEnabled.get({});
      }
    } catch (e) {
      report.error = String((e && e.message) || e);
    }
    postNative(report);
  }

  connectNative();
  applyPrivacy();
  return router;
}

if (typeof browser !== 'undefined' && browser.proxy && browser.webRequest) {
  initInBrowser(browser);
}

if (typeof module !== 'undefined' && module.exports) {
  module.exports = { createRouter, initInBrowser, NATIVE_APP, CONTAINER_PREFIX };
}
