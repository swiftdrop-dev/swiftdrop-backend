import { expect, request, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { API_URL } from '../../src/env';
import { apiOrder, approvedMerchant } from '../../src/fixtures';
import { assignAndAccept, book, readyCourier, status, until, type Parcel } from '../../src/lifecycle';
import { Journey } from '../../src/journey';

test.describe.configure({ mode: 'serial' });
const J = new Journey('j6-security', 'Journey 6: security (strangers vs the journey-1-style parcel)');
test.afterAll(() => J.save());
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

test('journey 6: a stranger customer, another merchant and another courier are refused everywhere', async () => {
  const admin = await seed('admin'), dispatcher = await newUser('dispatcher', 'j6', admin);
  const owner = await newUser('customer', 'j6-owner'), courier = await newUser('courier', 'j6-courier', admin);
  const { courierId } = await readyCourier(courier);
  const p: Parcel = await book(owner, 'j6');
  await assignAndAccept(dispatcher, courier, courierId, p, owner);
  for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) await status(courier, p.id, s);
  const note = await until('owner notification', async () => ((data(await call('GET', '/api/v1/notifications?size=20', { token: owner.token })).content ?? []) as any[]).find((n) => n.trackingNumber === p.trackingNumber));
  const mA = await approvedMerchant('j6-a', admin);
  const order = await apiOrder(mA.apiKey, 'j6');
  const items = data(await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: courier.token }));
  const assignmentId = (items.content ?? items).find((d: any) => (d.parcelId ?? d.id) === p.id).assignmentId;

  const stranger = await newUser('customer', 'j6-stranger');
  const mB = await newUser('merchant', 'j6-b');
  const courierB = await newUser('courier', 'j6-courier-b', admin); await readyCourier(courierB);
  const attackers: [string, Actor][] = [['stranger customer', stranger], ['other merchant', mB], ['other courier', courierB]];
  const refused = (s: number) => s === 401 || s === 403 || s === 404;

  for (const [who, a] of attackers) {
    await J.step(who, 'read the parcel, its tracking, stream, receipt and the owner\'s notification', 'all refused (403/404)', async () => {
      const reads: [string, string][] = [
        ['parcel', `/api/v1/parcels/${p.id}`], ['track', `/api/v1/parcels/track/${p.trackingNumber}`],
        ['tracking', `/api/v1/tracking/${p.trackingNumber}`], ['receipt', `/api/v1/receipts/${p.trackingNumber}`],
        ['notification', `/api/v1/notifications/${note.id}`]];
      const out: string[] = [];
      for (const [k, path] of reads) { const r = await call('GET', path, { token: a.token, actor: a.name }); expect(refused(r.status), `${k}: ${show(r)}`).toBe(true); out.push(`${k}=${r.status}`); }
      const s = await fetch(`${API_URL}/api/v1/tracking/${p.trackingNumber}/stream`, { headers: { Authorization: `Bearer ${a.token}` } });
      expect(refused(s.status)).toBe(true); await s.body?.cancel(); out.push(`stream=${s.status}`);
      return { actual: out.join(' '), services: ['parcel', 'tracking', 'pricing (receipts)', 'notification'] };
    });
    await J.step(who, 'act on it: status, OTP, verify, photo, complete, mark-read', 'all refused; parcel unchanged', async () => {
      const acts: [string, () => Promise<number>][] = [
        ['status', async () => (await call('PATCH', `/api/v1/parcels/${p.id}/status`, { token: a.token, actor: a.name, body: { status: 'failed', failureReason: 'attack' } })).status],
        ['otp', async () => (await call('POST', `/api/v1/parcels/${p.id}/delivery-otp`, { token: a.token, actor: a.name })).status],
        ['verify', async () => (await call('POST', `/api/v1/parcels/${p.id}/delivery-otp/verify`, { token: a.token, actor: a.name, body: { challengeId: '00000000-0000-0000-0000-000000000000', otpCode: '123456' } })).status],
        ['complete', async () => (await call('POST', `/api/v1/parcels/${p.id}/complete`, { token: a.token, actor: a.name, body: { challengeId: '00000000-0000-0000-0000-000000000000', photoProofId: '00000000-0000-0000-0000-000000000000' } })).status],
        ['photo', async () => { const c = await request.newContext(); const r = await c.post(`${API_URL}/api/v1/parcels/${p.id}/delivery-photo?assignmentId=${assignmentId}`, { headers: { Authorization: `Bearer ${a.token}` }, multipart: { photo: { name: 'x.png', mimeType: 'image/png', buffer: PNG } } }); const s = r.status(); await c.dispose(); return s; }],
        ['mark-read', async () => (await call('PATCH', `/api/v1/notifications/${note.id}/read`, { token: a.token, actor: a.name })).status],
      ];
      const out: string[] = [];
      for (const [k, f] of acts) { const s = await f(); out.push(`${k}=${s}`); expect(s === 400 || refused(s) || s === 409, `${k} -> ${s}`).toBe(true); }
      const still = data(await call('GET', `/api/v1/parcels/${p.id}`, { token: owner.token }));
      expect(String(still.status)).toBe('out_for_delivery');
      const n = data(await call('GET', `/api/v1/notifications/${note.id}`, { token: owner.token }));
      expect(n.isRead ?? n.read).toBeFalsy();
      return { actual: `${out.join(' ')}; parcel still out_for_delivery; notification still unread`, services: ['parcel', 'notification'] };
    });
  }
  await J.step('other merchant', "read merchant A's order, keys, webhooks, deliveries, onboarding", 'all refused', async () => {
    const out: string[] = [];
    for (const path of [`/api/v1/merchants/orders/${order.id}`, `/api/v1/merchants/${mA.merchantId}/credentials`, `/api/v1/merchants/${mA.merchantId}/webhooks`,
      `/api/v1/merchants/${mA.merchantId}/webhooks/deliveries`, `/api/v1/merchants/onboarding/${mA.merchantId}`]) {
      const r = await call('GET', path, { token: mB.token, actor: mB.name }); out.push(`${path.split('/').slice(-1)[0]}=${r.status}`);
      expect(refused(r.status), `${path}: ${show(r)}`).toBe(true);
    }
    return { actual: out.join(' '), services: ['merchant'] };
  });
  await J.step('anyone', 'public tracking of the parcel', 'status and timeline only, no names, phones or addresses', async () => {
    const r = await call('GET', `/api/v1/tracking/public/${p.trackingNumber}`);
    expect(r.status).toBe(200);
    const text = JSON.stringify(r.body);
    for (const pii of ['0771234567', '0711234567', 'Temple Rd', 'Galle Rd', 'e2e-', owner.email, owner.id, courier.id]) expect(text, `leaks ${pii}`).not.toContain(pii);
    return { actual: `keys ${Object.keys(r.body).join(',')}; no PII`, services: ['tracking'] };
  });
});
