import { expect, test } from '@playwright/test';
import { call } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { book, jobFor, readyCourier, until } from '../../src/lifecycle';
import { COURIER_CONTEXT, courierAccept, rolePage, shot, uiLogin } from '../../src/ui';

// D28 (P1): the courier UI posts {decision:'ACCEPT'|'DECLINE'}; dispatch-service requires {accept:true|false}.
// Expected to fail until the contract matches; it then passes and Playwright reports it as unexpectedly passing.
test.fail('UI: a courier can accept an offer from My Deliveries (D28)', async ({ browser }) => {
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
    await until('job accepted', async () => ((await jobFor(dispatcher, p.trackingNumber)).status === 'ACCEPTED' ? true : undefined));
  } finally { await rp.close(); }
});
