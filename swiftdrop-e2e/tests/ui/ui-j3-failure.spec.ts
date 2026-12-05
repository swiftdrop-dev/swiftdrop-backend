import { expect, test } from '@playwright/test';
import { newUser, seed } from '../../src/actors';
import { describe, Journey, view } from '../../src/journey';
import { acceptViaApi, book, readyCourier, until } from '../../src/lifecycle';
import { COURIER_CONTEXT, courierAccept, courierQueueShows, courierStatus, dispatcherAssign, rolePage, rowBadge, settle, shot, timelineState, uiLogin, visibleMockMarkers } from '../../src/ui';
import { tag } from '../../src/env';

// UI journey 3: the courier reports a failed delivery in the browser, the customer sees it, the courier retries.
test('UI journey 3: failed delivery reported, seen by the customer, retried', async ({ browser }) => {
  test.setTimeout(300_000);
  const j = new Journey('ui-j3-failure', 'UI journey 3: failure path in the browser');
  const admin = await seed('admin'), dispatcherApi = await seed('dispatcher');
  const customer = await newUser('customer', 'ui-j3'), courierApi = await newUser('courier', 'ui-j3', admin);
  await readyCourier(courierApi);
  const p = await book(customer, 'ui-j3');
  const tn = p.trackingNumber, reason = 'Recipient not at home (e2e)';
  const cust = await rolePage(browser, 'ui-j3-customer');
  const disp = await rolePage(browser, 'ui-j3-dispatcher');
  const cour = await rolePage(browser, 'ui-j3-courier', { context: COURIER_CONTEXT });
  try {
    await j.step('customer', 'sign in and open the parcel in My Parcels (booked via API)', 'live tracking on', async () => {
      await uiLogin(cust.page, customer);
      await cust.page.goto('/customer/parcels');
      await cust.page.locator('tr', { hasText: tn }).getByRole('button', { name: 'Track' }).click();
      await expect(cust.page.getByText('Live updates on')).toBeVisible({ timeout: 20_000 });
      return { actual: `${tn} open, stream live`, services: ['frontend', 'parcel', 'tracking (SSE)'] };
    });

    await j.step('dispatcher + courier', 'assign in the UI; courier accepts and marks Picked Up in the UI', 'parcel picked_up', async () => {
      // Own dispatcher account: the seed one is signed in from other parallel browsers (5 live streams per user).
      await uiLogin(disp.page, await newUser('dispatcher', 'ui-j3', admin));
      await dispatcherAssign(disp.page, tn, tag('courier-ui-j3'));
      await uiLogin(cour.page, courierApi);
      const res = await courierAccept(cour.page, tn);
      let defect: string | undefined;
      if (res.status >= 400) { defect = 'D28'; cour.problems.splice(0, cour.problems.length, ...cour.problems.filter((x) => !/\/decision/.test(x))); await acceptViaApi(courierApi, dispatcherApi, tn); }
      await courierQueueShows(cour.page, tn);
      await courierStatus(cour.page, tn, 'Mark Picked Up');
      const v = await until('picked up', async () => { const x = await view(tn, p.id, customer, dispatcherApi); return x.parcel === 'picked_up' ? x : undefined; });
      return { actual: `${defect ? 'UI accept 400 (D28), accepted via API; ' : ''}${describe(v)}`, services: ['frontend', 'dispatch', 'parcel'], defect };
    });

    await j.step('courier', 'Report Failed without a reason', 'Confirm stays disabled until a reason is typed', async () => {
      if (!(await cour.page.locator('.modal-backdrop').isVisible())) await cour.page.locator('article', { hasText: tn }).getByRole('button', { name: 'Manage delivery' }).click();
      await cour.page.getByRole('button', { name: 'Report Failed', exact: true }).click();
      const confirm = cour.page.getByRole('button', { name: 'Confirm: Report Failed' });
      await expect(confirm).toBeDisabled();
      await shot(cour.page, 'ui-j3-01-reason-required');
      return { actual: 'Confirm disabled; "Failure reason (required)" shown', services: ['frontend'] };
    });

    await j.step('courier', 'type the reason and confirm', 'parcel failed with that reason; tracking, notification, dispatch updated', async () => {
      await cour.page.getByLabel(/Failure reason/).fill(reason);
      await cour.page.getByRole('button', { name: 'Confirm: Report Failed' }).click();
      const v = await until('failed everywhere', async () => { const x = await view(tn, p.id, customer, dispatcherApi); return x.parcel === 'failed' && x.tracking === 'delivery_failed' ? x : undefined; });
      await shot(cour.page, 'ui-j3-02-failed');
      return { actual: describe(v), services: ['frontend', 'parcel', 'tracking', 'notification', 'dispatch'] };
    });

    await j.step('customer', 'look at the open parcel (no reload)', 'timeline shows Delivery Failed with the reason; list row shows Failed', async () => {
      await cust.page.waitForTimeout(3000);
      const t = await timelineState(cust.page);
      const body = await cust.page.locator('.timeline').innerText();
      await shot(cust.page, 'ui-j3-03-customer-failed');
      const badge = await rowBadge(cust.page, tn);
      const hasFailed = t.steps.includes('Delivery Failed');
      const defects = [!hasFailed && 'D30', badge !== 'Failed' && 'D29'].filter(Boolean).join(', ');
      return { actual: `timeline steps [${t.steps.join(', ')}], current [${t.active.join(',')}], done [${t.done.join(',')}]; reason shown: ${body.includes(reason)}; row badge "${badge}"`,
        services: ['frontend', 'tracking (SSE)'], defect: defects || undefined };
    });

    await j.step('customer', 'open Notifications', 'a delivery-failed notification for the parcel', async () => {
      await cust.page.keyboard.press('Escape');
      if (await cust.page.locator('.modal-backdrop').isVisible()) await cust.page.locator('.modal-backdrop').click({ position: { x: 5, y: 5 } });
      await cust.page.getByRole('link', { name: 'Notifications' }).first().click();
      await settle(cust.page);
      const item = cust.page.locator('li, article, .notification-item, div', { hasText: tn }).filter({ hasText: /fail/i }).last();
      await expect(item).toBeVisible({ timeout: 15_000 });
      await shot(cust.page, 'ui-j3-04-notifications');
      return { actual: (await item.innerText()).replace(/\s+/g, ' ').slice(0, 140), services: ['frontend', 'notification'] };
    });

    await j.step('dispatcher', 'find the parcel in All Parcels', 'listed as Failed', async () => {
      await disp.page.goto('/dispatcher/parcels');
      await settle(disp.page);
      const search = disp.page.getByPlaceholder(/search/i).first();
      if (await search.count()) await search.fill(tn);
      await settle(disp.page, 800);
      const row = disp.page.locator('tr', { hasText: tn });
      const found = await row.isVisible();
      await shot(disp.page, 'ui-j3-05-dispatcher-parcels');
      return { actual: found ? `row: ${(await row.innerText()).replace(/\s+/g, ' ').slice(0, 140)}` : 'not on the first page after searching', services: ['frontend', 'parcel'], defect: found ? undefined : 'D27' };
    });

    await j.step('courier', 'Manage delivery → Retry (Out for Delivery)', 'parcel out_for_delivery again', async () => {
      await cour.page.goto('/courier/deliveries');
      await courierQueueShows(cour.page, tn);
      await courierStatus(cour.page, tn, 'Retry (Out for Delivery)');
      const v = await until('retried', async () => { const x = await view(tn, p.id, customer, dispatcherApi); return x.parcel === 'out_for_delivery' ? x : undefined; });
      await shot(cour.page, 'ui-j3-06-retry');
      return { actual: describe(v), services: ['frontend', 'parcel', 'tracking', 'notification'] };
    });

    j.blocked('dispatcher / courier', 'return the parcel to the sender', 'parcel returned', 'D31 — no page offers "returned"; only the API can do it');

    await j.step('all roles', 'no console errors, failed requests or sample data on any page visited', 'none', async () => {
      const problems = [...cust.problems, ...disp.problems, ...cour.problems,
        ...await visibleMockMarkers(cust.page), ...await visibleMockMarkers(disp.page), ...await visibleMockMarkers(cour.page)];
      expect(problems).toEqual([]);
      const notes = [...cust.notes, ...disp.notes, ...cour.notes,];
      return { actual: notes.length ? `none; environment notes: ${notes.length} stream 429s from the local Docker port-forward (see src/ui.ts)` : 'none', services: ['frontend'] };
    });
  } finally {
    j.save();
    await Promise.all([cust.close(), disp.close(), cour.close()]);
  }
});
