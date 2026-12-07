import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { book, booking, freeRemoteArea, inUnassignedQueue, jobFor, readyCourier, until, type Parcel } from '../../src/lifecycle';
import { RECIPIENT_EMAIL, RUN_ID } from '../../src/env';
import { LOCAL, queues, sql } from '../../src/local';

test.describe.configure({ mode: 'serial' });

let admin: Actor, dispatcher: Actor, dispatcher2: Actor, customer: Actor;
let c1: Actor, c2: Actor, c3: Actor, cFar: Actor, cFar2: Actor, cOff: Actor;
const ids: Record<string, string> = {};
let area: Awaited<ReturnType<typeof freeRemoteArea>>; // couriers 'far' and 'far2' are here, far from Colombo

test.beforeAll(async () => {
  admin = await seed('admin'); dispatcher = await seed('dispatcher');
  dispatcher2 = await newUser('dispatcher', 'd2', admin);
  customer = await newUser('customer', 'dispatch');
  [c1, c2, c3, cFar, cOff] = await Promise.all(['c1', 'c2', 'c3', 'far', 'off'].map((l) => newUser('courier', l, admin)));
  for (const [k, c] of [['c1', c1], ['c2', c2], ['c3', c3]] as const) ids[k] = (await readyCourier(c)).courierId;
  area = await freeRemoteArea(dispatcher, RUN_ID);
  ids.far = (await readyCourier(cFar, area.lat, area.lng)).courierId;
  cFar2 = await newUser('courier', 'far2', admin);
  ids.far2 = (await readyCourier(cFar2, area.lat, area.lng + 0.137)).courierId; // ~15 km east
  ids.off = (await readyCourier(cOff)).courierId;
  await call('PUT', '/api/v1/couriers/me/availability', { token: cOff.token, actor: cOff.name, body: { isAvailable: false } });
});

const assign = (d: Actor, jobId: string, courierId: string) =>
  call('POST', `/api/v1/dispatch/jobs/${jobId}/assign`, { token: d.token, actor: d.name, body: { courierId } });
const decide = (c: Actor, jobId: string, accept: boolean, reason?: string) =>
  call('POST', `/api/v1/dispatch/courier/jobs/${jobId}/decision`, { token: c.token, actor: c.name, body: { accept, reason } });
const job = async (id: string) => data(await call('GET', `/api/v1/dispatch/jobs/${id}`, { token: dispatcher.token, actor: dispatcher.name }));
const parcelStatus = async (p: Parcel) => String(data(await call('GET', `/api/v1/parcels/${p.id}`, { token: customer.token, actor: customer.name })).status);

test('parcel.created creates exactly one PENDING_DISPATCH job; other events never reach the create queue or a DLQ', async () => {
  const p = await book(customer, 'one-job');
  const j = await jobFor(dispatcher, p.trackingNumber);
  expect(j.status).toBe('PENDING_DISPATCH');
  if (LOCAL) {
    await new Promise((r) => setTimeout(r, 1500));
    expect(sql('dispatcherdb', `select count(*) from dispatch_jobs where tracking_number='${p.trackingNumber}'`)[0][0]).toBe('1');
    const q = queues();
    expect(q['dispatch.parcel-created.queue'].messages).toBe(0);
    for (const [name, v] of Object.entries(q)) if (name.endsWith('.dlq')) expect(v.messages, `${name} is empty`).toBe(0);
  }
});

/** Every page of the unassigned queue (optionally zone-filtered); asserts totals and no duplicates across pages. */
async function queuePages(zoneCode?: string, size = 50) {
  const all: any[] = []; let page = 0, total = -1;
  do {
    const q = `${zoneCode ? `zoneCode=${zoneCode}&` : ''}page=${page}&size=${size}`;
    const r = await call('GET', `/api/v1/dispatch/jobs/unassigned?${q}`, { token: dispatcher.token, actor: dispatcher.name });
    expect(r.status, show(r)).toBe(200);
    const d = data(r); total = d.totalElements; all.push(...d.content); page++;
    if (page > 500) break;
  } while (all.length < total);
  expect(all.length, 'pages add up to totalElements').toBe(total);
  expect(new Set(all.map((j) => j.id)).size, 'no duplicates across pages').toBe(total);
  return all;
}

const queueBooked: Parcel[] = [];

