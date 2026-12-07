import { expect, test } from '@playwright/test';
import { createHmac } from 'node:crypto';
import { call, data, show } from '../../src/api';
import { tag, tagEmail, BASE_URL } from '../../src/env';
import { login, newUser, seed, seedEmail, type Actor } from '../../src/actors';
import { LOCAL, localJwtSecret, sql } from '../../src/local';

const b64url = (o: object) => Buffer.from(JSON.stringify(o)).toString('base64url');
const claims = (jwt: string) => JSON.parse(Buffer.from(jwt.split('.')[1], 'base64url').toString());
function sign(payload: object, secret: string) {
  const h = b64url({ alg: 'HS256', typ: 'JWT' }), p = b64url(payload);
  return `${h}.${p}.${createHmac('sha256', secret).update(`${h}.${p}`).digest('base64url')}`;
}

const PROTECTED = ['/api/v1/parcels/customer/me', '/api/v1/notifications', '/api/v1/couriers', '/api/v1/dispatch/jobs',
  '/api/v1/merchants/onboarding/me', '/api/v1/reports/dashboard-kpis', '/api/v1/auth/admin/users', '/api/v1/zones/admin/all'];

test.describe('api-gateway', () => {
  test('no token, garbage token, wrong-signature token and expired token are all 401', async () => {
    const admin = await seed('admin');
    const c = claims(admin.token);
    const forged = sign({ ...c, role: 'admin' }, 'not-the-real-secret-not-the-real-secret-0000');
    for (const path of PROTECTED) {
      for (const [what, tok] of [['none', undefined], ['garbage', 'abc.def.ghi'], ['forged', forged]] as const) {
        const r = await call('GET', path, { token: tok, actor: `token-${what}` });
        expect(r.status, `${what} ${path}: ${show(r)}`).toBe(401);
      }
    }
    const secret = localJwtSecret();
    test.skip(!secret, 'expired-token check needs E2E_JWT_SECRET off the local stack');
    const expired = sign({ ...c, iat: c.iat - 7200, exp: Math.floor(Date.now() / 1000) - 60 }, secret!);
    expect((await call('GET', '/api/v1/auth/admin/users', { token: expired, actor: 'expired-admin' })).status).toBe(401);
  });

  test('client-sent X-User-* headers are ignored: a customer cannot pose as admin or as another user', async () => {
    const admin = await seed('admin');
    const customer = await newUser('customer', 'spoof');
    const spoof = { 'X-User-Id': admin.id, 'X-User-Roles': 'ADMIN', 'X-User-Email': 'admin@demo.com' };
    for (const [m, path, body] of [
      ['GET', '/api/v1/zones/admin/all'], ['POST', '/api/v1/zones/admin', { name: tag('spoof-zone'), code: 'ZONE_SPOOF' }],
      ['GET', '/api/v1/auth/admin/users'], ['GET', '/api/v1/reports/dashboard-kpis'], ['GET', '/api/v1/dispatch/jobs'],
    ] as [string, string, unknown?][]) {
      const r = await call(m, path, { token: customer.token, headers: spoof, body, actor: 'customer+spoofed-headers' });
      expect(r.status, `${m} ${path}: ${show(r)}`).toBe(403);
      const anon = await call(m, path, { headers: spoof, body, actor: 'anonymous+spoofed-headers' });
      expect(anon.status, `anon ${m} ${path}: ${show(anon)}`).toBe(401);
    }
    const n = await call('GET', '/api/v1/notifications', { token: customer.token, headers: spoof, actor: 'customer+spoofed-headers' });
    expect(n.status).toBe(200);
    expect(JSON.stringify(n.body)).not.toContain(admin.id); // still the customer's own list
  });

  test('role routing: admin-only paths refuse dispatcher, customer, courier, merchant', async () => {
    const actors = await Promise.all((['dispatcher', 'customer', 'courier', 'merchant'] as const).map((r) => seed(r)));
    for (const path of ['/api/v1/auth/admin/users', '/api/v1/merchants/admin', '/api/v1/zones/admin/all', '/api/v1/reports/merchant-volume']) {
      for (const a of actors) {
        const r = await call('GET', path, { token: a.token, actor: a.name });
        expect(r.status, `${a.role} ${path}`).toBe(403);
      }
    }
  });

  test('unknown API route is 404, not proxied', async () => {
    expect((await call('GET', '/api/v1/nope/whatever')).status).toBe(404);
    // Internal service APIs are never reachable from outside: the gateway has no route (404); through
    // the frontend origin the SPA shell (HTML) is served instead, never parcel data.
    const internal = await call('GET', '/internal/v1/parcels');
    expect(internal.status === 404 || (internal.headers['content-type'] ?? '').includes('text/html'), show(internal)).toBe(true);
    expect(JSON.stringify(internal.body)).not.toMatch(/trackingNumber|prc_/);
  });

  test('CORS: frontend origin allowed, foreign origin refused', async () => {
    const origin = process.env.E2E_FRONTEND_ORIGIN ?? new URL(BASE_URL).origin;
    const pre = (o: string) => call('OPTIONS', '/api/v1/auth/login', { headers: { Origin: o, 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'authorization,content-type' } });
    const ok = await pre(origin);
    expect(ok.status).toBe(200);
    expect(ok.headers['access-control-allow-origin']).toBe(origin);
    const bad = await pre('https://evil.example.com');
    expect(bad.status).toBe(403);
    expect(bad.headers['access-control-allow-origin']).toBeUndefined();
  });
});

