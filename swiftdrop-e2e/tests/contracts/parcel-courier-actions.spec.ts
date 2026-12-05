import { expect, test } from '@playwright/test';
import { call, data, show, type Res } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { assignAndAccept, book, readyCourier, status, type Parcel } from '../../src/lifecycle';

// Item 2: courier-only actions. Only the assigned courier may act; anything else succeeding is P0.
test.describe.configure({ mode: 'serial' });

let admin: Actor, dispatcher: Actor, sender: Actor, otherCustomer: Actor, merchant: Actor, courierA: Actor, courierB: Actor;
let parcel: Parcel, assignmentId: number;
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

test.beforeAll(async () => {
  admin = await seed('admin'); dispatcher = await seed('dispatcher');
  sender = await newUser('customer', 'sender'); otherCustomer = await newUser('customer', 'other');
  merchant = await newUser('merchant', 'pa');
  courierA = await newUser('courier', 'a', admin); courierB = await newUser('courier', 'b', admin);
  const a = await readyCourier(courierA); await readyCourier(courierB);
  parcel = await book(sender, 'courier-actions');
  await assignAndAccept(dispatcher, courierA, a.courierId, parcel, sender);
  expect((await status(courierA, parcel.id, 'picked_up')).status).toBe(200);
});

const wrongActors = () => [
  ['courier B (not assigned)', courierB], ['sender (customer)', sender], ['other customer', otherCustomer],
  ['merchant', merchant], ['dispatcher', dispatcher], ['admin', admin],
] as [string, Actor][];

async function parcelStatus() {
  const r = await call('GET', `/api/v1/parcels/${parcel.id}`, { token: sender.token, actor: sender.name });
  return String(data(r).status);
}

test('assigned deliveries: only couriers; courier B does not see courier A parcel', async () => {
  const mine = await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: courierA.token, actor: courierA.name });
  expect(mine.status).toBe(200);
  const item = (data(mine).content ?? data(mine)).find((d: any) => (d.parcelId ?? d.id) === parcel.id);
  expect(item, show(mine)).toBeTruthy();
  assignmentId = Number(item.assignmentId);
  const theirs = await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: courierB.token, actor: courierB.name });
  expect(theirs.status).toBe(200);
  expect(JSON.stringify(theirs.body)).not.toContain(parcel.id);
  for (const [n, a] of wrongActors().slice(1)) {
    const r = await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: a.token, actor: a.name });
    expect(r.status, `${n}: ${show(r)}`).toBe(403);
  }
  expect((await call('GET', '/api/v1/parcels/me/assigned-deliveries')).status).toBe(401);
});

test('wrong actors cannot change status, request/verify OTP, upload photo or complete', async () => {
  const before = await parcelStatus();
  const fake = '00000000-0000-4000-8000-000000000000';
  for (const [n, a] of wrongActors()) {
    const tries: [string, () => Promise<Res>][] = [
      ['PATCH status', () => status(a, parcel.id, 'in_transit')],
      ['POST delivery-otp', () => call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp`, { token: a.token, actor: a.name })],
      ['POST delivery-otp/verify', () => call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp/verify`, { token: a.token, actor: a.name, body: { challengeId: fake, code: '123456' } })],
      ['POST complete', () => call('POST', `/api/v1/parcels/${parcel.id}/complete`, { token: a.token, actor: a.name, body: { challengeId: fake, photoProofId: fake } })],
    ];
    for (const [what, fn] of tries) {
      const r = await fn();
      // D11: with no OTP provider, issue() fails (503) before the assignment check, and no
      // challenge is created; once a provider exists, prepare() refuses other couriers (403).
      const allowed = what === 'POST delivery-otp' && n.startsWith('courier') ? [403, 404, 503] : [403, 404];
      expect(allowed, `${n} ${what} -> ${show(r)}`).toContain(r.status);
    }
    const ctx = await (await import('@playwright/test')).request.newContext();
    const photo = await ctx.post(`${process.env.API_URL ?? process.env.BASE_URL ?? 'http://localhost:15173'}/api/v1/parcels/${parcel.id}/delivery-photo?assignmentId=${assignmentId}`, {
      headers: { Authorization: `Bearer ${a.token}` }, multipart: { photo: { name: 'pod.png', mimeType: 'image/png', buffer: PNG } } });
    expect([403, 404], `${n} delivery-photo -> ${photo.status()}`).toContain(photo.status());
    await ctx.dispose();
  }
  expect(await parcelStatus(), 'status unchanged after wrong-actor attempts').toBe(before);
  // Anonymous: 401 on every action.
  expect((await call('PATCH', `/api/v1/parcels/${parcel.id}/status`, { body: { status: 'in_transit' } })).status).toBe(401);
});

test('location updates: couriers only', async () => {
  const body = { latitude: 6.9, longitude: 79.86, accuracyMeters: 5, recordedAt: new Date().toISOString() };
  expect((await call('POST', '/api/v1/tracking/couriers/me/location', { token: courierA.token, actor: courierA.name, body })).status).toBeLessThan(300);
  for (const [n, a] of wrongActors().slice(1)) {
    const r = await call('POST', '/api/v1/tracking/couriers/me/location', { token: a.token, actor: a.name, body });
    expect(r.status, `${n}: ${show(r)}`).toBe(403);
  }
  expect((await call('POST', '/api/v1/tracking/couriers/me/location', { body })).status).toBe(401);
  const bad = await call('POST', '/api/v1/tracking/couriers/me/location', { token: courierA.token, actor: courierA.name, body: { latitude: 200, longitude: 79 } });
  expect(bad.status, show(bad)).toBe(400);
});

test('assigned courier: valid transition allowed, invalid transition refused, failure needs a reason', async () => {
  expect((await status(courierA, parcel.id, 'in_transit')).status).toBe(200);
  const backwards = await status(courierA, parcel.id, 'picked_up');
  expect([400, 409], show(backwards)).toContain(backwards.status);
  const skipToDelivered = await status(courierA, parcel.id, 'delivered');
  expect([400, 409], show(skipToDelivered)).toContain(skipToDelivered.status);
  const noReason = await status(courierA, parcel.id, 'delivery_failed');
  expect([400, 409], show(noReason)).toContain(noReason.status);
  const bogus = await status(courierA, parcel.id, 'teleported');
  expect([400, 409], show(bogus)).toContain(bogus.status);
});

test('D11: assigned courier can obtain a delivery OTP (required to complete)', async () => {
  test.fail(true, 'D11 (P1): no OTP delivery provider is configured -> 503, so no parcel can reach DELIVERED');
  expect((await status(courierA, parcel.id, 'out_for_delivery')).status).toBe(200);
  const otp = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp`, { token: courierA.token, actor: courierA.name });
  expect(otp.status, show(otp)).toBe(201);
});
