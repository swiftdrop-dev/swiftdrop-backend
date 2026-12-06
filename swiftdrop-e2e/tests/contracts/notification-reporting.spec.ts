import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { assignAndAccept, book, readyCourier, status, until } from '../../src/lifecycle';

test.describe.configure({ mode: 'serial' });

const list = async (a: Actor) => {
  const r = await call('GET', '/api/v1/notifications?size=100', { token: a.token, actor: a.name });
  expect(r.status, show(r)).toBe(200);
  const d = data(r); return (d.content ?? d) as any[];
};
const unread = async (a: Actor) => {
  const d = data(await call('GET', '/api/v1/notifications/unread-count', { token: a.token, actor: a.name }));
  return Number(d.count ?? d.unreadCount ?? d);
};

test.describe('notification-service', () => {
  let admin: Actor, dispatcher: Actor, alice: Actor, bob: Actor, courier: Actor;
  test.beforeAll(async () => {
    admin = await seed('admin'); dispatcher = await seed('dispatcher');
    alice = await newUser('customer', 'notif-alice'); bob = await newUser('customer', 'notif-bob');
    courier = await newUser('courier', 'notif', admin);
  });

  test('one notification per status change, addressed to the sender only, with a Track link the page can read', async () => {
    const p = await book(alice, 'notif');
    const { courierId } = await readyCourier(courier);
    await assignAndAccept(dispatcher, courier, courierId, p, alice);
    await status(courier, p.id, 'picked_up');
    await status(courier, p.id, 'in_transit');
    const want = ['BOOKING_CONFIRMED', 'COURIER_ASSIGNED', 'PARCEL_PICKED_UP', 'IN_TRANSIT'];
    const mine = await until('notifications', async () => {
      const n = (await list(alice)).filter((x) => x.trackingNumber === p.trackingNumber);
      return want.every((t) => n.some((x) => x.notificationType === t)) ? n : undefined;
    }, 30_000);
    for (const t of want) expect(mine.filter((x) => x.notificationType === t).length, `exactly one ${t}`).toBe(1);
    for (const x of mine) expect(x.recipientId).toBe(alice.id);
    expect((await list(bob)).some((x) => x.trackingNumber === p.trackingNumber), 'other customer sees none').toBe(false);
    // The UI builds `/track?q=<trackingNumber>` and PublicTracking reads `q` (verified in source); the number must resolve.
    const pub = await call('GET', `/api/v1/tracking/public/${encodeURIComponent(mine[0].trackingNumber)}`);
    expect(pub.status, show(pub)).toBe(200);
  });

  test('unread count, mark one read, mark all read; another user cannot mark mine', async () => {
    const before = await unread(alice);
    expect(before).toBeGreaterThanOrEqual(4);
    const [first] = (await list(alice)).filter((x) => !x.isRead && !x.read);
    expect((await call('PATCH', `/api/v1/notifications/${first.id}/read`, { token: bob.token, actor: bob.name })).status).toBeGreaterThanOrEqual(403);
    expect(await unread(alice)).toBe(before);
    expect((await call('PATCH', `/api/v1/notifications/${first.id}/read`, { token: alice.token, actor: alice.name })).status).toBeLessThan(300);
    expect(await unread(alice)).toBe(before - 1);
    const bobBefore = await unread(bob);
    const all = await call('POST', '/api/v1/notifications/mark-all-read', { token: alice.token, actor: alice.name });
    expect(all.status, show(all)).toBeLessThan(300);
    expect(await unread(alice)).toBe(0);
    expect(await unread(bob), "mark-all-read touches only the caller's").toBe(bobBefore);
    expect((await call('GET', '/api/v1/notifications')).status).toBe(401);
    expect((await call('GET', '/api/v1/notifications/00000000-0000-0000-0000-000000000000', { token: alice.token, actor: alice.name })).status).toBe(404);
  });
});

test.describe('reporting-service', () => {
  test('KPIs and status distribution move with the data created', async () => {
    const admin = await seed('admin');
    const kpis = async () => data(await call('GET', '/api/v1/reports/dashboard-kpis', { token: admin.token, actor: admin.name }));
    const before = await kpis();
    expect(before.isPartial).toBe(false);
    const c = await newUser('customer', 'report');
    for (let i = 0; i < 3; i++) await book(c, `report-${i}`);
    const after = await until('kpis updated', async () => {
      const k = await kpis(); return k.totalParcels >= before.totalParcels + 3 ? k : undefined;
    });
    // Other spec files book in parallel, so the counts can only be bounded from below here; run this file alone
    // (`npx playwright test notification-reporting`) for exact deltas.
    expect(after.totalParcels).toBeGreaterThanOrEqual(before.totalParcels + 3);
    expect(after.pendingParcels).toBeGreaterThanOrEqual(before.pendingParcels + 3);
    expect(after.registeredCustomers).toBeGreaterThanOrEqual(before.registeredCustomers + 1);
    if (process.env.E2E_EXCLUSIVE === '1') expect(after.totalParcels).toBe(before.totalParcels + 3);
    const dist = data(await call('GET', '/api/v1/reports/status-distribution', { token: admin.token, actor: admin.name }));
    expect(dist.total).toBeGreaterThanOrEqual(after.totalParcels);
  });

  test('D18: status-distribution buckets add up to the total', async () => {
    test.fail(true, 'D18 (P3): assigned parcels are counted in both "In Transit" (parcel-service) and "Assigned" (dispatch)');
    const admin = await seed('admin'), dispatcher = await seed('dispatcher');
    // The double count needs a parcel that is assigned right now; on an empty database (CI) there may be none, so
    // make one instead of relying on what earlier runs left behind.
    const customer = await newUser('customer', 'd18'), courier = await newUser('courier', 'd18', admin);
    const { courierId } = await readyCourier(courier);
    await assignAndAccept(dispatcher, courier, courierId, await book(customer, 'd18'), customer);
    const dist = data(await call('GET', '/api/v1/reports/status-distribution', { token: admin.token, actor: admin.name }));
    const sum = dist.distribution.reduce((s: number, x: any) => s + x.count, 0);
    test.info().annotations.push({ type: 'D18', description: `buckets sum ${sum} vs total ${dist.total}` });
    expect(sum).toBe(dist.total);
  });

  test('reports are ADMIN/DISPATCHER only; merchant-volume is ADMIN only', async () => {
    const [admin, dispatcher, customer, courier, merchant] = await Promise.all(
      (['admin', 'dispatcher', 'customer', 'courier', 'merchant'] as const).map((r) => seed(r)));
    const paths = ['dashboard-kpis', 'parcel-volume', 'status-distribution', 'delivery-performance', 'courier-performance'];
    for (const p of paths) {
      for (const a of [admin, dispatcher]) expect((await call('GET', `/api/v1/reports/${p}`, { token: a.token, actor: a.name })).status, `${a.role} ${p}`).toBe(200);
      for (const a of [customer, courier, merchant]) expect((await call('GET', `/api/v1/reports/${p}`, { token: a.token, actor: a.name })).status, `${a.role} ${p}`).toBe(403);
      expect((await call('GET', `/api/v1/reports/${p}`)).status).toBe(401);
    }
    expect((await call('GET', '/api/v1/reports/merchant-volume', { token: admin.token, actor: admin.name })).status).toBe(200);
    for (const a of [dispatcher, customer, courier, merchant]) {
      expect((await call('GET', '/api/v1/reports/merchant-volume', { token: a.token, actor: a.name })).status, a.role).toBe(403);
    }
  });
});
