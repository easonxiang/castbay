import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import worker from './index.js';

test('all requests enter the Worker before static asset handling', async () => {
  const config = await readFile(new URL('../wrangler.jsonc', import.meta.url), 'utf8');
  assert.match(config, /"run_worker_first":\s*\[\s*"\/\*"\s*\]/);
});

test('thin proxy forwards /api/stats, /api/stats/delete, /api/reports to CAST_OPS and strips X-CastBay-Client-IP', async () => {
  for (const path of ['/api/stats', '/api/stats/delete', '/api/reports']) {
    let seen = null;
    const env = {
      CAST_OPS: {
        fetch: async (req) => {
          seen = { url: req.url, method: req.method, headers: req.headers, body: await req.text() };
          return new Response('ok', { status: 201, headers: { 'X-Upstream': 'ops' } });
        },
      },
    };
    const res = await worker.fetch(
      new Request(`https://castbay.weenas.com${path}?v=1`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'CF-Connecting-IP': '1.2.3.4', 'X-CastBay-Client-IP': '9.9.9.9' },
        body: '{"test":true}',
      }),
      env,
      { waitUntil() {} },
    );
    assert.equal(res.status, 201);
    assert.equal(res.headers.get('X-Upstream'), 'ops');
    assert.equal(seen.url, `https://castbay.weenas.com${path}?v=1`);
    assert.equal(seen.method, 'POST');
    assert.equal(seen.headers.get('X-CastBay-Client-IP'), null);
    assert.equal(seen.headers.get('CF-Connecting-IP'), '1.2.3.4');
    assert.equal(seen.body, '{"test":true}');
  }

  // GET on ops path reaches ops and returns 405
  const getEnv = { CAST_OPS: { fetch: async () => new Response('{"error":"method"}', { status: 405, headers: { Allow: 'POST' } }) } };
  const getRes = await worker.fetch(new Request('https://castbay.weenas.com/api/stats', { method: 'GET' }), getEnv, { waitUntil() {} });
  assert.equal(getRes.status, 405);
  assert.equal(getRes.headers.get('Allow'), 'POST');

  // GET /api/stats/devices forwards to CAST_OPS
  const devicesEnv = { CAST_OPS: { fetch: async () => new Response('{"models":[]}', { status: 200 }) } };
  const devicesRes = await worker.fetch(new Request('https://castbay.app/api/stats/devices', { method: 'GET' }), devicesEnv, { waitUntil() {} });
  assert.equal(devicesRes.status, 200);
  assert.equal(await devicesRes.text(), '{"models":[]}');
});

test('thin proxy returns 503/404 with no-store when CAST_OPS is missing or route is unknown', async () => {
  const missing = await worker.fetch(new Request('https://castbay.weenas.com/api/stats', { method: 'POST', body: '{}' }), {}, { waitUntil() {} });
  assert.equal(missing.status, 503);
  assert.equal(missing.headers.get('Cache-Control'), 'no-store');

  const env = { CAST_OPS: { fetch: async () => new Response('should not be called', { status: 200 }) } };
  const unknown = await worker.fetch(new Request('https://castbay.weenas.com/api/unknown'), env, { waitUntil() {} });
  assert.equal(unknown.status, 404);
  assert.equal(unknown.headers.get('Cache-Control'), 'no-store');
  assert.equal((await worker.fetch(new Request('https://castbay.weenas.com/internal/update-check', { method: 'POST' }), env, { waitUntil() {} })).status, 404);
});

test('/latest.json GET counts via CAST_OPS waitUntil best-effort; HEAD does not count', async () => {
  const pending = [];
  let countCalls = 0;
  const env = {
    ASSETS: { fetch: async () => new Response('{"version":"2.0.0"}', { status: 200 }) },
    CAST_OPS: {
      fetch: async (req) => {
        if (new URL(req.url).pathname === '/internal/update-check') countCalls++;
        return new Response(null, { status: 204 });
      },
    },
  };
  const headRes = await worker.fetch(new Request('https://castbay.weenas.com/latest.json', { method: 'HEAD' }), env, { waitUntil: (p) => pending.push(p) });
  assert.equal(headRes.status, 200);
  await Promise.all(pending);
  assert.equal(countCalls, 0);

  const getRes = await worker.fetch(new Request('https://castbay.weenas.com/latest.json', { headers: { 'User-Agent': 'CastBay/2.0.0' } }), env, { waitUntil: (p) => pending.push(p) });
  assert.equal(getRes.status, 200);
  await Promise.all(pending);
  assert.equal(countCalls, 1);

  const brokenEnv = {
    ASSETS: { fetch: async () => new Response('{"version":"2.0.0"}', { status: 200 }) },
    CAST_OPS: { fetch: async () => { throw new Error('ops down'); } },
  };
  const res2 = await worker.fetch(new Request('https://castbay.weenas.com/latest.json'), brokenEnv, { waitUntil: (p) => pending.push(p) });
  assert.equal(res2.status, 200);
});

test('Google verification file is served as text/html', async () => {
  const res = await worker.fetch(new Request('https://castbay.weenas.com/google4a41bd36656ece7a.html'), {}, { waitUntil() {} });
  assert.equal(res.status, 200);
  assert.match(await res.text(), /google-site-verification: google4a41bd36656ece7a\.html/);
});


test('new host serves pages; legacy page paths redirect while API and latest.json stay on the old hosts', async () => {
  const env = { ASSETS: { fetch: async () => new Response('page', { status: 200 }) } };
  const home = await worker.fetch(new Request('https://castbay.app/'), env, { waitUntil() {} });
  assert.equal(home.status, 200);

  for (const host of ['castbay.weenas.com', 'castbay.yingwan.net']) {
    const deep = await worker.fetch(new Request(`https://${host}/zh/guide?from=old`), env, { waitUntil() {} });
    assert.equal(deep.status, 301);
    assert.equal(deep.headers.get('Location'), 'https://castbay.app/zh/guide?from=old');

    const latest = await worker.fetch(new Request(`https://${host}/latest.json`), env, { waitUntil() {} });
    assert.equal(latest.status, 200);
    assert.equal(latest.headers.get('Location'), null);

    const stats = await worker.fetch(new Request(`https://${host}/api/stats`, { method: 'POST', body: '{}' }), {}, { waitUntil() {} });
    assert.equal(stats.status, 503);
    assert.equal(stats.headers.get('Location'), null);
  }
});

test('obsolete /stats page redirects permanently to /devices', async () => {
  const env = { ASSETS: { fetch: async () => new Response('ok', { status: 200 }) } };
  for (const path of ['/stats', '/stats/']) {
    const res = await worker.fetch(new Request(`https://castbay.app${path}`), env, { waitUntil() {} });
    assert.equal(res.status, 301);
    assert.equal(res.headers.get('Location'), 'https://castbay.app/devices');
  }
});