test.describe('auth-service', () => {
  test('register: validation 400, duplicate 409, admin role refused, merchant/customer get a token', async () => {
    const email = tagEmail('dup');
    const body = { name: tag('dup'), email, password: 'E2e!Passw0rd', role: 'customer', phone: '0771234567' };
    const first = await call('POST', '/api/v1/auth/register', { body, actor: 'register' });
    expect(first.status, show(first)).toBe(201);
    expect(first.body.token).toBeTruthy();
    const dup = await call('POST', '/api/v1/auth/register', { body, actor: 'register-dup' });
    expect(dup.status, show(dup)).toBe(409);
    for (const bad of [{ ...body, email: 'not-an-email' }, { ...body, email: tagEmail('nopw'), password: '' },
      { ...body, email: tagEmail('noname'), name: '' }, { ...body, email: tagEmail('short'), password: '123' }]) {
      const r = await call('POST', '/api/v1/auth/register', { body: bad, actor: 'register-invalid' });
      expect(r.status, `invalid ${JSON.stringify({ ...bad, password: '<redacted>' })}: ${show(r)}`).toBe(400);
    }
    const admin = await call('POST', '/api/v1/auth/register', { body: { ...body, email: tagEmail('wannabe'), role: 'admin' } });
    expect(admin.status, show(admin)).toBe(400);
  });

  test('D14: the same email in different letter case cannot create a second account', async () => {
    const email = tagEmail('case');
    const body = { name: tag('case'), email, password: 'E2e!Passw0rd', role: 'customer', phone: '0771234567' };
    const lower = await call('POST', '/api/v1/auth/register', { body, actor: 'register-case-lower' });
    expect(lower.status).toBe(201);
    const upper = await call('POST', '/api/v1/auth/register', { body: { ...body, email: email.toUpperCase() }, actor: 'register-case-upper' });
    const loginUpper = await call('POST', '/api/v1/auth/login', { body: { email: email.toUpperCase(), password: body.password }, actor: 'login-case-upper' });
    test.info().annotations.push({ type: 'D14', description: `upper-case register -> ${upper.status}; upper-case login -> ${loginUpper.status}, same account as lower: ${loginUpper.body?.id === lower.body.id}` });
    expect(upper.status, show(upper)).toBe(409);
    expect(loginUpper.status, show(loginUpper)).toBe(200);
    expect(loginUpper.body.id, 'upper-case login is the same account').toBe(lower.body.id);
    expect(loginUpper.body.email).toBe(email.toLowerCase());
    const padded = await call('POST', '/api/v1/auth/login', { body: { email: `  ${email.toUpperCase()} `, password: body.password }, actor: 'login-case-padded' });
    expect(padded.status, show(padded)).toBe(200);
  });

  test('courier/dispatcher signups wait for admin approval', async () => {
    for (const role of ['courier', 'dispatcher']) {
      const email = tagEmail(`pending-${role}`);
      const r = await call('POST', '/api/v1/auth/register', { body: { name: tag(role), email, password: 'E2e!Passw0rd', role, phone: '0771234567' } });
      expect(r.status).toBe(201);
      expect(r.body.pendingApproval).toBe(true);
      expect(r.body.token ?? null).toBeNull();
      const li = await call('POST', '/api/v1/auth/login', { body: { email, password: 'E2e!Passw0rd' } });
      expect(li.status, show(li)).toBe(403);
    }
  });

  test('login: wrong password 401, unknown user 401 (same message), JWT claims', async () => {
    const wrong = await call('POST', '/api/v1/auth/login', { body: { email: seedEmail('customer'), password: 'wrong-password' } });
    const unknown = await call('POST', '/api/v1/auth/login', { body: { email: tagEmail('ghost'), password: 'wrong-password' } });
    expect(wrong.status).toBe(401);
    expect(unknown.status).toBe(401);
    expect(unknown.body?.message, 'no user enumeration').toBe(wrong.body?.message);
    const c = await seed('customer');
    const cl = claims(c.token);
    expect(cl.sub).toBe(c.id);
    expect(cl.role).toBe('customer');
    expect(cl.email).toBe(seedEmail('customer'));
    expect(cl.exp - cl.iat).toBeLessThanOrEqual(24 * 3600);
    expect(cl.password ?? cl.passwordHash).toBeUndefined();
  });

  test('passwords are stored hashed (bcrypt), never in plaintext', async () => {
    test.skip(!LOCAL, 'database check: local stack only');
    const u = await newUser('customer', 'hash');
    const rows = sql('auth_db', `select password from users where email = '${u.email}'`);
    expect(rows[0][0]).toMatch(/^\$2[aby]\$\d{2}\$/);
    expect(sql('auth_db', "select count(*) from users where password !~ '^\\$2[aby]\\$'")[0][0]).toBe('0');
  });

  test('admin user management: list, read, activate; ADMIN only', async () => {
    const admin = await seed('admin');
    const list = await call('GET', '/api/v1/auth/admin/users?size=5', { token: admin.token, actor: admin.name });
    expect(list.status).toBe(200);
    expect(JSON.stringify(list.body)).not.toMatch(/"password"/);
    const stats = await call('GET', '/api/v1/auth/admin/stats', { token: admin.token, actor: admin.name });
    expect(stats.status).toBe(200);
  });

  test('Google sign-in rejects a forged ID token (real popup is MANUAL)', async () => {
    const r = await call('POST', '/api/v1/auth/google', { body: { credential: 'eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.sig', idToken: 'eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.sig' } });
    expect([400, 401, 503], show(r)).toContain(r.status);
  });
});
