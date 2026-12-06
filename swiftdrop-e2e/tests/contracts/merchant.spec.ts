import { expect, test } from '@playwright/test';
import { webhookPrivateTargetsAllowed } from '../../src/local';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { merchantOrder, onboardMerchant } from '../../src/fixtures';
import { tag, tagEmail } from '../../src/env';

test.describe.configure({ mode: 'serial' });

let admin: Actor, m1: Actor, m2: Actor, customer: Actor;
let m1Id: string, m2Id: string, apiKey: string, credentialId: string, orderId: string;

test.beforeAll(async () => {
  admin = await seed('admin');
  customer = await seed('customer');
  m1 = await newUser('merchant', 'm1');
  m2 = await newUser('merchant', 'm2');
});

test('merchant onboarding: register, profile, address, bank, document, submit', async () => {
  const o = await onboardMerchant(m1, 'm1');
  m1Id = o.id;
  expect(o.submit.status).toMatch(/SUBMITTED|UNDER_REVIEW/);
  const me = await call('GET', '/api/v1/merchants/onboarding/me', { token: m1.token, actor: m1.name });
  expect(me.status).toBe(200);
  expect(data(me).id).toBe(m1Id);
  // Profile save persists the submitted form.
  expect(data(me).tradeName).toContain('trade-m1');
  m2Id = (await onboardMerchant(m2, 'm2')).id; // stays unapproved
});

test('D8: profile save with a pickup address before any address exists is a clear 400, not a 500', async () => {
  const m3 = await newUser('merchant', 'm3');
  const reg = await call('POST', '/api/v1/merchants/onboarding/register', { token: m3.token, actor: m3.name, body: {
    businessName: 'e2e-d8', registrationNumber: `PV-D8-${Date.now()}`, businessType: 'RETAIL',
    contactName: 'e2e d8', contactPhone: '0771234567', contactEmail: 'e2e-d8@e2e.swiftdrop.test' } });
  const r = await call('PUT', `/api/v1/merchants/onboarding/${data(reg).id}/profile`, { token: m3.token, actor: m3.name,
    body: { businessName: 'e2e-d8', businessType: 'RETAIL', pickupStreet: '1 Main St', pickupCity: 'Colombo', pickupDistrict: 'Colombo' } });
  expect(r.status, show(r)).toBe(400);
  expect(String(r.body?.message)).toMatch(/map location/i);
  const addrs = await call('GET', `/api/v1/merchants/onboarding/${data(reg).id}/addresses`, { token: m3.token, actor: m3.name });
  expect(addrs.status === 404 || (data(addrs) ?? []).length === 0, `no address stored: ${show(addrs)}`).toBe(true);
});

test('unapproved merchant cannot create orders, by JWT or by API key', async () => {
  // D9: an unapproved (submitted) merchant cannot mint an API key; the refusal says why and nothing is stored.
  const key = await call('POST', `/api/v1/merchants/${m2Id}/credentials`, { token: m2.token, actor: m2.name, body: { label: 'e2e' } });
  test.info().annotations.push({ type: 'D9', description: `unapproved merchant key generation -> ${key.status}` });
  expect(key.status, show(key)).toBe(403);
  expect(String(key.body?.message)).toMatch(/approved/i);
  const keys = await call('GET', `/api/v1/merchants/${m2Id}/credentials`, { token: m2.token, actor: m2.name });
  expect((data(keys) ?? []).length, show(keys)).toBe(0);
  const raw = data(key)?.rawApiKey;
  // ...but neither the key nor the JWT can create orders until the merchant is approved.
  const byJwt = await call('POST', '/api/v1/merchants/orders', { token: m2.token, actor: m2.name, body: merchantOrder('m2-unapproved') });
  expect([401, 403], show(byJwt)).toContain(byJwt.status);
  if (raw) {
    const byKey = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': raw }, actor: 'm2-apikey', body: merchantOrder('m2-key') });
    expect([401, 403], show(byKey)).toContain(byKey.status);
  }
});

test('D38: the admin merchant list is searched on the server across every application, newest first', async () => {
  const get = (q: string) => call('GET', `/api/v1/merchants/admin?${q}`, { token: admin.token, actor: admin.name });
  const biz = tag('biz-m2');
  const byName = await get(`status=SUBMITTED&q=${encodeURIComponent(biz.toUpperCase())}&size=5`);
  expect(byName.status, show(byName)).toBe(200);
  expect(data(byName).content.map((m: any) => m.id), 'found by business name, case ignored').toEqual([m2Id]);
  const reg = data(byName).content[0].registrationNumber;
  expect(data(await get(`q=${encodeURIComponent(reg)}`)).content.map((m: any) => m.id), 'found by registration number').toEqual([m2Id]);
  expect(data(await get(`q=${encodeURIComponent(tagEmail('biz-m2'))}`)).content.map((m: any) => m.id), 'found by contact email').toEqual([m2Id]);
  expect(data(await get(`status=APPROVED&q=${encodeURIComponent(biz)}`)).totalElements, 'status filter still applies').toBe(0);
  expect(data(await get('q=%25')).totalElements, 'a % is matched literally').toBe(0);
  const page = data(await get('size=20')).content.map((m: any) => Date.parse(m.createdAt));
  expect(page, 'newest first').toEqual([...page].sort((a, b) => b - a));
});

