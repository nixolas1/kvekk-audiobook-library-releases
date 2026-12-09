// Run from the repository root: node --test app/src/test/js/libby-web-recovery-lifecycle.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync('app/src/main/java/app/mybooks/sources/libby/LibbyWebRecovery.kt', 'utf8');
const polling = source.match(/"polling" -> evaluate\("""([\s\S]*?)"""\.trimIndent\(\)\)/)[1].replaceAll('$key', '"attempt"');
function fixture() {
  const callbacks = {};
  let clones = 0, syncs = 0;
  const window = { attempt: { state: 'polling', code: '12345678' } };
  const APP = { sentry: {
    get: (_path, _params, success) => { callbacks.get = success; },
    post: (_path, _params, success) => { clones++; callbacks.clone = success; },
    forgetIdentity: () => {},
  }, patron: { sync: { commence: () => { syncs++; } } } };
  vm.runInNewContext(`(()=>{${polling}})()`, { window, APP });
  return { window, callbacks, clones: () => clones, syncs: () => syncs };
}
test('late fulfilled code cannot clone after attempt is invalidated', () => {
  const f = fixture();
  delete f.window.attempt;
  f.callbacks.get({ result: 'fulfilled', blessing: 'fixture' });
  assert.equal(f.clones(), 0);
});
test('late clone completion cannot refresh identity or sync another attempt', () => {
  const f = fixture();
  f.callbacks.get({ result: 'fulfilled', blessing: 'fixture' });
  assert.equal(f.clones(), 1);
  f.window.attempt = { state: 'polling', code: '87654321' };
  f.callbacks.clone();
  assert.equal(f.syncs(), 0);
});
test('active attempt continues from fulfilled code to browser sync', () => {
  const f = fixture();
  f.callbacks.get({ result: 'fulfilled', blessing: 'fixture' });
  f.callbacks.clone();
  assert.equal(f.clones(), 1);
  assert.equal(f.syncs(), 1);
  assert.equal(f.window.attempt.code, undefined);
});

const openingTemplate = source.match(/val result = evaluate\("""([\s\S]*?)"""\.trimIndent\(\)\)/)[1];
const exactTemplate = source.match(/val exact = "([^"]+)"/)[1];
const exactExpr = exactTemplate.replaceAll('$card', "'card'").replaceAll('$title', "'42'").replaceAll('$library', "'library'");
const openingScript = openingTemplate.replaceAll('$lookup', 'APP.patron.loans.find({})')
  .replaceAll('$exact', exactExpr)
  .replaceAll('$key', '"attempt"').replaceAll('$card', '"card"').replaceAll('$title', '"42"');
