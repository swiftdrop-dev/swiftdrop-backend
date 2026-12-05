import { expect, test } from '@playwright/test';
import { call, data } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { tag, tagEmail } from '../../src/env';
import { describe, Journey, view } from '../../src/journey';
import { acceptViaApi, deliver, readyCourier, until } from '../../src/lifecycle';
import { COURIER_CONTEXT, courierAccept, courierProofOfDelivery, courierQueueShows, courierStatus, dispatcherAssign, rolePage, rowBadge, settle, shot, timelineShows, timelineState, uiLogin, visibleMockMarkers } from '../../src/ui';

// UI journey 1: customer registers and books in the browser, dispatcher assigns and courier works the parcel in their
// own browsers, while the customer's My Parcels page follows along live. The courier completes delivery with the code
// the customer receives by email (Mailpit locally).
test('UI journey 1: customer books, dispatcher assigns, courier delivers, customer watches live', async ({ browser }) => {
  test.setTimeout(300_000);
  const j = new Journey('ui-j1-customer', 'UI journey 1: customer happy path in the browser');
  const admin = await seed('admin'), dispatcherApi = await seed('dispatcher');
  const courierApi = await newUser('courier', 'ui-j1', admin);
  await readyCourier(courierApi);
  const cust = await rolePage(browser, 'ui-j1-customer');
  const disp = await rolePage(browser, 'ui-j1-dispatcher');
  const cour = await rolePage(browser, 'ui-j1-courier', { context: COURIER_CONTEXT });
  const email = tagEmail('customer-ui-j1'), password = `E2e!${Math.random().toString(36).slice(2)}Aa9`, name = tag('customer-ui-j1');
  const entered = { recipientName: tag('recipient-ui-j1'), recipientPhone: '0779876543', street: '12 Temple Rd', city: 'Kandy', district: 'Kandy',
    description: 'UI journey parcel', weight: '2.5' };
  const shown = { recipientName: '', street: '', description: '' };
  let tn = '', parcelId = '', token = '';
  try {
    await j.step('customer', 'register through the sign-up form', 'account created; lands on the customer dashboard', async () => {
      await cust.page.goto('/register');
      await cust.page.getByRole('radio', { name: /Customer/ }).click();
      await cust.page.getByLabel('Full Name').fill(name);
      await cust.page.getByLabel('Email').fill(email);
      await cust.page.getByLabel('Phone').fill('0771234567');
      await cust.page.getByLabel('Password', { exact: true }).fill(password);
      await cust.page.locator('button[type="submit"]').click();
      await expect(cust.page).toHaveURL(/\/customer$/, { timeout: 15_000 });
      await shot(cust.page, 'ui-j1-01-registered');
      token = (await cust.page.evaluate(() => localStorage.getItem('swiftdrop_token'))) ?? '';
      expect(token).not.toBe('');
      return { actual: `on ${new URL(cust.page.url()).pathname}`, services: ['frontend', 'auth'] };
    });
    const customer = { name: 'customer-ui-j1', role: 'customer' as const, token, id: '', email };

    await j.step('customer', 'book a parcel through the 3-step wizard (Colombo → Kandy)', 'toast shows a tracking number; parcel saved with exactly what was entered', async () => {
      const p = cust.page;
      await p.getByRole('link', { name: 'Book Parcel' }).click();
      await p.locator('#pickupStreet').fill('45 Galle Rd');
      await p.locator('#pickupCity').fill('Colombo');
      await p.locator('#pickupDistrict').selectOption('Colombo');
      await p.locator('#recipientName').fill(entered.recipientName);
      await p.locator('#recipientPhone').fill(entered.recipientPhone);
      // The customer sends to themselves, so the delivery code lands in their own inbox.
      await p.locator('#recipientEmail').fill(email);
      await p.locator('#deliveryStreet').fill(entered.street);
      await p.locator('#deliveryCity').fill(entered.city);
      await p.locator('#deliveryDistrict').selectOption(entered.district);
      shown.recipientName = await p.locator('#recipientName').inputValue();
      shown.street = await p.locator('#deliveryStreet').inputValue();
      await p.getByRole('button', { name: /Continue/ }).click();
      await p.locator('#description').fill(entered.description);
      await p.locator('#weight').fill(entered.weight);
      // The form title-cases names and the description as you type (BookParcel AUTO_CAPITALIZE_FIELDS); compare with what it shows.
      shown.description = await p.locator('#description').inputValue();
      await p.getByRole('button', { name: /Continue/ }).click();
      await shot(p, 'ui-j1-02-review');
      await p.getByRole('button', { name: /Confirm Booking/ }).click();
      const toast = p.getByText(/Tracking: \S+/).first();
      await expect(toast).toBeVisible({ timeout: 20_000 });
      tn = /Tracking: (\S+)/.exec(await toast.innerText())![1];
      await expect(p).toHaveURL(/\/customer\/parcels/);
      await shot(p, 'ui-j1-03-booked');
      const mine = data(await call('GET', '/api/v1/parcels/customer/me?size=100', { token, actor: customer.name }));
      const parcel = (mine.content as any[]).find((x) => x.trackingNumber === tn);
      expect(parcel, 'parcel returned by the API').toBeTruthy();
      parcelId = parcel.id;
      const full = data(await call('GET', `/api/v1/parcels/${parcelId}`, { token, actor: customer.name }));
      const flat = JSON.stringify(full);
      for (const v of [shown.recipientName, entered.recipientPhone, shown.street, shown.description]) expect(flat, `saved ${v}`).toContain(v);
      expect(Number(full.weightKg)).toBe(Number(entered.weight));
      return { actual: `${tn}; recipient, phone, street, description, weight ${full.weightKg} kg saved as shown in the form (form title-cases text fields as you type)`, services: ['frontend', 'parcel', 'pricing'] };
    });

    await j.step('customer', 'open the parcel in My Parcels and start live tracking', '"Live updates on"; status Pending', async () => {
      await cust.page.locator('tr', { hasText: tn }).getByRole('button', { name: 'Track' }).click();
      await expect(cust.page.getByText('Live updates on')).toBeVisible({ timeout: 20_000 });
      await shot(cust.page, 'ui-j1-04-live');
      return { actual: 'stream live', services: ['frontend', 'tracking (SSE)'] };
    });

    await j.step('dispatcher', 'sign in, find the job, Proximity Match, Assign the courier', 'offer sent; job leaves the queue', async () => {
      // Own dispatcher account: the seed one is signed in from other parallel browsers (5 live streams per user).
      await uiLogin(disp.page, await newUser('dispatcher', 'ui-j1', admin));
      await dispatcherAssign(disp.page, tn, tag('courier-ui-j1'));
      await shot(disp.page, 'ui-j1-05-assigned');
      const job = await until('job offered', async () => {
        const v = await view(tn, parcelId, customer, dispatcherApi);
        return v.job === 'ASSIGNED_PENDING_ACCEPTANCE' ? v.job : undefined;
      });
      return { actual: `job ${job}`, services: ['frontend', 'dispatch', 'courier'] };
    });

    await j.step('courier', 'sign in, accept the offer in My Deliveries', 'parcel ASSIGNED; customer page updates without reload', async () => {
      await uiLogin(cour.page, courierApi);
      const res = await courierAccept(cour.page, tn);
      await shot(cour.page, 'ui-j1-06-accept-clicked');
      let defect: string | undefined, note = 'accepted in the UI';
      if (res.status >= 400) {
        // D28: the UI sends {decision:'ACCEPT'}; dispatch-service requires {accept:true}. Accept via the API to go on.
        defect = 'D28';
        note = `UI accept -> ${res.status} ${res.body.slice(0, 90)}; accepted via the API to continue`;
        cour.problems.splice(0, cour.problems.length, ...cour.problems.filter((x) => !/\/decision/.test(x)));
        await acceptViaApi(courierApi, dispatcherApi, tn);
      }
      await courierQueueShows(cour.page, tn);
      await shot(cour.page, 'ui-j1-06-accepted');
      await timelineShows(cust.page, 'assigned');
      return { actual: `${note}; customer timeline shows Courier Assigned live`, services: ['frontend', 'dispatch', 'parcel', 'tracking (SSE)'], defect };
    });

    for (const [option, st] of [['Mark Picked Up', 'picked_up'], ['In Transit', 'in_transit'], ['Out for Delivery', 'out_for_delivery']]) {
      await j.step('courier', `Manage delivery → ${option}`, `customer's timeline moves to ${st} live; parcel, tracking and notification updated`, async () => {
        await courierStatus(cour.page, tn, option);
        let defect: string | undefined, seen = '';
        if (st === 'out_for_delivery') {
          // D30: StatusTimeline has no Out for Delivery step, so the stream's update leaves no step current or done.
          const v0 = await until('tracking reports out_for_delivery', async () => ((await view(tn, parcelId, customer, dispatcherApi)).tracking === 'out_for_delivery' ? true : undefined));
          await cust.page.waitForTimeout(3000);
          const t = await timelineState(cust.page);
          seen = `customer timeline: current [${t.active.join(',')}], done [${t.done.join(',')}], steps [${t.steps.join(', ')}]; `;
          if (!t.active.includes('Out for Delivery')) defect = 'D30';
          void v0;
        } else await timelineShows(cust.page, st);
        await shot(cust.page, `ui-j1-07-${st}`);
        const v = await view(tn, parcelId, customer, dispatcherApi);
        return { actual: seen + describe(v), defect, services: ['frontend', 'parcel', 'tracking', 'notification'] };
      });
    }

    await j.step('customer', 'look at the parcel row in the My Parcels list', 'row badge matches the live status (Out for Delivery)', async () => {
      const badge = await rowBadge(cust.page, tn);
      await shot(cust.page, 'ui-j1-07b-row-badge');
      return { actual: `row badge "${badge}"`, services: ['frontend'], defect: badge === 'Out for Delivery' ? undefined : 'D29' };
    });

    await j.step('customer', 'open Notifications', 'one notification per status change for this parcel', async () => {
      await cust.page.keyboard.press('Escape');
      if (await cust.page.locator('.modal-backdrop').isVisible()) await cust.page.locator('.modal-backdrop').click({ position: { x: 5, y: 5 } });
      await cust.page.getByRole('link', { name: 'Notifications' }).first().click();
      await settle(cust.page);
      await expect(cust.page.getByText(tn).first()).toBeVisible({ timeout: 15_000 });
      await shot(cust.page, 'ui-j1-08-notifications');
      return { actual: 'notifications for the parcel listed', services: ['frontend', 'notification'] };
    });

    await j.step('courier + customer', 'Proof of Delivery: request OTP, enter the code the customer got by email, photo, Complete', 'DELIVERED; customer timeline shows it live', async () => {
      const res = await courierProofOfDelivery(cour.page, tn, email);
      await shot(cour.page, 'ui-j1-09-proof-of-delivery');
      let defect: string | undefined, note = `delivered in the browser; code emailed ("${res.subject}")`;
      if (res.blocked) {
        // D37: the page enables OTP, photo and completion only for in_transit; the API also allows out_for_delivery.
        defect = 'D37';
        note = `page shows status "${res.status}" and keeps Request OTP disabled; delivered with the emailed code via the API to continue`;
        await deliver(courierApi, { id: parcelId, trackingNumber: tn }, email);
      }
      const v = await until('delivered', async () => { const x = await view(tn, parcelId, customer, dispatcherApi); return x.parcel === 'delivered' && x.tracking === 'delivered' ? x : undefined; });
      await cust.page.waitForTimeout(3000);
      const t = await timelineState(cust.page);
      await shot(cust.page, 'ui-j1-10-delivered');
      if (!defect && !t.active.concat(t.done).some((x) => /Delivered/.test(x))) defect = 'D30';
      return { actual: `${note}; customer timeline current [${t.active.join(',')}]; ${describe(v)}`, services: ['frontend', 'parcel', 'mailpit', 'tracking (SSE)'], defect };
    });

    await j.step('all roles', 'no console errors, failed requests or sample data on any page visited', 'none', async () => {
      const markers = [...await visibleMockMarkers(cust.page), ...await visibleMockMarkers(disp.page), ...await visibleMockMarkers(cour.page)];
      const problems = [...cust.problems, ...disp.problems, ...cour.problems, ...markers];
      expect(problems).toEqual([]);
      const notes = [...cust.notes, ...disp.notes, ...cour.notes,];
      return { actual: notes.length ? `none; environment notes: ${notes.length} stream 429s from the local Docker port-forward (see src/ui.ts)` : 'none', services: ['frontend'] };
    });
  } finally {
    j.save();
    await Promise.all([cust.close(), disp.close(), cour.close()]);
  }
});