test('admin approval requires ADMIN; admin approves merchant 1', async () => {
  const byMerchant = await call('POST', `/api/v1/merchants/admin/${m1Id}/approve`, { token: m1.token, actor: m1.name, body: { pricingTier: 'STANDARD' } });
  expect(byMerchant.status).toBe(403);
  const r = await call('POST', `/api/v1/merchants/admin/${m1Id}/approve`, { token: admin.token, actor: admin.name, body: { pricingTier: 'STANDARD' } });
  expect(r.status, show(r)).toBe(200);
  expect(data(r).status).toMatch(/APPROVED|ACTIVE/);
});

test('approved merchant gets an API key once; it is stored hashed', async () => {
  const r = await call('POST', `/api/v1/merchants/${m1Id}/credentials`, { token: m1.token, actor: m1.name, body: { label: 'e2e key' } });
  expect(r.status, show(r)).toBe(201);
  const d = data(r);
  apiKey = d.rawApiKey;
  credentialId = d.id ?? d.credentialId;
  expect(apiKey, `key field in ${Object.keys(d)}`).toMatch(/^sk_live_/);
  const list = await call('GET', `/api/v1/merchants/${m1Id}/credentials`, { token: m1.token, actor: m1.name });
  expect(list.status).toBe(200);
  expect(show(list)).not.toContain(apiKey); // shown once, never listed again
});

test('order with the API key, idempotent retry returns the same order', async () => {
  const body = merchantOrder('m1-a');
  const headers = { 'X-API-Key': apiKey, 'Idempotency-Key': `idem-${body.merchantOrderRef}` };
  const first = await call('POST', '/api/v1/merchants/orders', { headers, body, actor: 'm1-apikey' });
  expect(first.status, show(first)).toBe(201);
  orderId = first.body.id ?? first.body.orderId;
  expect(first.body.trackingNumber).toMatch(/^SWF-/);
  const retry = await call('POST', '/api/v1/merchants/orders', { headers, body, actor: 'm1-apikey' });
  expect([200, 201]).toContain(retry.status);
  expect(retry.body.id ?? retry.body.orderId).toBe(orderId);
  expect(retry.body.trackingNumber).toBe(first.body.trackingNumber);
});