test('queue: pagination totals match the listed set', async () => {
  for (let i = 0; i < 3; i++) queueBooked.push(await book(customer, `queue-${i}`));
  await Promise.all(queueBooked.map((p) => jobFor(dispatcher, p.trackingNumber)));
  // Offset paging over a queue that other parallel tests are draining can skip a row, so rescan a few times.
  let missing: string[] = [];
  for (let round = 0; round < 4; round++) {
    const all = await queuePages(undefined, 25);
    missing = queueBooked.filter((p) => !all.some((j) => j.trackingNumber === p.trackingNumber)).map((p) => p.trackingNumber);
    if (!missing.length) break;
  }
  expect(missing, 'jobs missing from the paged queue').toEqual([]);
  const none = data(await call('GET', '/api/v1/dispatch/jobs/unassigned?zoneCode=ZONE_NOWHERE&size=5', { token: dispatcher.token, actor: dispatcher.name }));
  expect(none.totalElements).toBe(0);
});

test('D27: the unassigned queue is searched on the server across every waiting job, newest first', async () => {
  const p = queueBooked[0] ?? await book(customer, 'queue-search');
  await jobFor(dispatcher, p.trackingNumber);
  const get = (q: string) => call('GET', `/api/v1/dispatch/jobs/unassigned?${q}`, { token: dispatcher.token, actor: dispatcher.name });
  const r = await get(`q=${encodeURIComponent(` ${p.trackingNumber.toLowerCase()} `)}&size=5`);
  expect(r.status, show(r)).toBe(200);
  expect(data(r).content.map((j: any) => j.trackingNumber), 'found by tracking number, case ignored').toEqual([p.trackingNumber]);
  expect(data(await get(`zoneCode=ZONE_NOWHERE&q=${p.trackingNumber}`)).totalElements, 'zone filter still applies').toBe(0);
  expect(data(await get('q=%25')).totalElements, 'a % is matched literally').toBe(0);
  const page = data(await get('size=20')).content.map((j: any) => Date.parse(j.createdAt));
  expect(page, 'newest first').toEqual([...page].sort((a, b) => b - a));
});

test('D35: zone filter returns the jobs booked in that zone', async () => {
  expect(queueBooked.length, 'previous test booked 3 parcels').toBe(3);
  const inZone = await queuePages('ZONE_WP_COLOMBO', 25);
  for (const j of inZone) expect(j.zoneCode).toBe('ZONE_WP_COLOMBO');
  for (const p of queueBooked) expect(inZone.some((j) => j.trackingNumber === p.trackingNumber), `job for ${p.trackingNumber} under ZONE_WP_COLOMBO`).toBe(true);
});

test('queue and job endpoints are DISPATCHER/ADMIN only', async () => {
  for (const a of [customer, c1, await seed('merchant')]) {
    for (const path of ['/api/v1/dispatch/jobs', '/api/v1/dispatch/jobs/unassigned', '/api/v1/dispatch/jobs/summary']) {
      expect((await call('GET', path, { token: a.token, actor: a.name })).status, `${a.name} ${path}`).toBe(403);
    }
  }
  expect((await call('GET', '/api/v1/dispatch/jobs')).status).toBe(401);
});

test('D13: with a pickup pin, candidates are located couriers within 30 km, nearest first; auto-dispatch offers the nearest', async () => {
  // Pickup pinned in this run's remote town, where only the two remote couriers are: Colombo couriers are out of range.
  test.info().annotations.push({ type: 'area', description: area.name });
  const p = await book(customer, 'radius', area.pin);
  const j = await jobFor(dispatcher, p.trackingNumber);
  try {
  expect(j.pickupLocationKnown).toBe(true);
  expect([Number(j.pickupLatitude), Number(j.pickupLongitude)]).toEqual([area.lat, area.lng]);
  const r = await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name });
  expect(r.status, show(r)).toBe(200);
  const list = data(r) as any[];
  test.info().annotations.push({ type: 'D13', description: `${r.body?.message}: ${list.map((c) => `${c.courierName} ${c.distanceKm} km`).join('; ')}` });
  expect(String(r.body?.message)).toMatch(/within 30 km of the pickup pin/);
  for (const c of list) {
    expect(c.distanceKm, `${c.courierName} has a distance`).not.toBeNull();
    expect(Number(c.distanceKm)).toBeLessThanOrEqual(30);
  }
  for (const id of [c1.id, c2.id, c3.id]) expect(list.some((c) => c.courierId === id), 'Colombo couriers are out of range').toBe(false);
  const d = list.map((c) => Number(c.distanceKm));
  expect(d, 'ranked by distance').toEqual([...d].sort((a, b) => a - b));
  // Auto-dispatch may already have offered it to the nearest courier (it then leaves the list).
  expect(list.some((c) => c.courierId === cFar2.id), `second remote courier listed: ${JSON.stringify(list.map((c) => [c.courierName, c.distanceKm]))}`).toBe(true);
  const offered = await until('auto-dispatch offer', async () => { const x = await job(j.id); return x.status === 'ASSIGNED_PENDING_ACCEPTANCE' ? x : undefined; }, 45_000, 1000);
  expect(offered.courierId, 'offered to the nearest courier').toBe(cFar.id);
  expect((await decide(cFar, j.id, false, 'e2e: decline the auto offer')).status).toBeLessThan(300);
  } finally {
    // Leave nothing pending for later runs' couriers, pass or fail.
    const cancel = await call('POST', `/api/v1/dispatch/jobs/${j.id}/cancel?reason=${encodeURIComponent('e2e: D13 test done')}`, { token: dispatcher.token, actor: dispatcher.name });
    expect([200, 409], show(cancel)).toContain(cancel.status);
  }
});

