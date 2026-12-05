import { expect, request, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, login, seed, type Actor } from '../../src/actors';
import { API_URL } from '../../src/env';

const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');
import { booking, inUnassignedQueue, jobFor, readyCourier, status, statusSequence, until, type Parcel } from '../../src/lifecycle';
import { openStream } from '../../src/sse';
import { Journey, describe, view, type View } from '../../src/journey';

test.describe.configure({ mode: 'serial' });

const J = new Journey('j1-customer', 'Journey 1: customer happy path');
let admin: Actor, dispatcher: Actor, customer: Actor, courier: Actor;
let p: Parcel, jobId: string, courierId: string, fee: number, kpi0: any;
let trackStream: Awaited<ReturnType<typeof openStream>>, noteStream: Awaited<ReturnType<typeof openStream>>;

const kpis = async () => data(await call('GET', '/api/v1/reports/dashboard-kpis', { token: admin.token, actor: admin.name }));
const settle = (what: string, want: (v: View) => boolean) => until(what, async () => { const v = await view(p.trackingNumber, p.id, customer, dispatcher); return want(v) ? v : undefined; }, 20_000);

test.afterAll(async () => { await trackStream?.close(); await noteStream?.close(); J.save(); });

test('journey 1: register -> book -> dispatch -> deliver', async () => {
  admin = await seed('admin'); dispatcher = await newUser('dispatcher', 'j1', admin);
  kpi0 = await kpis();

  await J.step('customer', 'register a new account', '201, role customer, token issued', async () => {
    customer = await newUser('customer', 'j1');
    expect(customer.role).toBe('customer');
    return { actual: `registered ${customer.name}`, services: ['auth'] };
  });
  await J.step('customer', 'log in', '200 with a JWT for the same user', async () => {
    const again = await login(customer.email, customer.password!, customer.name);
    expect(again.id).toBe(customer.id);
    return { actual: 'JWT issued, same user id', services: ['auth', 'gateway'] };
  });
  await J.step('customer', 'estimate the fee Colombo -> Kandy, 2.5 kg', '200 with a positive fee', async () => {
    const r = await call('POST', '/api/v1/pricing/estimate', { body: { fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: 2.5, deliveryType: 'STANDARD' } });
    expect(r.status, show(r)).toBe(200);
    fee = Number(r.body.totalEstimatedFee);
    return { actual: `fee ${fee}`, services: ['pricing'] };
  });
  noteStream = await openStream('/api/v1/notifications/stream', customer.token);
  await J.step('customer', 'book the parcel', '201 CREATED, fee equals the estimate', async () => {
    const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('j1', { weightKg: 2.5 }) });
    expect(r.status, show(r)).toBe(201);
    p = data(r);
    expect(p.status).toBe('CREATED');
    expect(Number(p.totalFee)).toBe(fee);
    return { actual: `${p.trackingNumber} CREATED, fee ${p.totalFee}`, services: ['parcel', 'pricing'] };
  });
  await J.step('system', 'parcel.created fans out', 'dispatch job PENDING_DISPATCH, tracking pending, BOOKING_CONFIRMED notification, no DLQ', async () => {
    const v = await settle('booking fan-out', (x) => x.job === 'PENDING_DISPATCH' && x.tracking === 'pending' && x.notifications.includes('BOOKING_CONFIRMED'));
    expect(v.dlq).toBe(0);
    trackStream = await openStream(`/api/v1/tracking/${p.trackingNumber}/stream`, customer.token);
    return { actual: describe(v), services: ['parcel', 'dispatch', 'tracking', 'notification', 'rabbitmq'] };
  });
  await J.step('dispatcher', 'find the job in the unassigned queue', 'job listed', async () => {
    const j = await jobFor(dispatcher, p.trackingNumber); jobId = j.id;
    // The page size is capped server-side, so page through the whole queue.
    expect(await inUnassignedQueue(dispatcher, jobId), 'job in the unassigned queue').toBe(true);
    const q = data(await call('GET', '/api/v1/dispatch/jobs/unassigned?size=1', { token: dispatcher.token, actor: dispatcher.name }));
    return { actual: `job ${jobId.slice(0, 8)} in queue (${q.totalElements} unassigned)`, services: ['dispatch'] };
  });
  await J.step('courier', 'sign up, get approved, go available', 'courier profile, available', async () => {
    courier = await newUser('courier', 'j1', admin);
    courierId = (await readyCourier(courier)).courierId;
    return { actual: `courier ${courierId} available`, services: ['auth', 'courier', 'dispatch (status cache)'] };
  });
  await J.step('dispatcher', 'assign the courier', 'offer pending; parcel not yet assigned', async () => {
    const r = await call('POST', `/api/v1/dispatch/jobs/${jobId}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId, dispatcherNotes: 'e2e j1' } });
    expect(r.status, show(r)).toBeLessThan(300);
    const v = await settle('offer', (x) => x.job === 'ASSIGNED_PENDING_ACCEPTANCE');
    expect(v.parcel).toBe('created');
    return { actual: describe(v), services: ['dispatch', 'parcel', 'tracking'] };
  });
  await J.step('courier', 'accept the offer', 'job ACCEPTED, parcel assigned, COURIER_ASSIGNED notification', async () => {
    const r = await call('POST', `/api/v1/dispatch/courier/jobs/${jobId}/decision`, { token: courier.token, actor: courier.name, body: { accept: true } });
    expect(r.status, show(r)).toBeLessThan(300);
    const v = await settle('accepted', (x) => x.parcel === 'assigned' && x.tracking === 'assigned' && x.notifications.includes('COURIER_ASSIGNED'));
    expect(['ACCEPTED', 'IN_PROGRESS']).toContain(v.job);
    return { actual: describe(v), services: ['dispatch', 'parcel', 'tracking', 'notification'] };
  });
  for (const [s, note] of [['picked_up', 'PARCEL_PICKED_UP'], ['in_transit', 'IN_TRANSIT'], ['out_for_delivery', 'OUT_FOR_DELIVERY']]) {
    await J.step('courier', `set status ${s}`, `parcel and tracking ${s}, ${note} notification`, async () => {
      const r = await status(courier, p.id, s);
      expect(r.status, show(r)).toBeLessThan(300);
      const v = await settle(s, (x) => x.parcel === s && x.tracking === s && x.notifications.includes(note));
      expect(v.dlq).toBe(0);
      return { actual: describe(v), services: ['parcel', 'dispatch', 'tracking', 'notification'] };
    });
  }
  await J.step('courier', 'share location while out for delivery', 'stored and shared with the parcel; customer stream gets it', async () => {
    const r = await call('POST', '/api/v1/tracking/couriers/me/location', { token: courier.token, actor: courier.name,
      body: { latitude: 7.2906, longitude: 80.6337, accuracyMeters: 8, recordedAt: new Date().toISOString() } });
    expect(r.body).toEqual({ stored: true, sharedWithParcels: 1 });
    await until('location event', async () => trackStream.events.some((e) => e.event === 'location') || undefined, 10_000);
    return { actual: `202 ${JSON.stringify(r.body)}; location event received`, services: ['tracking'] };
  });
  let challengeId = '';
  await J.step('courier', 'request the delivery OTP', 'challenge issued; code sent to the recipient', async () => {
    const r = await call('POST', `/api/v1/parcels/${p.id}/delivery-otp`, { token: courier.token, actor: courier.name });
    test.info().annotations.push({ type: 'D11', description: `delivery-otp -> ${r.status}` });
    expect(r.status, show(r)).toBeLessThan(300);
    challengeId = data(r).challengeId;
    return { actual: `${r.status}, challenge issued (local gateway logs ids only; the code reaches nobody)`, services: ['parcel'] };
  });
  await J.step('courier', 'verify a wrong OTP', 'refused', async () => {
    const r = await call('POST', `/api/v1/parcels/${p.id}/delivery-otp/verify`, { token: courier.token, actor: courier.name, body: { challengeId, otpCode: '000000', code: '000000' } });
    expect(r.status, show(r)).toBe(200);
    expect(data(r).outcome).toBe('INVALID');
    expect(data(r).verifiedAt).toBeNull();
    const done = await call('POST', `/api/v1/parcels/${p.id}/complete`, { token: courier.token, actor: courier.name, body: { challengeId, photoProofId: challengeId } });
    expect(done.status, `complete without a verified OTP: ${show(done)}`).toBeGreaterThanOrEqual(400);
    return { actual: `verify -> ${r.status} outcome=INVALID; complete -> ${done.status}`, services: ['parcel'] };
  });
  await J.step('courier', 'upload the proof photo', '200 with a proof id (local no-op store: bytes discarded, D21)', async () => {
    const mine = data(await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: courier.token, actor: courier.name }));
    const item = (mine.content ?? mine).find((d: any) => (d.parcelId ?? d.id) === p.id);
    const ctx = await request.newContext();
    const r = await ctx.post(`${API_URL}/api/v1/parcels/${p.id}/delivery-photo?assignmentId=${item.assignmentId}`, {
      headers: { Authorization: `Bearer ${courier.token}` }, multipart: { photo: { name: 'pod.png', mimeType: 'image/png', buffer: PNG } } });
    const body = (await r.text()).slice(0, 160);
    await ctx.dispose();
    test.info().annotations.push({ type: 'photo', description: `delivery-photo -> ${r.status()} ${body}` });
    return { actual: `${r.status()} ${body}`, services: ['parcel'] };
  });
  J.blocked('recipient', 'read the OTP from SMS/notification', 'recipient receives the code', 'D11: no OTP delivery channel');
  J.blocked('courier', 'verify OTP + photo, complete', 'parcel DELIVERED', 'D11');
  J.blocked('admin', 'reports count one more delivered parcel', 'deliveredParcels +1', 'D11');

  await J.step('customer', 'see every status in history', 'pending, assigned, picked_up, in_transit, out_for_delivery in order', async () => {
    const t = data(await call('GET', `/api/v1/tracking/${p.trackingNumber}`, { token: customer.token, actor: customer.name }));
    const { seq, raw, pendingCount } = statusSequence(t.timeline);
    expect(pendingCount, 'D7: one Booking Confirmed').toBe(1);
    expect(seq).toEqual(['pending', 'assigned', 'picked_up', 'in_transit', 'out_for_delivery']);
    return { actual: `${seq.join(' > ')} (${raw.length} events)`, services: ['tracking'] };
  });
  await J.step('customer', 'receive each status live on the open stream', 'a status event for each change', async () => {
    const got = trackStream.events.filter((e) => e.event === 'status').map((e) => e.data?.status ?? e.data?.currentStatus);
    for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect(got, `live ${s}`).toContain(s);
    return { actual: `live status events: ${got.join(', ')}`, services: ['tracking (SSE)', 'gateway', 'nginx'] };
  });
  await J.step('customer', 'one notification per status, live too', 'exactly one of each type; pushed on the notification stream', async () => {
    const v = await view(p.trackingNumber, p.id, customer, dispatcher);
    for (const t of ['BOOKING_CONFIRMED', 'COURIER_ASSIGNED', 'PARCEL_PICKED_UP', 'IN_TRANSIT', 'OUT_FOR_DELIVERY'])
      expect(v.notifications.filter((x) => x === t).length, t).toBe(1);
    const live = noteStream.events.filter((e) => e.event !== 'snapshot').length;
    expect(live).toBeGreaterThanOrEqual(5);
    return { actual: `[${v.notifications.join(',')}]; ${live} live notification events`, services: ['notification', 'notification (SSE)'] };
  });
  await J.step('customer', 'download the receipt', '200 document for this parcel', async () => {
    const r = await call('GET', `/api/v1/receipts/${p.trackingNumber}`, { token: customer.token, actor: customer.name });
    expect(r.status, show(r)).toBe(200);
    return { actual: `200 ${r.headers['content-type']} ${String(r.headers['content-disposition'] ?? '')}`, services: ['pricing (receipts)', 'parcel'] };
  });
  await J.step('admin', 'reports reflect the parcel', 'totals up by at least one; nothing partial', async () => {
    const k = await kpis();
    expect(k.totalParcels).toBeGreaterThan(kpi0.totalParcels);
    expect(k.isPartial).toBe(false);
    return { actual: `totalParcels ${kpi0.totalParcels} -> ${k.totalParcels}; delivered ${kpi0.deliveredParcels} -> ${k.deliveredParcels}`, services: ['reporting'] };
  });
});

test('journey 1 reaches DELIVERED', async () => {
  test.fail(true, 'D11 (P1): no OTP delivery channel, so the recipient never gets the code');
  const r = await call('GET', `/api/v1/parcels/${p.id}`, { token: customer.token, actor: customer.name });
  expect(String(data(r).status).toLowerCase()).toBe('delivered');
});
