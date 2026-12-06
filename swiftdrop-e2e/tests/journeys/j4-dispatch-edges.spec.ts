import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { book, deliver, inUnassignedQueue, jobFor, readyCourier, status, until } from '../../src/lifecycle';
import { Journey, describe, view } from '../../src/journey';

test.describe.configure({ mode: 'serial' });
const J = new Journey('j4-dispatch-edges', 'Journey 4: dispatch edge cases');
test.afterAll(() => J.save());

test('journey 4: decline, expiry, race, unavailable courier', async () => {
  test.setTimeout(400_000);
  const admin = await seed('admin');
  const d1 = await newUser('dispatcher', 'j4-a', admin), d2 = await newUser('dispatcher', 'j4-b', admin);
  const customer = await newUser('customer', 'j4');
  const [c1, c2, c3, c4, off] = await Promise.all(['c1', 'c2', 'c3', 'c4', 'off'].map((l) => newUser('courier', `j4-${l}`, admin)));
  const id: Record<string, string> = {};
  for (const [k, c] of Object.entries({ c1, c2, c3, c4, off })) id[k] = (await readyCourier(c as Actor)).courierId;
  await call('PUT', '/api/v1/couriers/me/availability', { token: off.token, actor: off.name, body: { isAvailable: false } });
  const assign = (d: Actor, jobId: string, courierId: string) => call('POST', `/api/v1/dispatch/jobs/${jobId}/assign`, { token: d.token, actor: d.name, body: { courierId } });
  const decide = (c: Actor, jobId: string, accept: boolean) => call('POST', `/api/v1/dispatch/courier/jobs/${jobId}/decision`, { token: c.token, actor: c.name, body: { accept, reason: accept ? undefined : 'e2e: vehicle full' } });
  const jobStatus = async (jobId: string) => data(await call('GET', `/api/v1/dispatch/jobs/${jobId}`, { token: d1.token, actor: d1.name })).status;
  const inQueue = (jobId: string) => inUnassignedQueue(d1, jobId);

  const p = await book(customer, 'j4-decline');
  const j = await jobFor(d1, p.trackingNumber);
  await J.step('dispatcher', 'assign courier 1', 'offer pending', async () => {
    expect((await assign(d1, j.id, id.c1)).status).toBeLessThan(300);
    return { actual: `job ${await jobStatus(j.id)}`, services: ['dispatch'] };
  });
  await J.step('courier 1', 'decline with a reason', 'job DECLINED and back in the queue; parcel still created', async () => {
    expect((await decide(c1, j.id, false)).status).toBeLessThan(300);
    expect(await inQueue(j.id)).toBe(true);
    const v = await view(p.trackingNumber, p.id, customer, d1);
    expect(v.parcel).toBe('created');
    return { actual: `${describe(v)}; in queue`, services: ['dispatch', 'parcel', 'tracking'] };
  });
  await J.step('dispatcher', 'reassign to courier 2, who accepts', 'parcel assigned to courier 2', async () => {
    expect((await assign(d1, j.id, id.c2)).status).toBeLessThan(300);
    expect((await decide(c2, j.id, true)).status).toBeLessThan(300);
    const v = await until('assigned', async () => { const x = await view(p.trackingNumber, p.id, customer, d1); return x.parcel === 'assigned' ? x : undefined; });
    const mine = data(await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: c2.token, actor: c2.name }));
    expect(JSON.stringify(mine)).toContain(p.id);
    const notMine = data(await call('GET', '/api/v1/parcels/me/assigned-deliveries', { token: c1.token, actor: c1.name }));
    expect(JSON.stringify(notMine)).not.toContain(p.id);
    return { actual: `${describe(v)}; on courier 2's list, not courier 1's`, services: ['dispatch', 'parcel', 'tracking', 'notification'] };
  });
  await J.step('courier 2', 'carry it to out_for_delivery', 'out_for_delivery', async () => {
    for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect((await status(c2, p.id, s)).status).toBeLessThan(300);
    return { actual: (await view(p.trackingNumber, p.id, customer, d1)).parcel, services: ['parcel'] };
  });
  await J.step('courier 2', 'complete delivery with the emailed OTP and a photo', 'DELIVERED', async () => {
    const res = await deliver(c2, p, customer.email);
    const v = await until('delivered', async () => { const x = await view(p.trackingNumber, p.id, customer, d1); return x.parcel === 'delivered' ? x : undefined; });
    return { actual: `code emailed to ${res.receipt.destinationMasked}; ${describe(v)}`, services: ['parcel', 'mailpit', 'tracking'] };
  });

  const pe = await book(customer, 'j4-expire');
  const je = await jobFor(d1, pe.trackingNumber);
  await J.step('dispatcher', 'offer to courier 3, who never answers', 'offer expires after 60 s (15 s sweep); job back in the queue', async () => {
    expect((await assign(d1, je.id, id.c3)).status).toBeLessThan(300);
    const t0 = Date.now();
    await until('expired', async () => ((await jobStatus(je.id)) === 'EXPIRED' ? true : undefined), 120_000, 3_000);
    const late = await decide(c3, je.id, true);
    expect(late.status).toBeGreaterThanOrEqual(400);
    expect(await inQueue(je.id)).toBe(true);
    return { actual: `EXPIRED after ${Math.round((Date.now() - t0) / 1000)} s; late accept -> ${late.status}; back in queue`, services: ['dispatch'] };
  });

  const pr = await book(customer, 'j4-race');
  const jr = await jobFor(d1, pr.trackingNumber);
  await J.step('2 dispatchers', 'assign the same job at the same moment', 'one wins, the other gets 409', async () => {
    const [a, b] = await Promise.all([assign(d1, jr.id, id.c3), assign(d2, jr.id, id.c4)]);
    const codes = [a.status, b.status].sort();
    expect(codes.filter((c) => c < 300).length).toBe(1);
    const loser = a.status >= 300 ? a : b;
    expect([400, 409]).toContain(loser.status);
    return { actual: `codes ${codes.join(', ')}: "${loser.body?.message}"`, services: ['dispatch'], defect: loser.status === 409 ? undefined : 'D17' };
  });

  const pu = await book(customer, 'j4-off');
  const ju = await jobFor(d1, pu.trackingNumber);
  await J.step('dispatcher', 'assign an unavailable courier', 'refused; job stays in the queue', async () => {
    const cands = data(await call('GET', `/api/v1/dispatch/jobs/${ju.id}/candidates`, { token: d1.token, actor: d1.name })) as any[];
    expect(cands.some((c) => c.courierId === id.off || String(c.courierName).includes('j4-off'))).toBe(false);
    const r = await assign(d1, ju.id, id.off);
    expect([400, 409, 422], show(r)).toContain(r.status);
    expect(await jobStatus(ju.id)).toBe('PENDING_DISPATCH');
    return { actual: `not a candidate; assign -> ${r.status} "${r.body?.message}"`, services: ['dispatch', 'courier'] };
  });
});
