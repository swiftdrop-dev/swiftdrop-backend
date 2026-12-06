import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { apiOrder, approvedMerchant } from '../../src/fixtures';
import { assignAndAccept, book, readyCourier, status, until, type Parcel } from '../../src/lifecycle';
import { startReceiver, signatureValid } from '../../src/webhook-receiver';
import { Journey, describe, view } from '../../src/journey';

test.describe.configure({ mode: 'serial' });

const J = new Journey('j3-failure', 'Journey 3: failure path (customer parcel and merchant order)');
let rx: Awaited<ReturnType<typeof startReceiver>>;
test.beforeAll(async () => { rx = await startReceiver(18992, { keepAliveMs: 300_000 }); });
test.afterAll(async () => { await rx?.close(); J.save(); });

test('journey 3: out for delivery -> failed with a reason -> retry -> returned', async () => {
  const admin = await seed('admin'), dispatcher = await newUser('dispatcher', 'j3', admin);
  const customer = await newUser('customer', 'j3');
  const courier = await newUser('courier', 'j3', admin);
  const { courierId } = await readyCourier(courier);
  const m = await approvedMerchant('j3', admin, rx.url);
  const kpis = async () => data(await call('GET', '/api/v1/reports/dashboard-kpis', { token: admin.token, actor: admin.name }));
  const k0 = await kpis();
  let p: Parcel, mp: Parcel;

  await J.step('customer + merchant', 'book one customer parcel and one API order', 'both CREATED', async () => {
    p = await book(customer, 'j3');
    const o = await apiOrder(m.apiKey, 'j3');
    mp = { id: o.parcelId, trackingNumber: o.trackingNumber };
    return { actual: `${p.trackingNumber}, ${mp.trackingNumber}`, services: ['parcel', 'merchant'] };
  });
  await J.step('dispatcher + courier', 'assign both to one courier, who accepts', 'both assigned', async () => {
    await assignAndAccept(dispatcher, courier, courierId, p, customer);
    await assignAndAccept(dispatcher, courier, courierId, mp, admin);
    return { actual: 'both parcels assigned', services: ['dispatch', 'parcel'] };
  });
  await J.step('courier', 'picked_up -> in_transit -> out_for_delivery (both)', 'both out_for_delivery', async () => {
    for (const x of [p, mp]) for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect((await status(courier, x.id, s)).status).toBeLessThan(300);
    const v = await until('ofd', async () => { const x = await view(p.trackingNumber, p.id, customer, dispatcher); return x.tracking === 'out_for_delivery' ? x : undefined; });
    return { actual: describe(v), services: ['parcel', 'tracking', 'notification'] };
  });
  await J.step('courier', 'mark failed without a reason', 'refused with 400, status unchanged', async () => {
    const r = await status(courier, p.id, 'failed');
    expect([400, 409], show(r)).toContain(r.status);
    const v = await view(p.trackingNumber, p.id, customer, dispatcher);
    expect(v.parcel).toBe('out_for_delivery');
    return { actual: `${r.status} "${r.body?.message}"; parcel still ${v.parcel}`, services: ['parcel'], defect: r.status === 409 ? 'D17' : undefined };
  });
  await J.step('courier', 'mark both failed: "Recipient not available"', 'parcel failed; tracking failed; DELIVERY_FAILED notification; PARCEL_DELIVERY_FAILED webhook', async () => {
    for (const x of [p, mp]) expect((await status(courier, x.id, 'failed', 'Recipient not available')).status).toBeLessThan(300);
    const v = await until('failed fan-out', async () => { const x = await view(p.trackingNumber, p.id, customer, dispatcher); return /failed/.test(x.tracking) && x.notifications.includes('DELIVERY_FAILED') ? x : undefined; });
    expect(v.parcel).toBe('failed');
    const h = await until('failure webhook', async () => rx.hooks.find((x) => x.body?.trackingNumber === mp.trackingNumber && x.body?.eventType === 'PARCEL_DELIVERY_FAILED'), 30_000);
    expect(signatureValid(h, m.secret)).toBe(true);
    const reason = JSON.stringify(h.body.data);
    const t = data(await call('GET', `/api/v1/tracking/${p.trackingNumber}`, { token: customer.token, actor: customer.name }));
    const shown = JSON.stringify(t.timeline.at(-1));
    return { actual: `${describe(v)}; webhook signed, reason in payload: ${reason.includes('Recipient not available')}; reason on timeline: ${shown.includes('Recipient not available')}`, services: ['parcel', 'dispatch', 'tracking', 'notification', 'merchant (webhook)'] };
  });
  await J.step('admin', 'reports count the failure', 'failedDeliveries +2 (at least)', async () => {
    const k = await until('kpi failure', async () => { const x = await kpis(); return x.failedDeliveries >= k0.failedDeliveries + 2 ? x : undefined; });
    return { actual: `failedDeliveries ${k0.failedDeliveries} -> ${k.failedDeliveries}`, services: ['reporting', 'parcel'] };
  });
  await J.step('dispatcher', 'try to reassign the failed job to another courier', 'supported, or a clear refusal', async () => {
    const j = data(await call('GET', `/api/v1/dispatch/jobs/tracking/${p.trackingNumber}`, { token: dispatcher.token, actor: dispatcher.name }));
    const other = await newUser('courier', 'j3-b', admin);
    const r = await call('POST', `/api/v1/dispatch/jobs/${j.id}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId: (await readyCourier(other)).courierId } });
    return { actual: `job ${j.status}; reassign -> ${r.status} ${r.body?.message ?? ''}`, services: ['dispatch'] };
  });
  await J.step('courier', 'retry: failed -> out_for_delivery again', 'allowed; tracking and notification follow', async () => {
    expect((await status(courier, p.id, 'out_for_delivery')).status).toBeLessThan(300);
    const v = await until('retry', async () => { const x = await view(p.trackingNumber, p.id, customer, dispatcher); return x.tracking === 'out_for_delivery' ? x : undefined; });
    return { actual: describe(v), services: ['parcel', 'tracking', 'notification'] };
  });
  await J.step('courier', 'second failure, then return to sender', 'returned is terminal; further changes refused', async () => {
    expect((await status(courier, p.id, 'failed', 'Address not found')).status).toBeLessThan(300);
    expect((await status(courier, p.id, 'returned')).status).toBeLessThan(300);
    const after = await status(courier, p.id, 'out_for_delivery');
    expect(after.status).toBeGreaterThanOrEqual(400);
    const v = await until('returned', async () => { const x = await view(p.trackingNumber, p.id, customer, dispatcher); return x.tracking === 'returned' ? x : undefined; });
    return { actual: `${describe(v)}; change after return -> ${after.status}`, services: ['parcel', 'dispatch', 'tracking', 'notification'] };
  });
});
