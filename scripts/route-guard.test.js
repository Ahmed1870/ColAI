'use strict';
// Route Guard extension logic tests (node --test scripts/route-guard.test.js)
const test = require('node:test');
const assert = require('node:assert/strict');
const { createRouter } = require('../app/src/main/assets/extensions/route-guard/background.js');

function seeded() {
  // Advanced routing explicitly on: the fail-closed matrix below.
  const r = createRouter();
  r.applyNativeMessage({ type: 'hello', bootId: 'b1' });
  r.applyNativeMessage({ type: 'setDirectMode', enabled: false });
  return r;
}
const routeMsg = { type: 'setIdentityRoute', identityId: 'id1', routeId: 'tor:de', epoch: 2, username: 'r:tor:de:2:id1', password: 'pw' };

test('same epoch re-push is idempotent ack, not stale deadlock', () => {
  const r = seeded();
  assert.equal(r.applyNativeMessage(routeMsg).ok, true);
  const again = r.applyNativeMessage(routeMsg);
  assert.equal(again.ok, true);
  assert.equal(again.epoch, 2);
});

test('older epoch still rejected with identity and epochs named', () => {
  const r = seeded();
  r.applyNativeMessage(routeMsg);
  const stale = r.applyNativeMessage({ ...routeMsg, epoch: 1, username: 'r:tor:de:1:id1' });
  assert.equal(stale.ok, false);
  assert.equal(stale.identityId, 'id1');
  assert.equal(stale.currentEpoch, 2);
});

test('unknown tab never routes direct', () => {
  const r = seeded();
  r.applyNativeMessage(routeMsg);
  const arr = r.handleProxyRequest({ tabId: 999, url: 'https://example.com/' });
  assert.equal(arr[0].port, 18081);
  assert.ok(!arr.some((p) => p && p.type === 'direct'));
  assert.deepEqual(r.handleBeforeRequest({ tabId: 999 }), { cancel: true });
});

test('bound tab routes through router with its own username', () => {
  const r = seeded();
  r.applyNativeMessage(routeMsg);
  const bound = r.learnTab({ id: 7, cookieStoreId: 'firefox-container-id1' });
  assert.deepEqual(bound, { tabId: 7, identityId: 'id1' });
  const arr = r.handleProxyRequest({ tabId: 7, url: 'https://example.com/' });
  assert.equal(arr[0].port, 18080);
  assert.equal(arr[0].username, 'r:tor:de:2:id1');
  assert.equal(arr[0].proxyDNS, true);
});

test('direct is the default: unknown tab passes untouched, no proxy', () => {
  const r = createRouter();
  assert.equal(r.isDirectMode(), true);
  assert.deepEqual(r.handleProxyRequest({ tabId: 999, url: 'https://example.com/' }),
    [{ type: 'direct' }]);
  assert.deepEqual(r.handleBeforeRequest({ tabId: 999 }), {});
  assert.deepEqual(r.handleBeforeRequest({ tabId: -1 }), {});
});

test('proxy error never poisons direct browsing', () => {
  const r = createRouter();
  const state = r.handleProxyError(new Error('boom'));
  assert.equal(state.poisoned, false);
  assert.deepEqual(r.handleBeforeRequest({ tabId: 1 }), {});
});

test('turning advanced routing on restores fail-closed, off restores direct', () => {
  const r = seeded();
  assert.equal(r.isDirectMode(), false);
  assert.deepEqual(r.handleBeforeRequest({ tabId: 999 }), { cancel: true });
  r.handleProxyError(new Error('boom'));
  assert.equal(r.isPoisoned(), true);
  const reply = r.applyNativeMessage({ type: 'setDirectMode', enabled: true });
  assert.equal(reply.directMode, true);
  assert.equal(r.isPoisoned(), false);
  assert.deepEqual(r.handleProxyRequest({ tabId: 999 }), [{ type: 'direct' }]);
});
