import { expect, test } from '@playwright/test';
import { call } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { book, jobFor, readyCourier, until } from '../../src/lifecycle';
import { COURIER_CONTEXT, courierAccept, rolePage, shot, uiLogin } from '../../src/ui';

// D28: the courier UI must send dispatch-service's {accept: true|false}; it used to post {decision: 'ACCEPT'} and got 400.
test('UI: a courier can accept an offer from My Deliveries (D28)', async ({ browser }) => {
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  const customer = await newUser('customer', 'ui-d28'), courier = await newUser('courier', 'ui-d28', admin);
  const { courierId } = await readyCourier(courier);
  const p = await book(customer, 'ui-d28');
  const job = await jobFor(dispatcher, p.trackingNumber);
  const a = await call('POST', `/api/v1/dispatch/jobs/${job.id}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId } });
  expect(a.status).toBe(200);
  const rp = await rolePage(browser, 'ui-d28-courier', { context: COURIER_CONTEXT });
  try {
    await uiLogin(rp.page, courier);
    const res = await courierAccept(rp.page, p.trackingNumber);
    await shot(rp.page, 'ui-d28-after-accept');
    expect(res.status, res.body).toBeLessThan(300);
    expect(res.sent).toEqual({ accept: true });
    await until('job accepted', async () => ((await jobFor(dispatcher, p.trackingNumber)).status === 'ACCEPTED' ? true : undefined));
    expect(rp.problems, 'no failed requests or console errors').toEqual([]);
  } finally { await rp.close(); }
});

test('UI: a courier can decline an offer; the job goes back to the queue (D28)', async ({ browser }) => {
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  const customer = await newUser('customer', 'ui-d28-d'), courier = await newUser('courier', 'ui-d28-d', admin);
  const { courierId } = await readyCourier(courier);
  const p = await book(customer, 'ui-d28-decline');
  const job = await jobFor(dispatcher, p.trackingNumber);
  expect((await call('POST', `/api/v1/dispatch/jobs/${job.id}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId } })).status).toBe(200);
  const rp = await rolePage(browser, 'ui-d28-decline-courier', { context: COURIER_CONTEXT });
  try {
    await uiLogin(rp.page, courier);
    const res = await courierAccept(rp.page, p.trackingNumber, 'Decline');
    await shot(rp.page, 'ui-d28-after-decline');
    expect(res.status, res.body).toBeLessThan(300);
    expect(res.sent.accept).toBe(false);
    expect(res.sent).not.toHaveProperty('decision');
    await until('job back in the queue', async () => (['DECLINED', 'PENDING_DISPATCH'].includes((await jobFor(dispatcher, p.trackingNumber)).status) ? true : undefined));
    expect(rp.problems).toEqual([]);
  } finally { await rp.close(); }
});