const needsSyncScript = source.match(/"needs-sync"[\s\S]*?evaluate\("""([\s\S]*?)"""\.trimIndent\(\)\)/)[1].replaceAll('$key', '"attempt"');
function openingFixture() {
  // No fulfiller metadata: exact open routing must not silently fall back to a sample.
  const loan = { card: { cardId: 'card', advantageKey: 'library' }, title: { titleId: '42' }, library: { websiteId: '17' } };
  let now = 0;
  const routes = [];
  const APP = { patron: { loans: { find: () => loan }, cards: { all: [] } }, sentry: {},
    nav: { go: route => routes.push(route) }, router: { route: { path: 'library/library' } } };
  const window = { APP };
  const document = { querySelectorAll: () => [] };
  return { APP, window, routes, loan, document, time: value => { now = value; },
    run: () => vm.runInNewContext(`(()=>{${openingScript}})()`, { APP, window, document,
      Date: { now: () => now }, URL, location: { href: 'https://libbyapp.com/' },
      innerWidth: 400, innerHeight: 800, getComputedStyle: f => f.style }) };
}
test('exact route opens without fulfiller metadata, waits for initialized router', () => {
  const f = openingFixture();
  f.APP.router.route = undefined;
  assert.equal(f.run().state, 'loading');
  assert.equal(f.routes.length, 0);
  f.APP.router.route = { path: 'library/library' };
  assert.equal(f.run().state, 'opening');
  assert.deepEqual(f.routes, ['open/loan/card/42']);
});
test('startup override permits up to three delayed exact-route reassertions and matches subpaths', () => {
  const f = openingFixture();
  f.run(); f.time(7999); f.run();
  assert.equal(f.routes.length, 1);
  f.time(8000); f.run();
  assert.equal(f.routes.length, 2);
  f.time(15999); f.run();
  assert.equal(f.routes.length, 2);
  f.time(16000); f.run();
  assert.equal(f.routes.length, 3);
  f.time(24000); f.run();
  assert.equal(f.routes.length, 4);
  f.time(120000); f.run();
  assert.equal(f.routes.length, 4);
  f.document.querySelectorAll = () => [{ src: 'https://fixture.listen.libbyapp.com/player',
    style: { display: 'block', visibility: 'visible' },
    getBoundingClientRect: () => ({ width: 100, height: 100, top: 0, left: 0, bottom: 100, right: 100 }) }];
  f.APP.router.route.path = 'open/loan/card/420';
  assert.equal(f.run().state, 'opening');
  f.APP.router.route.path = 'open/loan/card/42';
  assert.equal(f.run().state, 'ready');
  f.APP.router.route.path = 'open/loan/card/42/listen';
  assert.equal(f.run().state, 'ready');
  f.APP.router.route.path = '/open/loan/card/42/listen';
  assert.equal(f.run().state, 'ready');
});
test('only a secure per-loan shelf frame makes the exact route ready', () => {
  const f = openingFixture();
  assert.equal(f.run().state, 'opening');
  f.APP.router.route.path = 'open/loan/card/42';
  const frame = { src: 'https://fixture.listen.libbyshelf.com/player',
    style: { display: 'block', visibility: 'visible' },
    getBoundingClientRect: () => ({ width: 100, height: 100, top: 0, left: 0, bottom: 100, right: 100 }) };
  f.document.querySelectorAll = () => [frame];
  assert.equal(f.run().state, 'ready');
  for (const url of ['https://libbyshelf.com.evil.example/', 'https://listen.libbyshelf.com.evil.example/',
    'https://libbyshelf.com/', 'http://fixture.listen.libbyshelf.com/']) {
    frame.src = url;
    assert.equal(f.run().state, 'opening', url);
  }
});
test('wrong card cannot trigger any exact-loan navigation', () => {
  const f = openingFixture();
  f.loan.card.cardId = 'another-card';
  assert.notEqual(f.run().state, 'ready');
  assert.equal(f.routes.length, 0);
});
test('stale existing session requests sync before falling back to clone or login', () => {
  const f = openingFixture();
  f.APP.patron.loans.find = () => null;
  f.APP.patron.cards.all = [{ cardId: 'existing-card' }];
  assert.equal(f.run().state, 'needs-sync');
  let syncOptions = null;
  f.APP.patron.sync = { commence: opts => { syncOptions = opts; } };
  const started = vm.runInNewContext(`(()=>{${needsSyncScript}})()`, {
    window: f.window, APP: f.APP, setTimeout: () => 0
  });
  assert.equal(started.state, 'syncing');
  assert.equal(f.run().state, 'syncing');
  syncOptions.onSuccess();
  assert.equal(f.run().state, 'refreshed');
});
test('library.baseKey fallback matches consortium cards without advantageKey', () => {
  const f = openingFixture();
  delete f.loan.card.advantageKey;
  f.loan.library.baseKey = 'library';
  f.document.querySelectorAll = () => [{ src: 'https://fixture.listen.libbyapp.com/player',
    style: { display: 'block', visibility: 'visible' },
    getBoundingClientRect: () => ({ width: 100, height: 100, top: 0, left: 0, bottom: 100, right: 100 }) }];
  assert.equal(f.run().state, 'opening');
  assert.deepEqual(f.routes, ['open/loan/card/42']);
  f.APP.router.route.path = 'open/loan/card/42';
  const proof = f.run();
  assert.equal(proof.state, 'ready');
  assert.equal(proof.libraryKey, 'library');
});
