import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { describe, dlqTotal, view } from '../../src/journey';
import { assignAndAccept, book, jobFor, readyCourier, status, statusSequence, until, type Parcel } from '../../src/lifecycle';
import { LOCAL, cname, container, queues, redeliverToQueue, sql, waitHealthy } from '../../src/local';

// Phase 5, resilience. Stops and restarts local containers, so it runs in the `disruptive` project after the rest.
test.describe.configure({ mode: 'serial' });
test.skip(!LOCAL, 'stops local containers');

let dispatcher: Actor, customer: Actor, courier: Actor, courierId = '';

test.beforeAll(async () => {
  test.setTimeout(120_000);
  const admin = await seed('admin');
  dispatcher = await seed('dispatcher');
  customer = await newUser('customer', 'resilience');
  courier = await newUser('courier', 'resilience', admin);
  courierId = (await readyCourier(courier)).courierId;
});

const notesFor = async (tn: string) => {
  const r = await call('GET', '/api/v1/notifications?size=100', { token: customer.token, actor: customer.name });
  return ((data(r).content ?? data(r) ?? []) as any[]).filter((n) => n.trackingNumber === tn).map((n) => String(n.notificationType));
};
const count = (xs: string[], x: string) => xs.filter((y) => y === x).length;

async function assigned(label: string): Promise<Parcel> {
  const p = await book(customer, label);
  await assignAndAccept(dispatcher, courier, courierId, p, customer);
  return p;
}

test('notification-service stopped mid-journey: its events wait in the queue and are all processed once, after restart', async () => {
  test.setTimeout(420_000);
  const p = await assigned('res-notif');
  const before = await notesFor(p.trackingNumber);
  try {
    container('stop', cname('notification-service'));
    for (const s of ['picked_up', 'in_transit']) expect((await status(courier, p.id, s)).status).toBeLessThan(300);
    const waiting = await until('events queued for notification-service', async () => {
      const q = queues()['notification.lifecycle.queue'];
      return q && q.messages >= 2 ? q.messages : undefined;
    }, 30_000, 1000);
    test.info().annotations.push({ type: 'queued', description: `${waiting} messages waited in notification.lifecycle.queue` });
  } finally {
    container('start', cname('notification-service'));
  }
  await waitHealthy(cname('notification-service'));
  const after = await until('notifications after restart', async () => {
    const n = await notesFor(p.trackingNumber);
    return n.includes('PARCEL_PICKED_UP') && n.includes('IN_TRANSIT') ? n : undefined;
  }, 90_000, 2000);
  expect(count(after, 'PARCEL_PICKED_UP'), `notifications ${after}`).toBe(1);
  expect(count(after, 'IN_TRANSIT'), `notifications ${after}`).toBe(1);
  expect(after.length).toBe(before.length + 2);
  expect(queues()['notification.lifecycle.queue'].messages).toBe(0);
  expect(dlqTotal()).toBe(0);
});

test('RabbitMQ stopped while booking: the booking is saved, the outbox publishes once the broker is back, one dispatch job', async () => {
  test.setTimeout(480_000);
  let p: Parcel | undefined;
  try {
    container('stop', cname('rabbitmq'));
    p = await book(customer, 'res-rabbit');
    const [[st]] = sql('parcel_db', `select status from outbox_events where aggregate_id='${p.id}' and event_type='PARCEL_CREATED'`);
    expect(st, 'event kept in the outbox while the broker is down').not.toBe('PUBLISHED');
  } finally {
    container('start', cname('rabbitmq'));
  }
  await waitHealthy(cname('rabbitmq'));
  const job = await jobFor(dispatcher, p!.trackingNumber).catch(async () => until('job after broker restart', async () => {
    const r = await call('GET', `/api/v1/dispatch/jobs/tracking/${p!.trackingNumber}`, { token: dispatcher.token, actor: dispatcher.name });
    return r.status === 200 ? data(r) : undefined;
  }, 180_000, 3000));
  expect(job.status).toBe('PENDING_DISPATCH');
  await new Promise((r) => setTimeout(r, 10_000)); // let any retried publish arrive
  expect(sql('dispatcherdb', `select count(*) from dispatch_jobs where tracking_number='${p!.trackingNumber}'`)[0][0], 'exactly one job').toBe('1');
  expect(sql('parcel_db', `select status from outbox_events where aggregate_id='${p!.id}' and event_type='PARCEL_CREATED'`)[0][0]).toBe('PUBLISHED');
  expect(dlqTotal()).toBe(0);
});