test('D13: without a pin, only couriers inside the dispatch zone are listed, labelled "pickup location unknown"; never auto-assigned', async () => {
  const p = await book(customer, 'no-pin');
  const j = await jobFor(dispatcher, p.trackingNumber);
  expect(j.pickupLocationKnown).toBe(false);
  expect(j.pickupLatitude ?? null, 'no coordinates invented').toBeNull();
  const r = await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name });
  const list = data(r) as any[];
  expect(String(r.body?.message)).toMatch(/^Pickup location unknown: couriers currently inside dispatch zone ZONE_WP_COLOMBO/);
  expect(list.some((c) => c.courierId === c1.id), 'Colombo courier inside the zone').toBe(true);
  for (const id of [cFar.id, cFar2.id]) expect(list.some((c) => c.courierId === id), 'remote couriers are outside the zone').toBe(false);
  for (const c of list) {
    expect(c.distanceKm ?? null, 'no distance from the zone centre').toBeNull();
    expect(c.locationNote).toBe('pickup location unknown: courier is inside zone ZONE_WP_COLOMBO');
  }
  // Auto-dispatch runs every 15 s; an unpinned job must still be waiting for a dispatcher after two rounds.
  await new Promise((res) => setTimeout(res, 32_000));
  expect((await job(j.id)).status).toBe('PENDING_DISPATCH');
});

test('D13: a half or out-of-country pin is refused with a clear 400; nothing is booked', async () => {
  for (const [over, field] of [[{ pickupLatitude: 6.9 }, 'pickup'], [{ pickupLatitude: 51.5072, pickupLongitude: -0.1276 }, 'pickup'],
    [{ deliveryLatitude: 13.0827, deliveryLongitude: 80.2707 }, 'delivery']] as const) {
    const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('bad-pin', { recipientEmail: RECIPIENT_EMAIL ?? customer.email, ...over }) });
    expect(r.status, show(r)).toBe(400);
    expect(String(r.body?.message)).toContain(`${field}Latitude and ${field}Longitude must be given together and lie in Sri Lanka`);
  }
});

test('candidates exclude unavailable couriers and expose no phone numbers', async () => {
  const p = await book(customer, 'cands');
  const j = await jobFor(dispatcher, p.trackingNumber);
  const list = data(await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name })) as any[];
  expect(list.length).toBeGreaterThan(0);
  expect(JSON.stringify(list)).not.toContain('courier-off');
  for (const c of list) expect(c.courierPhone ?? null).toBeNull();
});

test('unavailable courier cannot be assigned', async () => {
  const p = await book(customer, 'offline');
  const j = await jobFor(dispatcher, p.trackingNumber);
  const r = await assign(dispatcher, j.id, ids.off);
  expect([400, 409, 422], show(r)).toContain(r.status);
  expect((await job(j.id)).status).toBe('PENDING_DISPATCH');
});

test('parcel counts as assigned only when the courier accepts', async () => {
  const p = await book(customer, 'accept');
  const j = await jobFor(dispatcher, p.trackingNumber);
  expect((await assign(dispatcher, j.id, ids.c1)).status).toBeLessThan(300);
  expect((await job(j.id)).status).toBe('ASSIGNED_PENDING_ACCEPTANCE');
  await new Promise((r) => setTimeout(r, 2000));
  expect(await parcelStatus(p), 'not assigned before acceptance').toMatch(/created|pending/i);
  const other = await decide(c2, j.id, true);
  expect([403, 409, 400], `another courier cannot accept: ${show(other)}`).toContain(other.status);
  // A courier with a pending offer cannot get a second one.
  const p2 = await book(customer, 'second-offer');
  const j2 = await jobFor(dispatcher, p2.trackingNumber);
  expect([400, 409], 'courier already has a pending offer').toContain((await assign(dispatcher, j2.id, ids.c1)).status);
  expect((await decide(c1, j.id, true)).status).toBeLessThan(300);
  await until('parcel assigned', async () => (/assigned/i.test(await parcelStatus(p)) ? true : undefined));
  const again = await assign(dispatcher, j.id, ids.c2);
  expect([400, 409], `job no longer open: ${show(again)}`).toContain(again.status);
});

