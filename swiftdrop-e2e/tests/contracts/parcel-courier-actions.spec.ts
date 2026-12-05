import { expect, test } from '@playwright/test';
import { API_URL, tagEmail } from '../../src/env';
import { call, data, show, type Res } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { assignAndAccept, book, booking, deliver, readyCourier, status, type Parcel, postLocation, uploadProofPhoto } from '../../src/lifecycle';
import { deliveryCodeFromInbox, inbox } from '../../src/mailpit';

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
      const allowed = [403, 404];
      expect(allowed, `${n} ${what} -> ${show(r)}`).toContain(r.status);
    }
    const ctx = await (await import('@playwright/test')).request.newContext();
    const photo = await ctx.post(`${API_URL}/api/v1/parcels/${parcel.id}/delivery-photo?assignmentId=${assignmentId}`, {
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
  expect((await postLocation(courierA, body.latitude, body.longitude)).status).toBeLessThan(300);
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

// D11: the delivery OTP is emailed (Mailpit locally); the courier gets it only from the recipient.
test('D11: OTP is emailed to the recipient email on the booking (here the customer themselves); wrong codes and bypass values are refused; the real code delivers', async () => {
  expect((await status(courierA, parcel.id, 'out_for_delivery')).status).toBe(200);
  const before = Date.now();
  const otp = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp`, { token: courierA.token, actor: courierA.name });
  expect(otp.status, show(otp)).toBe(200);
  const receipt = data(otp);
  expect(JSON.stringify(receipt), 'the API never returns the code').not.toMatch(/"(code|otp|otpCode)"/);
  expect(receipt.destinationMasked).toBe(`${sender.email[0]}***${sender.email.slice(sender.email.indexOf('@'))}`);
  const mail = await deliveryCodeFromInbox(sender.email, parcel.trackingNumber, before);
  expect(mail.count, 'one email per request').toBe(1);

  for (const bogus of ['000000', 'AUTO', '123456'].filter((c) => c !== mail.code)) {
    const r = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp/verify`, { token: courierA.token, actor: courierA.name, body: { challengeId: receipt.challengeId, code: bogus } });
    expect(r.status, show(r)).toBe(200);
    expect(data(r).outcome, `bypass value ${bogus}`).toBe('INVALID');
  }
  const early = await call('POST', `/api/v1/parcels/${parcel.id}/complete`, { token: courierA.token, actor: courierA.name, body: { challengeId: receipt.challengeId, photoProofId: receipt.challengeId } });
  expect(early.status, `complete before verification: ${show(early)}`).toBeGreaterThanOrEqual(400);
  const viaStatus = await status(courierA, parcel.id, 'delivered');
  expect([400, 409], `PATCH status=delivered is not a way round the OTP: ${show(viaStatus)}`).toContain(viaStatus.status);

  const ok = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp/verify`, { token: courierA.token, actor: courierA.name, body: { challengeId: receipt.challengeId, code: mail.code } });
  expect(data(ok).outcome).toBe('VERIFIED');
  const proofId = await uploadProofPhoto(courierA, parcel.id);
  const done = await call('POST', `/api/v1/parcels/${parcel.id}/complete`, { token: courierA.token, actor: courierA.name, body: { challengeId: receipt.challengeId, photoProofId: proofId } });
  expect(done.status, show(done)).toBe(200);
  expect(await parcelStatus()).toMatch(/delivered/i);
});

test('D11: a recipient email on the booking receives the code instead of the customer', async () => {
  const recipient = tagEmail('recipient-d11');
  const p2 = await book(sender, 'otp-recipient', { recipientEmail: recipient.toUpperCase() });
  const c = await newUser('courier', 'otp-r', admin);
  const { courierId } = await readyCourier(c);
  await assignAndAccept(dispatcher, c, courierId, p2, sender);
  for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect((await status(c, p2.id, s)).status).toBe(200);
  const res = await deliver(c, p2, recipient);
  expect(res.receipt.destinationMasked).toBe(`${recipient[0]}***${recipient.slice(recipient.indexOf('@'))}`);
  expect(await inbox(sender.email, p2.trackingNumber), 'the customer got no code for this parcel').toHaveLength(0);
});

test('D11: five wrong codes lock the challenge; the real code then fails; invalid email is 400', async () => {
  const bad = await call('POST', '/api/v1/parcels', { token: sender.token, actor: sender.name, body: booking('bad-email', { recipientEmail: 'not-an-email' }) });
  expect(bad.status, show(bad)).toBe(400);
  const p3 = await book(sender, 'otp-exhaust');
  const c = await newUser('courier', 'otp-x', admin);
  const { courierId } = await readyCourier(c);
  await assignAndAccept(dispatcher, c, courierId, p3, sender);
  for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect((await status(c, p3.id, s)).status).toBe(200);
  const before = Date.now();
  const receipt = data(await call('POST', `/api/v1/parcels/${p3.id}/delivery-otp`, { token: c.token, actor: c.name }));
  const { code } = await deliveryCodeFromInbox(sender.email, p3.trackingNumber, before);
  const wrong = code === '999999' ? '888888' : '999999';
  const outcomes: string[] = [];
  for (let i = 0; i < 5; i++) {
    const r = await call('POST', `/api/v1/parcels/${p3.id}/delivery-otp/verify`, { token: c.token, actor: c.name, body: { challengeId: receipt.challengeId, code: wrong } });
    outcomes.push(data(r).outcome);
  }
  expect(outcomes).toEqual(['INVALID', 'INVALID', 'INVALID', 'INVALID', 'EXHAUSTED']);
  const late = await call('POST', `/api/v1/parcels/${p3.id}/delivery-otp/verify`, { token: c.token, actor: c.name, body: { challengeId: receipt.challengeId, code } });
  expect(data(late).outcome, 'the real code no longer works').not.toBe('VERIFIED');
  const again = await call('POST', `/api/v1/parcels/${p3.id}/delivery-otp`, { token: c.token, actor: c.name });
  expect(again.status, `re-request inside the 60 s cooldown: ${show(again)}`).toBe(429);
  // Expiry (5 min TTL) is proven in OtpEmailDeliveryTest.anExpiredCodeIsRefusedEvenWhenCorrect.
});
