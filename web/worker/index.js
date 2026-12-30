// Thin showcase Worker for castbay.weenas.com.
// Serves static assets (dist/), counts /latest.json update checks best-effort via CAST_OPS,
// and forwards /api/stats, /api/stats/delete, and /api/reports to cast-ops.

const GOOGLE_VERIFICATION_PATH = '/google4a41bd36656ece7a.html';
const GOOGLE_VERIFICATION = 'google-site-verification: google4a41bd36656ece7a.html';
const LEGACY_HOSTS = new Set(['castbay.weenas.com', 'castbay.yingwan.net']);
const OPS_PATHS = new Set(['/api/stats', '/api/stats/devices', '/api/stats/delete', '/api/reports']);

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (LEGACY_HOSTS.has(url.hostname) && url.pathname !== '/latest.json' && !url.pathname.startsWith('/api/') && !url.pathname.startsWith('/internal/') && url.pathname !== GOOGLE_VERIFICATION_PATH) {
      url.hostname = 'castbay.app';
      return Response.redirect(url.toString(), 301);
    }
    if (url.hostname === 'www.castbay.app') {
      url.hostname = 'castbay.app';
      return Response.redirect(url.toString(), 301);
    }
    if (url.hostname === 'castbay.app' && (url.pathname === '/stats' || url.pathname === '/stats/')) {
      return Response.redirect('https://castbay.app/devices', 301);
    }
    if (url.pathname === '/latest.json' && (request.method === 'GET' || request.method === 'HEAD')) {
      if (request.method === 'GET' && env.CAST_OPS) {
        const checkReq = new Request('https://cast-ops.internal/internal/update-check', {
          method: 'POST',
          headers: { 'User-Agent': request.headers.get('User-Agent') ?? '' },
        });
        ctx?.waitUntil?.(env.CAST_OPS.fetch(checkReq).catch(() => {}));
      }
      return env.ASSETS.fetch(request);
    }
    if (url.pathname === GOOGLE_VERIFICATION_PATH && (request.method === 'GET' || request.method === 'HEAD')) {
      return new Response(request.method === 'HEAD' ? null : GOOGLE_VERIFICATION, {
        headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'public, max-age=3600' },
      });
    }
    if (OPS_PATHS.has(url.pathname)) {
      if (!env.CAST_OPS) {
        return new Response(JSON.stringify({ error: 'ops_not_configured' }), {
          status: 503,
          headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' },
        });
      }
      const headers = new Headers(request.headers);
      headers.delete('X-CastBay-Client-IP');
      const forwarded = new Request(request.url, {
        method: request.method,
        headers,
        body: request.method === 'GET' || request.method === 'HEAD' ? undefined : request.body,
        duplex: 'half',
      });
      return env.CAST_OPS.fetch(forwarded);
    }
    if (url.hostname === 'castbay.app' || url.hostname === 'www.castbay.app') {
      return env.ASSETS.fetch(request);
    }
    return new Response(JSON.stringify({ error: 'not found' }), {
      status: 404,
      headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' },
    });
  },
};