test('decline sends the job back to the queue; reassigned to a second courier', async () => {
  const p = await book(customer, 'decline');
  const j = await jobFor(dispatcher, p.trackingNumber);
  expect((await assign(dispatcher, j.id, ids.c2)).status).toBeLessThan(300);
  expect((await decide(c2, j.id, false, 'e2e decline')).status).toBeLessThan(300);
  expect((await job(j.id)).status).toBe('DECLINED');
  expect(await inUnassignedQueue(dispatcher, j.id), 'job back in the queue').toBe(true);
  expect(await parcelStatus(p)).toMatch(/created|pending/i);
  expect((await assign(dispatcher, j.id, ids.c3)).status).toBeLessThan(300);
  expect((await decide(c3, j.id, true)).status).toBeLessThan(300);
  await until('parcel assigned to second courier', async () => (/assigned/i.test(await parcelStatus(p)) ? true : undefined));
});

test('two dispatchers race for one job: exactly one wins, the other gets 409', async () => {
  const p = await book(customer, 'race');
  const j = await jobFor(dispatcher, p.trackingNumber);
  const freshA = await newUser('courier', 'race-a', admin), freshB = await newUser('courier', 'race-b', admin);
  const [a, b] = [(await readyCourier(freshA)).courierId, (await readyCourier(freshB)).courierId];
  const [r1, r2] = await Promise.all([assign(dispatcher, j.id, a), assign(dispatcher2, j.id, b)]);
  const codes = [r1.status, r2.status].sort();
  expect(codes.filter((c) => c < 300).length, `codes ${codes}`).toBe(1);
  const loser = r1.status >= 300 ? r1 : r2;
  // D17 (P3): state conflicts come back as 400 (InvalidDispatchStateException), not 409.
  test.info().annotations.push({ type: 'D17', description: `losing dispatcher -> ${loser.status} ${loser.body?.message}` });
  expect([400, 409], `loser ${show(loser)}`).toContain(loser.status);
  expect((await job(j.id)).status).toBe('ASSIGNED_PENDING_ACCEPTANCE');
});

test('offer expires after its TTL and the job returns to the queue', async () => {
  test.slow();
  const p = await book(customer, 'expire');
  const j = await jobFor(dispatcher, p.trackingNumber);
  const fresh = await newUser('courier', 'expire', admin);
  expect((await assign(dispatcher, j.id, (await readyCourier(fresh)).courierId)).status).toBeLessThan(300);
  const expired = await until('offer expired', async () => ((await job(j.id)).status === 'EXPIRED' ? true : undefined), 110_000, 5_000);
  expect(expired).toBe(true);
  const late = await decide(fresh, j.id, true);
  expect([400, 409], `late acceptance refused: ${show(late)}`).toContain(late.status);
  expect(await inUnassignedQueue(dispatcher, j.id), 'job back in the queue').toBe(true);
});

test('courier directory: DISPATCHER/ADMIN only, numeric rating', async () => {
  for (const a of [dispatcher, admin]) {
    const r = await call('GET', '/api/v1/couriers', { token: a.token, actor: a.name });
    expect(r.status).toBe(200);
    for (const c of data(r) as any[]) {
      expect(typeof c.rating).toBe('number');
    }
    expect((await call('GET', `/api/v1/couriers/${ids.c1}`, { token: a.token, actor: a.name })).status).toBe(200);
  }
  for (const a of [customer, c1, await seed('merchant')]) {
    expect((await call('GET', '/api/v1/couriers', { token: a.token, actor: a.name })).status, a.name).toBe(403);
    expect((await call('GET', `/api/v1/couriers/${ids.c2}`, { token: a.token, actor: a.name })).status, a.name).toBe(403);
  }
  expect((await call('GET', '/api/v1/couriers')).status).toBe(401);
});

test('D42: the courier directory list carries no phone numbers', async () => {
  const lists = await Promise.all([dispatcher, admin].map((a) => call('GET', '/api/v1/couriers', { token: a.token, actor: a.name })));
  const phones = lists.flatMap((r) => (data(r) as any[]).map((c) => c.phone ?? c.phoneNumber ?? null)).filter((p) => p != null);
  // D42 (fixed): phones are need-to-know; only a single courier's entry carries one. Test couriers get no phone
  // (registration does not copy it), so this bites only where existing couriers have one (the Neon data on AWS).
  for (const r of lists) expect(r.status).toBe(200);
  expect(phones.length, `${phones.length} phone numbers in the list`).toBe(0);
});

