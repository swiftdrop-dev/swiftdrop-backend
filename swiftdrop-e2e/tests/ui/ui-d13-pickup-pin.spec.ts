import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { RECIPIENT_EMAIL, RUN_ID, tag } from '../../src/env';
import { Journey } from '../../src/journey';
import { book, freeRemoteArea, jobFor, readyCourier, until } from '../../src/lifecycle';
import { courierAccept, dispatcherOpenMatch, rolePage, shot, uiLogin } from '../../src/ui';

// D13 in the browser: a customer pins the pickup with "Use my location"; the booking carries the pin, auto-dispatch
// offers it to the nearby courier, who sees the offer in My Deliveries. A booking without a pin is labelled
// "pickup location unknown" in the dispatcher's Proximity Match and lists only couriers inside its zone.
test('D13: pickup pin in the booking form → nearest courier offered; unpinned job labelled for the dispatcher', async ({ browser }) => {
  test.setTimeout(240_000);
  const j = new Journey('ui-d13-pickup-pin', 'D13: pickup pin and the dispatch zone fallback in the browser');
  const admin = await seed('admin');
  const dispatcherApi = await newUser('dispatcher', 'ui-d13', admin);
  const area = await freeRemoteArea(dispatcherApi, `${RUN_ID}-ui`);
  const geolocation = { latitude: area.lat, longitude: area.lng, accuracy: 10 };
  const customerApi = await newUser('customer', 'ui-d13');
  const courierApi = await newUser('courier', 'ui-d13', admin);
  await readyCourier(courierApi, area.lat, area.lng);
  const cust = await rolePage(browser, 'ui-d13-customer', { context: { permissions: ['geolocation'], geolocation } });
  const cour = await rolePage(browser, 'ui-d13-courier', { context: { permissions: ['geolocation'], geolocation } });
  const disp = await rolePage(browser, 'ui-d13-dispatcher');
  let tn = '', jobId = '';
  try {
    await j.step('customer', `Book Parcel: pin the pickup with "Use my location" (${area.name}) and confirm`, 'booking saved with exactly the pinned coordinates', async () => {
      const p = cust.page;
      await uiLogin(p, customerApi);
      await p.getByRole('link', { name: 'Book Parcel' }).click();
      await p.locator('#pickupStreet').fill('1 Main St');
      await p.locator('#pickupCity').fill(area.name);
      await p.getByRole('button', { name: /Use my location/ }).click();
      await expect(p.getByText(`Pinned at ${area.lat.toFixed(5)}, ${area.lng.toFixed(5)}`).first()).toBeVisible({ timeout: 10_000 });
      await p.locator('#recipientName').fill(tag('recipient-ui-d13'));
      await p.locator('#recipientPhone').fill('0779876543');
      await p.locator('#recipientEmail').fill(RECIPIENT_EMAIL ?? customerApi.email);
      await p.locator('#deliveryStreet').fill('12 Temple Rd');
      await p.locator('#deliveryCity').fill('Kandy');
      await p.locator('#deliveryDistrict').selectOption('Kandy');
      await shot(p, 'ui-d13-01-pinned');
      await p.getByRole('button', { name: /Continue/ }).click();
      await p.locator('#description').fill('UI D13 parcel');
      await p.getByRole('button', { name: /Continue/ }).click();
      await expect(p.getByText(`Pinned at ${area.lat.toFixed(5)}, ${area.lng.toFixed(5)}`).first()).toBeVisible();
      await p.getByRole('button', { name: /Confirm Booking/ }).click();
      const toast = p.getByText(/Tracking: \S+/).first();
      await expect(toast).toBeVisible({ timeout: 20_000 });
      tn = /Tracking: (\S+)/.exec(await toast.innerText())![1];
      const job = await jobFor(dispatcherApi, tn);
      jobId = job.id;
      expect(job.pickupLocationKnown).toBe(true);
      expect([Number(job.pickupLatitude), Number(job.pickupLongitude)]).toEqual([area.lat, area.lng]);
      return { actual: `${tn}: dispatch job pinned at ${job.pickupLatitude}, ${job.pickupLongitude}`, services: ['frontend', 'parcel', 'dispatch'] };
    });

    await j.step('dispatch + courier', 'auto-dispatch offers the job to the nearby courier; the courier sees it in My Deliveries and declines', 'offer to the courier ~0 km away; decline recorded', async () => {
      const offered = await until('auto-dispatch offer', async () => {
        const x = data(await call('GET', `/api/v1/dispatch/jobs/${jobId}`, { token: dispatcherApi.token, actor: dispatcherApi.name }));
        return x.status === 'ASSIGNED_PENDING_ACCEPTANCE' ? x : undefined;
      }, 60_000, 1000);
      expect(offered.courierId).toBe(courierApi.id);
      await uiLogin(cour.page, courierApi);
      const res = await courierAccept(cour.page, tn, 'Decline');
      await shot(cour.page, 'ui-d13-02-offer-declined');
      expect(res.status, res.body).toBeLessThan(300);
      return { actual: `offered automatically to the ${area.name} courier; declined in the browser (${res.status})`, services: ['dispatch', 'tracking', 'frontend'] };
    });

    await j.step('dispatcher', 'Proximity Match on a booking without a pin', '"Pickup location unknown (no map pin)"; only zone couriers, each labelled, no distance', async () => {
      const unpinned = await book(customerApi, 'ui-d13-unpinned');
      await uiLogin(disp.page, dispatcherApi);
      await dispatcherOpenMatch(disp.page, unpinned.trackingNumber);
      await expect(disp.page.getByText('Pickup location unknown (no map pin)')).toBeVisible({ timeout: 15_000 });
      await expect(disp.page.getByRole('note')).toContainText('only couriers currently inside dispatch zone ZONE_WP_COLOMBO are listed');
      const labels = disp.page.getByText('pickup location unknown: courier is inside zone ZONE_WP_COLOMBO');
      await expect(labels.first()).toBeVisible({ timeout: 15_000 });
      await shot(disp.page, 'ui-d13-03-unpinned-labelled');
      expect(await disp.page.getByText(/\d+(\.\d+)? km$/).count(), 'no distance shown for an unpinned job').toBe(0);
      return { actual: `${await labels.count()} zone couriers listed, each labelled "pickup location unknown", no distances`, services: ['frontend', 'dispatch'] };
    });
  } finally {
    if (jobId) {
      const c = await call('POST', `/api/v1/dispatch/jobs/${jobId}/cancel?reason=${encodeURIComponent('e2e: D13 UI test done')}`, { token: dispatcherApi.token, actor: dispatcherApi.name });
      if (c.status >= 300 && c.status !== 409) console.warn(`cancel ${jobId}: ${show(c)}`);
    }
    j.save();
    await Promise.all([cust.close(), cour.close(), disp.close()]);
  }
});
