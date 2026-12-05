import { expect } from '@playwright/test';
import { call, data, show, type Res } from './api';
import { tag, tagEmail } from './env';
import type { Actor } from './actors';

/** Polls until check returns a value (not undefined) or the timeout passes. */
export async function until<T>(what: string, fn: () => Promise<T | undefined>, timeoutMs = 20_000, everyMs = 500): Promise<NonNullable<T>> {
  const end = Date.now() + timeoutMs;
  let last: unknown;
  while (Date.now() < end) {
    try { const v = await fn(); if (v !== undefined && v !== null) return v as NonNullable<T>; } catch (e) { last = e; }
    await new Promise((r) => setTimeout(r, everyMs));
  }
  throw new Error(`timed out waiting for ${what}${last ? `: ${last}` : ''}`);
}

export const booking = (label: string, over: Record<string, unknown> = {}) => ({
  recipientName: tag(`recipient-${label}`), recipientPhone: '0771234567', recipientEmail: tagEmail(`recipient-${label}`),
  recipientAddress: '12 Temple Rd, Kandy',
  pickupAddress: '45 Galle Rd, Colombo 03', description: tag(`parcel-${label}`), weightKg: 2.5, parcelSize: 'M',
  fragile: false, paymentMethod: 'CASH', fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY',
  deliveryType: 'STANDARD', senderName: tag(`sender-${label}`), senderPhone: '0711234567', ...over,
});

export type Parcel = { id: string; trackingNumber: string; [k: string]: any };

/** Books a parcel; unless `over` names another recipient email, the customer sends it to themselves (their inbox gets the code). */
export async function book(customer: Actor, label: string, over: Record<string, unknown> = {}): Promise<Parcel> {
  const body = booking(label, { recipientEmail: customer.email, ...over });
  const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body });
  expect(r.status, `book ${label}: ${show(r)}`).toBe(201);
  return data(r);
}

/** Courier directory entry (provisioned on first /me), online and with a fresh GPS fix in Colombo. */
export async function readyCourier(c: Actor, lat = 6.9271, lng = 79.8612) {
  const me = await call('GET', '/api/v1/couriers/me', { token: c.token, actor: c.name });
  expect(me.status, `courier me: ${show(me)}`).toBe(200);
  const av = await call('PUT', '/api/v1/couriers/me/availability', { token: c.token, actor: c.name, body: { isAvailable: true } });
  expect(av.status, `availability: ${show(av)}`).toBe(200);
  const loc = await postLocation(c, lat, lng);
  expect(loc.status, `location: ${show(loc)}`).toBeLessThan(300);
  return { courierId: String(data(me).id), profile: data(me) };
}

export async function jobFor(staff: Actor, trackingNumber: string) {
  return until<any>(`dispatch job for ${trackingNumber}`, async () => {
    const r = await call('GET', `/api/v1/dispatch/jobs/tracking/${trackingNumber}`, { token: staff.token, actor: staff.name });
    return r.status === 200 ? data(r) : undefined;
  });
}

/** Dispatcher offers the job to the courier and the courier accepts; waits for the parcel to be assigned. */
export async function assignAndAccept(dispatcher: Actor, courier: Actor, courierId: string, parcel: Parcel, customer: Actor) {
  const job = await jobFor(dispatcher, parcel.trackingNumber);
  const a = await call('POST', `/api/v1/dispatch/jobs/${job.id}/assign`, { token: dispatcher.token, actor: dispatcher.name,
    body: { courierId, dispatcherNotes: tag('assign') } });
  expect(a.status, `assign: ${show(a)}`).toBeLessThan(300);
  const d = await call('POST', `/api/v1/dispatch/courier/jobs/${job.id}/decision`, { token: courier.token, actor: courier.name, body: { accept: true } });
  expect(d.status, `accept: ${show(d)}`).toBeLessThan(300);
  const assigned = await until<any>(`parcel ${parcel.trackingNumber} assigned`, async () => {
    const p = await call('GET', `/api/v1/parcels/${parcel.id}`, { token: customer.token, actor: customer.name });
    return /assigned/i.test(String(data(p)?.status)) ? data(p) : undefined;
  });
  return { job, assigned };
}

export const status = (c: Actor, parcelId: string, s: string, failureReason?: string): Promise<Res> =>
  call('PATCH', `/api/v1/parcels/${parcelId}/status`, { token: c.token, actor: c.name, body: { status: s, failureReason } });

/**
 * Status sequence of a tracking timeline with consecutive repeats removed, plus how many "pending" (Booking
 * Confirmed) entries it has. Since the D7 fix there must be exactly one, at the start.
 */
