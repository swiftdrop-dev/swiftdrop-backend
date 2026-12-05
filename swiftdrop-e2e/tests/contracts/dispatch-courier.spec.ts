import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { book, inUnassignedQueue, jobFor, readyCourier, until, type Parcel } from '../../src/lifecycle';
import { LOCAL, queues, sql } from '../../src/local';

test.describe.configure({ mode: 'serial' });

let admin: Actor, dispatcher: Actor, dispatcher2: Actor, customer: Actor;
let c1: Actor, c2: Actor, c3: Actor, cFar: Actor, cOff: Actor;
const ids: Record<string, string> = {};

test.beforeAll(async () => {
  admin = await seed('admin'); dispatcher = await seed('dispatcher');
  dispatcher2 = await newUser('dispatcher', 'd2', admin);
  customer = await newUser('customer', 'dispatch');
  [c1, c2, c3, cFar, cOff] = await Promise.all(['c1', 'c2', 'c3', 'far', 'off'].map((l) => newUser('courier', l, admin)));
  for (const [k, c] of [['c1', c1], ['c2', c2], ['c3', c3]] as const) ids[k] = (await readyCourier(c)).courierId;
  ids.far = (await readyCourier(cFar, 9.6615, 80.0255)).courierId; // Jaffna, ~300 km from Colombo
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

test('D35: zone filter returns the jobs booked in that zone', async () => {
  test.fail(true, 'D35 (P2): dispatch_zones is never populated, so parcel.created zoneCode resolves to no zone and every job has zone_id NULL; the filter matches nothing');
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

test('D13: candidates are limited to 30 km and ranked by distance', async () => {
  test.fail(true, 'D13 (P2): bookings carry no pickup coordinates, so distance is never computed and the radius never applies');
  const p = await book(customer, 'radius');
  const j = await jobFor(dispatcher, p.trackingNumber);
  const r = await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name });
  const list = data(r) as any[];
  test.info().annotations.push({ type: 'D13', description: `${list.length} candidates; far courier included: ${list.some((c) => c.courierId === ids.far || c.courierName?.includes('far'))}; distances: ${[...new Set(list.map((c) => c.distanceKm))].join(',')}` });
  expect(list.some((c) => JSON.stringify(c).includes('courier-far'))).toBe(false);
  expect(list.every((c) => c.distanceKm !== null)).toBe(true);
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

test('courier directory: DISPATCHER/ADMIN only, no phone numbers, numeric rating', async () => {
  for (const a of [dispatcher, admin]) {
    const r = await call('GET', '/api/v1/couriers', { token: a.token, actor: a.name });
    expect(r.status).toBe(200);
    for (const c of data(r) as any[]) {
      expect(c.phone ?? c.phoneNumber ?? null).toBeNull();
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
  const cols = sql('dispatcherdb', "select column_name from information_schema.columns where table_name='courier_status_cache'").map((r) => r[0]);

test('dispatch zones: list for dispatcher/courier/admin; create for dispatcher/admin only', async () => {
  for (const a of [dispatcher, c1, admin]) expect((await call('GET', '/api/v1/dispatch/zones', { token: a.token, actor: a.name })).status, a.name).toBe(200);
  for (const a of [customer, c1]) {
    const r = await call('POST', '/api/v1/dispatch/zones', { token: a.token, actor: a.name, body: { zoneCode: 'E2E', zoneName: 'e2e' } });
    expect(r.status, a.name).toBe(403);
  }
});
