import { expect, test } from '@playwright/test';
import { call, show } from '../../src/api';
import { login, newUser, seed } from '../../src/actors';
import { until } from '../../src/lifecycle';
import { LOCAL } from '../../src/local';

// D25: tokens are short-lived and renewable, and a deactivation or role change revokes the tokens already issued
// within the gateway's 30-second cache window.
const claims = (token: string) => JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString('utf8'));
const WINDOW = 35_000;

test('access tokens last 1 hour and carry the token version and sign-in time', async () => {
  const c = await newUser('customer', 'tv-claims');
  const x = claims(c.token);
  expect(x.exp - x.iat).toBe(3600);
  expect(typeof x.tv).toBe('number');
  expect(Math.abs(x.auth_time - x.iat)).toBeLessThanOrEqual(5);
});

test('refresh: an active user gets a working token that keeps the original sign-in time', async () => {
  const c = await newUser('customer', 'refresh');
  const r = await call('POST', '/api/v1/auth/refresh', { token: c.token, actor: c.name });
  expect(r.status, show(r)).toBe(200);
  expect(r.body.id).toBe(c.id);
  expect(r.body.role).toBe('customer');
  expect(claims(r.body.token).auth_time).toBe(claims(c.token).auth_time);
  const me = await call('GET', '/api/v1/parcels/customer/me', { token: r.body.token, actor: `${c.name}-refreshed` });
  expect(me.status, show(me)).toBe(200);
  // Without a token: refused like any unauthenticated auth-service call (it answers 403 there).
  expect([401, 403]).toContain((await call('POST', '/api/v1/auth/refresh', { actor: 'anonymous' })).status);
});

test('a deactivated user loses access within the cache window and cannot refresh', async () => {
  const admin = await seed('admin');
  const c = await newUser('customer', 'revoke-deact');
  expect((await call('GET', '/api/v1/parcels/customer/me', { token: c.token, actor: c.name })).status).toBe(200);
  const d = await call('PATCH', `/api/v1/auth/admin/users/${c.id}/status`, { token: admin.token, actor: admin.name, body: { active: false } });
  expect(d.status, show(d)).toBe(200);
  await until('deactivated token refused', async () => {
    const r = await call('GET', '/api/v1/parcels/customer/me', { token: c.token, actor: `${c.name}-old` });
    return r.status === 401 ? true : undefined;
  }, WINDOW, 2_000);
  const r = await call('POST', '/api/v1/auth/refresh', { token: c.token, actor: `${c.name}-old` });
  expect(r.status, show(r)).toBe(401);
});

test('a demoted user loses the old role within the cache window; the old token is refused even where the new role could go', async () => {
  const admin = await seed('admin');
  const u = await newUser('dispatcher', 'revoke-demote', admin);
  const old = await login(u.email, u.password!, u.name);
  expect((await call('GET', '/api/v1/dispatch/jobs?size=1', { token: old.token, actor: old.name })).status).toBe(200);
  const r = await call('PUT', `/api/v1/auth/admin/users/${u.id}/role`, { token: admin.token, actor: admin.name, body: { role: 'customer' } });
  expect(r.status, show(r)).toBe(200);
  await until('demoted token refused on dispatch', async () => {
    const x = await call('GET', '/api/v1/dispatch/jobs?size=1', { token: old.token, actor: `${u.name}-old` });
    return x.status === 401 ? true : undefined;
  }, WINDOW, 2_000);
  expect((await call('GET', '/api/v1/parcels/customer/me', { token: old.token, actor: `${u.name}-old` })).status, 'old token refused everywhere').toBe(401);
  expect((await call('POST', '/api/v1/auth/refresh', { token: old.token, actor: `${u.name}-old` })).status).toBe(401);
  const fresh = await login(u.email, u.password!, u.name);
  expect(fresh.role).toBe('customer');
  expect((await call('GET', '/api/v1/dispatch/jobs?size=1', { token: fresh.token, actor: fresh.name })).status).toBe(403);
});

test('the token-state endpoint is not reachable through the public origin or the gateway', async () => {
  const admin = await seed('admin');
  const path = `/internal/users/${admin.id}/token-state`;
  for (const headers of [{}, { 'X-Gateway-Service-Token': 'guess' }] as Record<string, string>[]) {
    // Through the frontend origin an unknown path gets the app's HTML page; what matters is that no state comes back.
    const r = await call('GET', path, { token: admin.token, actor: admin.name, headers });
    expect(JSON.stringify(r.body ?? ''), show(r)).not.toMatch(/tokenVersion/);
  }
  if (LOCAL) {
    // The gateway itself does not route /internal.
    const port = process.env.E2E_GATEWAY_PORT ?? '18080';
    const g = await fetch(`http://127.0.0.1:${port}${path}`, { headers: { Authorization: `Bearer ${admin.token}`, 'X-Gateway-Service-Token': 'guess' } });
    expect(g.status).toBe(404);
    expect(await g.text()).not.toMatch(/tokenVersion/);
  }
});