export function statusSequence(timeline: { status: string }[]) {
  const raw = timeline.map((e) => e.status);
  const seq = raw.filter((s, i) => s !== raw[i - 1]);
  return { seq, raw, pendingCount: raw.filter((s) => s === 'pending').length };
}

/** Posts a location fix, waiting out tracking-service's per-courier rate limit (429 "retry in Ns") up to 3 times. */
export async function postLocation(c: Actor, latitude: number, longitude: number, accuracyMeters = 10): Promise<Res> {
  for (let i = 0; ; i++) {
    const r = await call('POST', '/api/v1/tracking/couriers/me/location', { token: c.token, actor: c.name,
      body: { latitude, longitude, accuracyMeters, recordedAt: new Date().toISOString() } });
    if (r.status !== 429 || i >= 3) return r;
    const secs = Number(/retry in (\d+)s/.exec(r.body?.detail ?? '')?.[1] ?? 1);
    await new Promise((res) => setTimeout(res, secs * 1000 + 200));
  }
}

/** True when the job is anywhere in the unassigned queue (pages through all of it). */
export async function inUnassignedQueue(staff: Actor, jobId: string) {
  for (let page = 0; page < 100; page++) {
    const d = data(await call('GET', `/api/v1/dispatch/jobs/unassigned?page=${page}&size=200`, { token: staff.token, actor: staff.name }));
    if ((d.content as any[]).some((x) => x.id === jobId)) return true;
    if (d.last || !(d.content as any[]).length) return false;
  }
  return false;
}

/** Courier accepts the pending offer for this parcel through the API. */
export async function acceptViaApi(courier: Actor, staff: Actor, trackingNumber: string) {
  const job = await jobFor(staff, trackingNumber);
  const r = await call('POST', `/api/v1/dispatch/courier/jobs/${job.id}/decision`, { token: courier.token, actor: courier.name, body: { accept: true } });
  expect(r.status, `accept: ${show(r)}`).toBeLessThan(300);
  return r;
}

const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

/** Uploads a proof-of-delivery photo for the courier's active assignment; returns the proof id. */
export async function uploadProofPhoto(courier: Actor, parcelId: string): Promise<string> {
  const mine = data(await call('GET', '/api/v1/parcels/me/assigned-deliveries?size=100', { token: courier.token, actor: courier.name }));
  const item = (mine.content ?? mine).find((d: any) => (d.parcelId ?? d.id) === parcelId);
  expect(item, `assignment for ${parcelId} in the courier's list`).toBeTruthy();
  const { request } = await import('@playwright/test');
  const { API_URL } = await import('./env');
  const ctx = await request.newContext();
  try {
    const r = await ctx.post(`${API_URL}/api/v1/parcels/${parcelId}/delivery-photo?assignmentId=${item.assignmentId}`, {
      headers: { Authorization: `Bearer ${courier.token}` }, multipart: { photo: { name: 'pod.png', mimeType: 'image/png', buffer: PNG } } });
    const body = await r.json().catch(() => ({}));
    expect(r.status(), `delivery-photo: ${JSON.stringify(body).slice(0, 200)}`).toBe(200);
    return (body.data ?? body).proofId;
  } finally {
    await ctx.dispose();
  }
}

/**
 * Completes a delivery the real way (D11): the courier requests the OTP, the recipient reads it from their inbox
 * (`inboxAddress`), the courier verifies it, uploads the photo and completes. The parcel must be out for delivery.
 */
export async function deliver(courier: Actor, parcel: Parcel, inboxAddress: string) {
  const { deliveryCodeFromInbox } = await import('./mailpit');
  const issuedAt = Date.now();
  const otp = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp`, { token: courier.token, actor: courier.name });
  expect(otp.status, `delivery-otp: ${show(otp)}`).toBe(200);
  const receipt = data(otp);
  const mail = await deliveryCodeFromInbox(inboxAddress, parcel.trackingNumber, issuedAt);
  const verify = await call('POST', `/api/v1/parcels/${parcel.id}/delivery-otp/verify`, {
    token: courier.token, actor: courier.name, body: { challengeId: receipt.challengeId, code: mail.code } });
  expect(verify.status, show(verify)).toBe(200);
  expect(data(verify).outcome).toBe('VERIFIED');
  const proofId = await uploadProofPhoto(courier, parcel.id);
  const done = await call('POST', `/api/v1/parcels/${parcel.id}/complete`, {
    token: courier.token, actor: courier.name, body: { challengeId: receipt.challengeId, photoProofId: proofId } });
  expect(done.status, `complete: ${show(done)}`).toBe(200);
  expect(String(data(done).status).toLowerCase()).toBe('delivered');
  return { receipt, mail, proofId, completedAt: data(done).completedAt };
}
