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

/** Pickup pins used by tests (D13). Bookings without one are matched by zone only. */
export const PIN = {
  colombo: { pickupLatitude: 6.9022, pickupLongitude: 79.8612 },
};

/**
 * A town far from Colombo, chosen per run, for tests that need couriers no other test has near them. Jobs left
 * pending by an earlier run are offered to the nearest courier first (oldest first), so reusing one place across
 * runs would hand this run's couriers someone else's job.
 */
const TOWNS = [
    { name: 'Jaffna', lat: 9.6615, lng: 80.0255 }, { name: 'Trincomalee', lat: 8.5874, lng: 81.2152 },
    { name: 'Batticaloa', lat: 7.7310, lng: 81.6747 }, { name: 'Hambantota', lat: 6.1241, lng: 81.1185 },
    { name: 'Anuradhapura', lat: 8.3114, lng: 80.4037 }, { name: 'Badulla', lat: 6.9934, lng: 81.0550 },
    { name: 'Mannar', lat: 8.9810, lng: 79.9044 }, { name: 'Ampara', lat: 7.2975, lng: 81.6820 },
];

export function remoteArea(runId: string, skip = 0) {
  const towns = TOWNS;
  const h = [...runId].reduce((acc, ch) => (acc * 31 + ch.charCodeAt(0)) >>> 0, 7);
  const t = towns[(h + skip) % towns.length];
  // A per-run point up to ~10 km from the town centre: couriers of a recent run (positions stay fresh for 15 min)
  // sit elsewhere, so this run's courier at the exact point is the nearest.
  const lat = Number((t.lat + 0.01 + ((h >>> 4) % 80) / 1000).toFixed(4));
  const lng = Number((t.lng + 0.01 + ((h >>> 12) % 80) / 1000).toFixed(4));
  return { name: t.name, lat, lng, pin: { pickupLatitude: lat, pickupLongitude: lng } };
}

const km = (a: { lat: number; lng: number }, b: { lat: number; lng: number }) => {
  const rad = (d: number) => (d * Math.PI) / 180;
  const h = Math.sin(rad(b.lat - a.lat) / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(rad(b.lng - a.lng) / 2) ** 2;
  return 2 * 6371 * Math.asin(Math.sqrt(h));
};

/**
 * remoteArea, skipping towns with an open pinned job within 40 km (pending, expired or offered, e.g. left by an
 * earlier failed run): auto-dispatch offers those first, oldest first, so they would take this run's couriers.
 * Read-only: nothing is cancelled.
 */
export async function freeRemoteArea(staff: Actor, runId: string) {
  const open: { lat: number; lng: number }[] = [];
  for (const status of ['PENDING_DISPATCH', 'EXPIRED', 'ASSIGNED_PENDING_ACCEPTANCE']) {
    for (let page = 0; page < 50; page++) {
      const r = await call('GET', `/api/v1/dispatch/jobs?status=${status}&page=${page}&size=100`, { token: staff.token, actor: staff.name });
      expect(r.status, show(r)).toBe(200);
      const d = data(r);
      for (const j of d.content as any[]) {
        if (j.pickupLatitude != null && j.pickupLongitude != null) open.push({ lat: Number(j.pickupLatitude), lng: Number(j.pickupLongitude) });
      }
      if (d.last ?? page + 1 >= d.totalPages) break;
    }
  }
  for (let skip = 0; skip < TOWNS.length; skip++) {
    const a = remoteArea(runId, skip);
    if (!open.some((o) => km(o, a) < 40)) return a;
  }
  throw new Error('every remote test town has an open pinned job within 40 km; cancel leftover e2e jobs (needs approval)');
}

let colomboZone: Promise<void> | undefined;
/**
 * D13: a job without a pickup pin is matched only to couriers inside its dispatch zone. The local stack starts
 * with no dispatch zones, so the Colombo zone (the pickup zone of test bookings) is configured once, through the
 * dispatch API, on the local stack only. Elsewhere it must already be configured (see docs/aws-followups.md).
 */
export function ensureColomboDispatchZone(): Promise<void> {
  colomboZone ??= (async () => {
    const { seed } = await import('./actors');
    const { LOCAL } = await import('./local');
    const admin = await seed('admin');
    const zones = data(await call('GET', '/api/v1/dispatch/zones', { token: admin.token, actor: admin.name })) as any[];
    if (zones.some((z) => z.zoneCode === 'ZONE_WP_COLOMBO')) return;
    expect(LOCAL, 'dispatch zone ZONE_WP_COLOMBO is configured (needed to match couriers for unpinned bookings)').toBe(true);
    const r = await call('POST', '/api/v1/dispatch/zones', { token: admin.token, actor: admin.name, body: {
      zoneCode: 'ZONE_WP_COLOMBO', zoneName: 'Colombo', description: 'Colombo pickup zone (local stack)',
      centerLatitude: 6.9271, centerLongitude: 79.8612, radiusKm: 15 } });
    expect([201, 409], `create dispatch zone: ${show(r)}`).toContain(r.status);
  })();
  return colomboZone;
}

/** Courier directory entry (provisioned on first /me), online and with a fresh GPS fix in Colombo. */
export async function readyCourier(c: Actor, lat = 6.9271, lng = 79.8612) {
  await ensureColomboDispatchZone();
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