test('a merchant order without a recipient email is refused with a clear 400; nothing is booked', async () => {
  const body: Record<string, unknown> = { ...merchantOrder('no-email'), recipientEmail: undefined };
  const r = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey', body });
  expect(r.status, show(r)).toBe(400);
  expect(String(r.body?.message)).toMatch(/recipientEmail \(or recipient\.email\) is required/);
  const one = await call('GET', `/api/v1/merchants/orders/${body.merchantOrderRef}`, { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey' });
  expect(one.status, `no order stored: ${show(one)}`).toBe(404);
});

test('D36: an order missing its recipient or pickup is refused, naming every missing field; nothing is invented or booked', async () => {
  const body: Record<string, unknown> = { ...merchantOrder('d36'), recipientName: undefined, recipientPhone: undefined, pickupAddress: undefined };
  const r = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey', body });
  expect(r.status, show(r)).toBe(400);
  expect(String(r.body?.message)).toBe('Missing required order details: recipient.name (or recipientName), '
    + 'recipient.phone (or recipientPhone), pickupAddress (street, city and district)');
  const one = await call('GET', `/api/v1/merchants/orders/${body.merchantOrderRef}`, { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey' });
  expect(one.status, `no order stored: ${show(one)}`).toBe(404);
});

test('D20: a text-only address or an unknown district is refused with a clear 400, never priced as Colombo', async () => {
  const text: Record<string, unknown> = { ...merchantOrder('d20-text'), deliveryAddress: undefined, deliveryAddressText: '12 Temple Rd, Kandy' };
  const r1 = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey', body: text });
  expect(r1.status, show(r1)).toBe(400);
  expect(String(r1.body?.message)).toContain('deliveryAddress (street, city and district; a text-only address cannot be priced or dispatched)');
  const unknown = { ...merchantOrder('d20-district'), deliveryAddress: { street: '1 Main St', city: 'Springfield', district: 'Springfield' } };
  const r2 = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey', body: unknown });
  expect(r2.status, show(r2)).toBe(400);
  expect(String(r2.body?.message)).toMatch(/^deliveryAddress\.district 'Springfield' is not a Sri Lankan district/);
  for (const ref of [text.merchantOrderRef, unknown.merchantOrderRef]) {
    const one = await call('GET', `/api/v1/merchants/orders/${ref}`, { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey' });
    expect(one.status, `no order stored: ${show(one)}`).toBe(404);
  }
});

test('orders: missing or wrong API key is refused', async () => {
  const none = await call('POST', '/api/v1/merchants/orders', { body: merchantOrder('anon') });
  expect(none.status).toBe(401);
  const bad = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': 'sk_live_not_a_real_key' }, body: merchantOrder('bad') });
  expect(bad.status).toBe(401);
  const invalid = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, body: { recipientName: 'x' }, actor: 'm1-apikey' });
  expect(invalid.status).toBe(400);
});

test('merchant dashboard lists the order (JWT) and reads it by id (key)', async () => {
  const list = await call('GET', '/api/v1/merchants/orders?size=50', { token: m1.token, actor: m1.name });
  expect(list.status).toBe(200);
  expect(show(list)).toContain(orderId);
  const one = await call('GET', `/api/v1/merchants/orders/${orderId}`, { headers: { 'X-API-Key': apiKey }, actor: 'm1-apikey' });
  expect(one.status).toBe(200);
});

test('merchant 2 cannot see or act on merchant 1 resources', async () => {
  const checks: [string, string, unknown?][] = [
    ['GET', `/api/v1/merchants/${m1Id}/credentials`],
    ['POST', `/api/v1/merchants/${m1Id}/credentials`, { label: 'steal' }],
    ['GET', `/api/v1/merchants/${m1Id}/webhooks`],
    ['POST', `/api/v1/merchants/${m1Id}/webhooks`, { url: 'https://example.com/steal' }],
    ['GET', `/api/v1/merchants/${m1Id}/webhooks/deliveries`],
    ['GET', `/api/v1/merchants/onboarding/${m1Id}`],
    ['PUT', `/api/v1/merchants/onboarding/${m1Id}/profile`, { businessName: 'hijack' }],
    ['GET', `/api/v1/merchants/orders/${orderId}`],
  ];
  for (const [method, path, body] of checks) {
    const r = await call(method, path, { token: m2.token, body, actor: m2.name });
    expect([403, 404], `${method} ${path} as other merchant -> ${r.status}`).toContain(r.status);
  }
  const list = await call('GET', '/api/v1/merchants/orders?size=50', { token: m2.token, actor: m2.name });
  expect(show(list)).not.toContain(orderId);
});

test('customer cannot use merchant credential or webhook endpoints', async () => {
  for (const path of [`/api/v1/merchants/${m1Id}/credentials`, `/api/v1/merchants/${m1Id}/webhooks`, '/api/v1/merchants/admin']) {
    const r = await call('GET', path, { token: customer.token, actor: customer.name });
    expect(r.status, path).toBe(403);
  }
});

test('webhook registration: public https accepted, localhost and private IPs refused (SSRF)', async () => {
  test.skip(webhookPrivateTargetsAllowed(), 'stack runs with the test-only MERCHANT_WEBHOOK_ALLOW_LOCALHOST=true (compose.e2e.yml); SSRF rules are covered by WebhookSecurityValidatorTest and by this test on stacks without the override');
  const ok = await call('POST', `/api/v1/merchants/${m1Id}/webhooks`, { token: m1.token, actor: m1.name,
    body: { url: 'https://example.com/e2e-hook', description: 'e2e', subscribedEvents: ['parcel.delivered'] } });
  expect(ok.status, show(ok)).toBe(201);
  expect(JSON.stringify(data(ok))).toMatch(/secret/i); // signing secret shown at creation
  for (const url of ['http://localhost:9999/hook', 'http://127.0.0.1/hook', 'http://10.0.0.5/hook', 'http://169.254.169.254/latest/meta-data', 'http://192.168.1.1/hook']) {
    const r = await call('POST', `/api/v1/merchants/${m1Id}/webhooks`, { token: m1.token, actor: m1.name, body: { url } });
    expect(r.status, `${url} -> ${r.status}`).toBe(400);
  }
  const list = await call('GET', `/api/v1/merchants/${m1Id}/webhooks`, { token: m1.token, actor: m1.name });
  expect(list.status).toBe(200);
  expect(show(list)).toContain('e2e-hook');
});

test('API key rotation: revoked key stops working', async () => {
  const r = await call('DELETE', `/api/v1/merchants/${m1Id}/credentials/${credentialId}`, { token: m1.token, actor: m1.name });
  expect(r.status).toBeLessThan(300);
  const after = await call('GET', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey }, actor: 'm1-revoked-key' });
  expect(after.status).toBe(401);
});