test('parcel-service restarted during a courier status update: status ends correct and the same in parcel, tracking and dispatch', async () => {
  test.setTimeout(420_000);
  const p = await assigned('res-parcel');
  let first = 0;
  try {
    const update = status(courier, p.id, 'picked_up');
    await new Promise((r) => setTimeout(r, 50));
    container('stop', cname('parcel-service'));
    first = (await update).status;
  } finally {
    container('start', cname('parcel-service'));
  }
  await waitHealthy(cname('parcel-service'));
  // A courier whose update failed simply sends it again; one that succeeded may resend it too.
  const retry = await status(courier, p.id, 'picked_up');
  test.info().annotations.push({ type: 'restart', description: `update during stop -> ${first}; resend -> ${retry.status}` });
  expect([200, 409], show(retry)).toContain(retry.status);
  const v = await until('consistent after restart', async () => {
    const x = await view(p.trackingNumber, p.id, customer, dispatcher);
    return x.parcel === 'picked_up' && x.tracking === 'picked_up' && x.job === 'IN_PROGRESS' ? x : undefined;
  }, 90_000, 2000);
  const t = data(await call('GET', `/api/v1/tracking/${p.trackingNumber}`, { token: customer.token, actor: customer.name }));
  const { raw } = statusSequence(t.timeline ?? []);
  expect(raw.filter((s) => s === 'picked_up').length, `timeline ${raw}`).toBe(1);
  expect(count(v.notifications, 'PARCEL_PICKED_UP'), describe(v)).toBe(1);
  expect(dlqTotal()).toBe(0);
});

test('the same event delivered twice: no second job, notification or timeline entry', async () => {
  test.setTimeout(240_000);
  const p = await assigned('res-dup');
  expect((await status(courier, p.id, 'picked_up')).status).toBeLessThan(300);
  const before = await until('picked-up seen everywhere', async () => {
    const x = await view(p.trackingNumber, p.id, customer, dispatcher);
    return x.tracking === 'picked_up' && x.notifications.includes('PARCEL_PICKED_UP') ? x : undefined;
  }, 60_000, 1000);
  const event = (type: string) => JSON.parse(sql('parcel_db', `select payload from outbox_events where aggregate_id='${p.id}' and event_type='${type}' order by created_at limit 1`)[0][0]);
  const created = event('PARCEL_CREATED'), pickedUp = event('PARCEL_PICKED_UP');
  for (const q of ['dispatch.parcel-created.queue', 'notification.lifecycle.queue', 'tracking.lifecycle.queue']) await redeliverToQueue(q, created);
  for (const q of ['dispatch.parcel-status.queue', 'notification.lifecycle.queue', 'tracking.lifecycle.queue']) await redeliverToQueue(q, pickedUp);
  await until('redelivered events consumed', async () => {
    const q = queues();
    return ['dispatch.parcel-created.queue', 'dispatch.parcel-status.queue', 'notification.lifecycle.queue', 'tracking.lifecycle.queue']
      .every((n) => q[n].messages === 0) ? true : undefined;
  }, 30_000, 1000);
  await new Promise((r) => setTimeout(r, 3000));
  const after = await view(p.trackingNumber, p.id, customer, dispatcher);
  expect(sql('dispatcherdb', `select count(*) from dispatch_jobs where tracking_number='${p.trackingNumber}'`)[0][0], 'one job').toBe('1');
  expect(after.notifications.sort(), 'no extra notifications').toEqual(before.notifications.sort());
  expect(after.timeline, 'no extra timeline entries').toEqual(before.timeline);
  expect([after.parcel, after.job, after.tracking]).toEqual(['picked_up', 'IN_PROGRESS', 'picked_up']);
  expect(dlqTotal(), 'duplicates are dropped, not dead-lettered').toBe(0);
  // Webhooks: a replayed parcel event sends no second webhook (journey 2, D22 test).
});
