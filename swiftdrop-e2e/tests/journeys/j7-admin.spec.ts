import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { login, newUser, seed } from '../../src/actors';
import { tag, tagEmail } from '../../src/env';
import { apiOrder, approvedMerchant, merchantOrder, onboardMerchant } from '../../src/fixtures';
import { Journey } from '../../src/journey';
import { until } from '../../src/lifecycle';

test.describe.configure({ mode: 'serial' });
const J = new Journey('j7-admin', 'Journey 7: admin');
test.afterAll(() => J.save());

test('journey 7: users, zones and pricing, merchant review, reports, audit', async () => {
  const admin = await seed('admin');
  const user = await newUser('customer', 'j7-user');
  let reactivated = user;

  await J.step('admin', 'list, search and open a user; read stats', 'user found; no password fields', async () => {
    const list = await call('GET', `/api/v1/auth/admin/users?size=200&search=${encodeURIComponent(user.email)}`, { token: admin.token, actor: admin.name });
    expect(list.status).toBe(200);
    const one = await call('GET', `/api/v1/auth/admin/users/${user.id}`, { token: admin.token, actor: admin.name });
    expect(one.status).toBe(200);
    expect(JSON.stringify([list.body, one.body])).not.toMatch(/password/i);
    const stats = data(await call('GET', '/api/v1/auth/admin/stats', { token: admin.token, actor: admin.name }));
    return { actual: `user ${one.body.email === user.email ? 'found' : '?'}; stats ${JSON.stringify(stats).slice(0, 120)}`, services: ['auth'] };
  });
  await J.step('admin', 'deactivate the user', 'login refused; existing token stops working', async () => {
    const r = await call('PATCH', `/api/v1/auth/admin/users/${user.id}/status`, { token: admin.token, actor: admin.name, body: { active: false } });
    expect(r.status, show(r)).toBe(200);
    const li = await call('POST', '/api/v1/auth/login', { body: { email: user.email, password: user.password } });
    expect([401, 403]).toContain(li.status);
    // D25: the gateway caches each account's state for 30 s, so the old token must stop working within 35 s.
    const t0 = Date.now();
    const old = await until('deactivated user\'s token refused', async () => {
      const r = await call('GET', '/api/v1/parcels/customer/me', { token: user.token, actor: `${user.name}-old-token` });
      return r.status === 401 ? r : undefined;
    }, 35_000, 2_000);
    const secs = Math.round((Date.now() - t0) / 1000);
    test.info().annotations.push({ type: 'D25', description: `deactivated user's existing token -> ${old.status} after ${secs}s` });
    return { actual: `login -> ${li.status}; existing token -> ${old.status} within ${secs}s`, services: ['auth', 'gateway', 'parcel'] };
  });
  await J.step('admin', 'reactivate the user', 'login works again', async () => {
    expect((await call('PATCH', `/api/v1/auth/admin/users/${user.id}/status`, { token: admin.token, actor: admin.name, body: { active: true } })).status).toBe(200);
    const again = await login(user.email, user.password!, user.name);
    reactivated = again;
    const before = await call('GET', '/api/v1/parcels/customer/me', { token: user.token, actor: `${user.name}-old-token` });
    expect(before.status, 'reactivation does not bring back tokens issued before the deactivation').toBe(401);
    const now = await call('GET', '/api/v1/parcels/customer/me', { token: again.token, actor: again.name });
    expect(now.status, 'a token from signing in after reactivation works at once').toBe(200);
    return { actual: `login OK as ${again.role}; pre-deactivation token still refused (${before.status})`, services: ['auth', 'gateway'] };
  });
  await J.step('admin', 'change the user role to dispatcher; try to grant admin', 'new token carries dispatcher; granting admin per policy', async () => {
    const r = await call('PUT', `/api/v1/auth/admin/users/${user.id}/role`, { token: admin.token, actor: admin.name, body: { role: 'dispatcher' } });
    expect(r.status, show(r)).toBe(200);
    const fresh = await login(user.email, user.password!, user.name);
    expect(fresh.role).toBe('dispatcher');
    expect((await call('GET', '/api/v1/dispatch/jobs?size=1', { token: fresh.token, actor: fresh.name })).status, 'new dispatcher token works').toBe(200);
    // D25: the token issued before the role change (as a customer) is refused within the cache window.
    const oldToken = await until('pre-change token refused', async () => {
      const x = await call('GET', '/api/v1/parcels/customer/me', { token: reactivated.token, actor: `${user.name}-old-token` });
      return x.status === 401 ? x : undefined;
    }, 35_000, 2_000);
    const toAdmin = await call('PUT', `/api/v1/auth/admin/users/${user.id}/role`, { token: admin.token, actor: admin.name, body: { role: 'admin' } });
    const self = await call('PUT', `/api/v1/auth/admin/users/${admin.id}/role`, { token: admin.token, actor: admin.name, body: { role: 'customer' } });
    await call('PUT', `/api/v1/auth/admin/users/${user.id}/role`, { token: admin.token, actor: admin.name, body: { role: 'customer' } });
    return { actual: `new token role ${fresh.role}; pre-change customer token -> ${oldToken.status}; grant admin -> ${toAdmin.status}; admin demotes self -> ${self.status}`, services: ['auth', 'gateway'] };
  });

  const code = `ZE2E${Date.now().toString().slice(-8)}`;
  let zoneA = 0, zoneB = 0;
  await J.step('admin', 'create two zones and a rate between them', 'zones listed publicly; estimate uses the rate', async () => {
    const mk = async (s: string) => data(await call('POST', '/api/v1/zones/admin', { token: admin.token, actor: admin.name, body: { name: tag(`zone-${s}`), code: `${code}${s}`, isActive: true } })).id as number;
    zoneA = await mk('A'); zoneB = await mk('B');
    const rate = await call('PUT', '/api/v1/zones/admin/rates', { token: admin.token, actor: admin.name, body: { fromZoneId: zoneA, toZoneId: zoneB, baseFee: 400, perKgFee: 50, expressMultiplier: 1.5, estimatedDeliveryDays: 2 } });
    expect(rate.status, show(rate)).toBe(200);
    const est = await call('POST', '/api/v1/pricing/estimate', { body: { fromZoneCode: `${code}A`, toZoneCode: `${code}B`, weightKg: 2 } });
    expect(est.status, show(est)).toBe(200);
    expect(Number(est.body.totalEstimatedFee)).toBe(500);
    const pub = JSON.stringify((await call('GET', '/api/v1/zones')).body);
    return { actual: `zones ${zoneA}, ${zoneB}; estimate 2 kg = ${est.body.totalEstimatedFee}; public list has them: ${pub.includes(`${code}A`)}`, services: ['pricing'] };
  });
  await J.step('admin', 'raise the rate', 'the next estimate uses the new price', async () => {
    expect((await call('PUT', '/api/v1/zones/admin/rates', { token: admin.token, actor: admin.name, body: { fromZoneId: zoneA, toZoneId: zoneB, baseFee: 600, perKgFee: 100, expressMultiplier: 1.5, estimatedDeliveryDays: 2 } })).status).toBe(200);
    const est = await call('POST', '/api/v1/pricing/estimate', { body: { fromZoneCode: `${code}A`, toZoneCode: `${code}B`, weightKg: 2 } });
    expect(Number(est.body.totalEstimatedFee)).toBe(800);
    return { actual: `estimate 2 kg = ${est.body.totalEstimatedFee}`, services: ['pricing'] };
  });
  await J.step('admin', 'deactivate both zones (clean-up)', 'hidden from the public list; estimates refused', async () => {
    for (const [id, s] of [[zoneA, 'A'], [zoneB, 'B']] as const)
      expect((await call('PUT', `/api/v1/zones/admin/${id}`, { token: admin.token, actor: admin.name, body: { name: tag(`zone-${s}`), code: `${code}${s}`, isActive: false } })).status).toBe(200);
    const pub = JSON.stringify((await call('GET', '/api/v1/zones')).body);
    const est = await call('POST', '/api/v1/pricing/estimate', { body: { fromZoneCode: `${code}A`, toZoneCode: `${code}B`, weightKg: 2 } });
    return { actual: `public list has them: ${pub.includes(`${code}A`)}; estimate on inactive zones -> ${est.status}`, services: ['pricing'], defect: est.status === 200 ? 'D26' : undefined };
  });

  await J.step('admin', 'review queue: reject one applicant', 'rejected with a reason; cannot create orders', async () => {
    const m = await newUser('merchant', 'j7-reject');
    const id = (await onboardMerchant(m, 'j7-reject')).id;
    const r = await call('POST', `/api/v1/merchants/admin/${id}/reject`, { token: admin.token, actor: admin.name, body: { rejectionReason: 'e2e: documents unreadable' } });
    expect(r.status, show(r)).toBeLessThan(300);
    const me = data(await call('GET', '/api/v1/merchants/onboarding/me', { token: m.token, actor: m.name }));
    return { actual: `status ${me.status ?? me.onboardingStatus}; reason visible to merchant: ${JSON.stringify(me).includes('unreadable')}`, services: ['merchant'] };
  });
  await J.step('admin', 'suspend an approved merchant', 'its API key and dashboard stop working for orders', async () => {
    const m = await approvedMerchant('j7-suspend', admin);
    await apiOrder(m.apiKey, 'j7-before');
    const r = await call('POST', `/api/v1/merchants/admin/${m.merchantId}/suspend?reason=e2e`, { token: admin.token, actor: admin.name });
    expect(r.status, show(r)).toBe(200);
    const byKey = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': m.apiKey }, actor: 'suspended-key', body: merchantOrder('j7-after') });
    expect([401, 403]).toContain(byKey.status);
    const audit = data(await call('GET', `/api/v1/merchants/admin/${m.merchantId}/audit-logs`, { token: admin.token, actor: admin.name }));
    const actions = ((audit.content ?? audit) as any[]).map((x) => x.action ?? x.eventType ?? x.type);
    return { actual: `order with key after suspension -> ${byKey.status}; audit: ${actions.join(', ')}`, services: ['merchant'] };
  });
  await J.step('admin', 'read every report', 'all 200, consistent totals', async () => {
    const out: string[] = [];
    for (const r of ['dashboard-kpis', 'parcel-volume', 'status-distribution', 'delivery-performance', 'courier-performance', 'merchant-volume']) {
      const x = await call('GET', `/api/v1/reports/${r}`, { token: admin.token, actor: admin.name }); expect(x.status, r).toBe(200); out.push(`${r}=${x.status}`);
    }
    const k = data(await call('GET', '/api/v1/reports/dashboard-kpis', { token: admin.token, actor: admin.name }));
    const s = data(await call('GET', '/api/v1/parcels/admin/summary', { token: admin.token, actor: admin.name }));
    return { actual: `${out.join(' ')}; kpi total ${k.totalParcels} vs parcel summary ${JSON.stringify(s).slice(0, 100)}`, services: ['reporting', 'parcel', 'dispatch', 'courier', 'auth', 'merchant'] };
  });
});