test('D41: a dispatcher cancel reaches parcel-service; a second cancel is refused', async () => {
  const p = await book(customer, 'd41');
  const job = await jobFor(dispatcher, p.trackingNumber);
  const cancel = await call('POST', `/api/v1/dispatch/jobs/${job.id}/cancel?reason=${encodeURIComponent('e2e: D41 test')}`,
    { token: dispatcher.token, actor: dispatcher.name });
  expect(cancel.status, show(cancel)).toBe(200);
  // parcel-service (the customer's own list) used to keep the parcel CREATED while tracking said cancelled.
  const mine = await until('parcel cancelled in parcel-service', async () => {
    const r = await call('GET', '/api/v1/parcels/customer/me?size=100', { token: customer.token, actor: customer.name });
    const list = data(r).content ?? data(r);
    const it = (list as any[]).find((x) => x.trackingNumber === p.trackingNumber);
    return String(it?.status ?? '').toLowerCase() === 'cancelled' ? it : undefined;
  }, 30_000, 1_000);
  expect(String(mine.status).toLowerCase()).toBe('cancelled');
  const again = await call('POST', `/api/v1/dispatch/jobs/${job.id}/cancel`, { token: dispatcher.token, actor: dispatcher.name });
  expect([400, 409], show(again)).toContain(again.status); // already cancelled
  const t = await call('GET', `/api/v1/tracking/public/${p.trackingNumber}`);
  expect(String(data(t)?.currentStatus ?? data(t)?.status ?? '').toLowerCase(), show(t)).toContain('cancel');
});

test('courier /me and availability: couriers only; idle location is not stored', async () => {
  for (const a of [customer, dispatcher]) expect((await call('GET', '/api/v1/couriers/me', { token: a.token, actor: a.name })).status).toBe(403);
  const off = await call('PUT', '/api/v1/couriers/me/availability', { token: c3.token, actor: c3.name, body: { isAvailable: false } });
  expect(data(off).isAvailable ?? data(off).available).toBe(false);
  const on = await call('PUT', '/api/v1/couriers/me/availability', { token: c3.token, actor: c3.name, body: { isAvailable: true } });
  expect(data(on).isAvailable ?? data(on).available).toBe(true);
  // Idle couriers' positions are neither stored nor shared (privacy by design); see D13 for the dispatch impact.
  const loc = await call('POST', '/api/v1/tracking/couriers/me/location', { token: c3.token, actor: c3.name,
    body: { latitude: 6.91, longitude: 79.85, accuracyMeters: 5, recordedAt: new Date().toISOString() } });
  expect(loc.status).toBe(202);
  expect(loc.body).toEqual({ stored: false, sharedWithParcels: 0 });
});

test('every pricing zone a booking can carry has an active dispatch zone, seeded by migration (no manual step)', async () => {
  // The four codes the booking form and merchant orders map Sri Lanka's 25 districts to (pricing-service V1).
  const bookable = ['ZONE_WP_COLOMBO', 'ZONE_WP_SUBURB', 'ZONE_CP_KANDY', 'ZONE_SP_GALLE'];
  const pricing = (data(await call('GET', '/api/v1/zones')) ?? []) as any[];
  for (const code of bookable) expect(pricing.map((z) => z.code ?? z.zoneCode), `pricing zone ${code}`).toContain(code);
  const zones = data(await call('GET', '/api/v1/dispatch/zones', { token: dispatcher.token, actor: dispatcher.name })) as any[];
  for (const code of bookable) {
    const z = zones.find((x) => x.zoneCode === code);
    expect(z, `dispatch zone ${code}`).toBeTruthy();
    expect(z.isActive ?? z.active, code).not.toBe(false);
    expect(Number(z.radiusKm), code).toBeGreaterThan(0);
    expect(Number(z.centerLatitude), code).toBeGreaterThan(5.8);
    expect(Number(z.centerLatitude), code).toBeLessThan(10);
  }
});

test('dispatch zones: list for dispatcher/courier/admin; create for dispatcher/admin only', async () => {
  for (const a of [dispatcher, c1, admin]) expect((await call('GET', '/api/v1/dispatch/zones', { token: a.token, actor: a.name })).status, a.name).toBe(200);
  for (const a of [customer, c1]) {
    const r = await call('POST', '/api/v1/dispatch/zones', { token: a.token, actor: a.name, body: { zoneCode: 'E2E', zoneName: 'e2e' } });
    expect(r.status, a.name).toBe(403);
  }
});
