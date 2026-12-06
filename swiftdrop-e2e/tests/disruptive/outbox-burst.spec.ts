import { expect, test } from '@playwright/test';
import { call, data } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { tag } from '../../src/env';
import { dlqTotal } from '../../src/journey';
import { book, jobFor, readyCourier, until } from '../../src/lifecycle';
import { LOCAL, queueDispatchOutboxFiller, sql } from '../../src/local';

// D39: a burst in dispatch-service's outbox (e.g. a bulk cancel) must not hold back a live event. Before the fix the
// outbox sent 50 events per 5-second cycle, so 600 queued events delayed an assignment by about a minute.
test('D39: an assignment reaches parcel-service within seconds even behind a 600-event outbox burst', async () => {
  test.skip(!LOCAL, 'writes filler events into the local outbox');
  test.setTimeout(180_000);
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  const customer = await newUser('customer', 'd39');
  const courier = await newUser('courier', 'd39', admin);
  await readyCourier(courier);
  const p = await book(customer, 'd39');
  const job = await jobFor(dispatcher, p.trackingNumber);
  const label = tag('d39-burst');

  queueDispatchOutboxFiller(600, label);
  const a = await call('POST', `/api/v1/dispatch/jobs/${job.id}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId: courier.id, dispatcherNotes: tag('assign') } });
  expect(a.status).toBeLessThan(300);
  const d = await call('POST', `/api/v1/dispatch/courier/jobs/${job.id}/decision`, { token: courier.token, actor: courier.name, body: { accept: true } });
  expect(d.status).toBeLessThan(300);
  const t0 = Date.now();
  await until('parcel assigned behind the burst', async () => {
    const r = await call('GET', `/api/v1/parcels/${p.id}`, { token: customer.token, actor: customer.name });
    return /assigned/i.test(String(data(r)?.status)) ? true : undefined;
  }, 60_000, 250);
  const secs = (Date.now() - t0) / 1000;
  test.info().annotations.push({ type: 'D39', description: `assignment reached parcel-service ${secs.toFixed(1)} s after acceptance, behind 600 queued events` });
  // One cycle drains up to 500, so the live event goes out in the next one (5 s later), not after 12 cycles.
  expect(secs, 'assignment delay behind a 600-event burst').toBeLessThan(12);

  await until('filler published', async () => (sql('dispatcherdb', `select count(*) from outbox_events where aggregate_id like '${label}-%' and status <> 'PUBLISHED'`)[0][0] === '0' ? true : undefined), 60_000, 1000);
  await new Promise((r) => setTimeout(r, 3000));
  expect(dlqTotal(), 'filler ignored by tracking, nothing dead-lettered').toBe(0);
});
