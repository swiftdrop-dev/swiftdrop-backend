import { createHmac, timingSafeEqual } from 'node:crypto';
import { createServer, type Server } from 'node:http';

export type Hook = { at: number; headers: Record<string, string>; raw: string; body: any; answered: number };

/**
 * Merchant webhook receiver for the harness. Runs on the host; containers reach it through host.docker.internal
 * (allowed only by compose.e2e.yml). `respond` decides the HTTP status returned to merchant-service.
 */
export async function startReceiver(port: number, opts: { keepAliveMs?: number } = {}) {
  const hooks: Hook[] = [];
  const state = { respond: 200 };
  const server: Server = createServer((req, res) => {
    const chunks: Buffer[] = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      let body: any = raw;
      try { body = JSON.parse(raw); } catch { /* keep raw */ }
      hooks.push({ at: Date.now(), headers: req.headers as Record<string, string>, raw, body, answered: state.respond });
      res.writeHead(state.respond, { 'content-type': 'application/json' }).end('{}');
    });
  });
  // Node closes idle keep-alive sockets after 5 s by default. Journeys use a long timeout so they measure the
  // delivery flow; the D23 test keeps the default to reproduce merchant-service reusing a closed connection.
  server.keepAliveTimeout = opts.keepAliveMs ?? 5_000;
  server.headersTimeout = Math.max(server.keepAliveTimeout + 1_000, 60_000);
  await new Promise<void>((resolve) => server.listen(port, '0.0.0.0', resolve));
  return {
    url: `http://host.docker.internal:${port}/hooks`,
    hooks, state,
    close: () => new Promise<void>((r) => server.close(() => r())),
  };
}

/** Checks `X-SwiftDrop-Signature: t=<ts>,v1=<hex HMAC-SHA256(secret, "<ts>.<raw body>")>` and a 5-minute window. */
export function signatureValid(h: Hook, secret: string, toleranceS = 300) {
  const header = h.headers['x-swiftdrop-signature'] ?? '';
  const parts = Object.fromEntries(header.split(',').map((p) => p.split('=') as [string, string]));
  if (!parts.t || !parts.v1) return false;
  if (Math.abs(Date.now() / 1000 - Number(parts.t)) > toleranceS) return false;
  if (h.headers['x-swiftdrop-timestamp'] && h.headers['x-swiftdrop-timestamp'] !== parts.t) return false;
  const want = createHmac('sha256', secret).update(`${parts.t}.${h.raw}`).digest();
  const got = Buffer.from(parts.v1, 'hex');
  return got.length === want.length && timingSafeEqual(got, want);
}
