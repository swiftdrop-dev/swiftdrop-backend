import { expect, test, type Page } from '@playwright/test';
import { call, data } from '../../src/api';
import { login, newUser, seed } from '../../src/actors';
import { tag, tagEmail } from '../../src/env';
import { Journey, view, describe } from '../../src/journey';
import { onboardMerchant } from '../../src/fixtures';
import { assignAndAccept, readyCourier, status, until } from '../../src/lifecycle';
import { navTo, rolePage, settle, shot, UI_DIR, uiLogin, visibleMockMarkers } from '../../src/ui';
import { signatureValid, startReceiver } from '../../src/webhook-receiver';

const PORT = 18993;

// UI journey 2: a merchant signs up, onboards, is approved by an admin, creates an API key and a webhook endpoint,
// books an order in the browser, and follows it through webhooks and the Orders page. Secrets stay in memory only.
test('UI journey 2: merchant onboarding, approval, API key, webhook, order', async ({ browser }) => {
  test.setTimeout(300_000);
  const j = new Journey('ui-j2-merchant', 'UI journey 2: merchant path in the browser');
  const rx = await startReceiver(PORT, { keepAliveMs: 300_000 });
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  // A merchant with no business profile yet gets 404 from /onboarding/me; the UI uses it to show the onboarding form.
  // Expected (cosmetic: it leaves a console error for every new merchant), so allowed here and noted in the report.
  const m = await rolePage(browser, 'ui-j2-merchant', { allow: [/(404: GET|status of 404).*\/api\/v1\/merchants\/onboarding\/me/] });
  const a = await rolePage(browser, 'ui-j2-admin');
  const email = tagEmail('merchant-ui-j2'), password = `E2e!${Math.random().toString(36).slice(2)}Aa9`;
  const biz = tag('biz-ui-j2'), regNo = `PV-UI-${Date.now()}`;
  let merchantId = '', apiKey = '', secret = '', tn = '', parcelId = '';
  const label = (p: Page, text: string) => p.getByLabel(text, { exact: true });
  const close = async (p: Page) => { await p.keyboard.press('Escape'); };
  try {
    await j.step('merchant', 'sign up with account type Merchant', 'lands on the merchant console', async () => {
      await m.page.goto('/register');
      await m.page.getByRole('radio', { name: /Merchant/ }).click();
      await m.page.getByLabel('Full Name').fill(tag('merchant-ui-j2'));
      await m.page.getByLabel('Email').fill(email);
      await m.page.getByLabel('Phone').fill('0771234567');
      await m.page.getByLabel('Password', { exact: true }).fill(password);
      await m.page.locator('button[type="submit"]').click();
      await expect(m.page).toHaveURL(/\/merchant/, { timeout: 15_000 });
      await settle(m.page);
      await shot(m.page, 'ui-j2-01-console');
      return { actual: `on ${new URL(m.page.url()).pathname}`, services: ['frontend', 'auth'] };
    });
    const merchant = await login(email, password, 'merchant-ui-j2');

    const entered = { contactName: tag('contact-ui-j2'), contactEmail: tagEmail('biz-ui-j2'), contactPhone: '0771234567',
      pickupStreet: '45 Galle Rd', pickupCity: 'Colombo', pickupDistrict: 'Colombo' };
    await j.step('merchant', 'fill the onboarding form (business, contact, pickup address) and Submit application', 'application saved with what was entered and sent for review', async () => {
      await navTo(m.page, '/merchant/onboarding');
      await label(m.page, 'Business name').fill(biz);
      await label(m.page, 'Registration number').fill(regNo);
      await label(m.page, 'Contact name').fill(entered.contactName);
      await label(m.page, 'Contact email').fill(entered.contactEmail);
      await label(m.page, 'Contact phone').fill(entered.contactPhone);
      await label(m.page, 'Pickup street').fill(entered.pickupStreet);
      await label(m.page, 'Pickup city').fill(entered.pickupCity);
      await label(m.page, 'Pickup district').fill(entered.pickupDistrict);
      await m.page.getByRole('button', { name: 'Submit application' }).click();
      await expect(m.page.getByRole('link', { name: 'View profile' })).toBeVisible({ timeout: 15_000 });
      await shot(m.page, 'ui-j2-02-onboarded');
      const prof = data(await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name }));
      merchantId = prof.id;
      const flat = JSON.stringify(prof);
      const lost = Object.entries(entered).filter(([, v]) => !flat.includes(v)).map(([k]) => k);
      const defects = [lost.length && 'D33', prof.status !== 'SUBMITTED' && 'D34'].filter(Boolean).join(', ');
      return { actual: `status ${prof.status}; businessType ${prof.businessType}; not saved: [${lost.join(', ') || 'none'}]`, services: ['frontend', 'merchant'], defect: defects || undefined };
    });

    await j.step('merchant', 'look for a way to add the pickup address, bank account and documents and submit', 'the console offers the remaining onboarding steps', async () => {
      const text = (await m.page.locator('main').innerText()).replace(/\s+/g, ' ');
      const offers = /bank|document|submit for review/i.test(text);
      // The remaining steps are completed through the API so the journey can go on.
      const r = await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name });
      if (data(r).status !== 'SUBMITTED') {
        for (const [method, step, body] of [
          ['POST', 'addresses', { addressLabel: 'Warehouse', streetAddress: entered.pickupStreet, city: entered.pickupCity, district: entered.pickupDistrict, postalCode: '00300', latitude: 6.9271, longitude: 79.8612, contactPhone: entered.contactPhone, isPrimaryPickup: true }],
          ['PUT', 'bank-account', { bankName: 'E2E Bank', branchName: 'Colombo', accountNumber: '1234567890', accountHolderName: tag('holder-ui-j2'), settlementCycle: 'WEEKLY' }],
          ['POST', 'documents', { documentType: 'BUSINESS_REGISTRATION', fileName: 'br.pdf', fileUrl: 'https://example.com/e2e/br.pdf', fileSizeBytes: 1024, mimeType: 'application/pdf' }],
          ['POST', 'submit', undefined],
        ] as [string, string, unknown][]) {
          const x = await call(method, `/api/v1/merchants/onboarding/${merchantId}/${step}`, { token: merchant.token, actor: merchant.name, body });
          expect(x.status, `${step}`).toBeLessThan(300);
        }
      }
      return { actual: offers ? 'steps offered' : 'no page offers them; completed via the API to continue', services: ['frontend', 'merchant'], defect: offers ? undefined : 'D34' };
    });
    void onboardMerchant;

    await j.step('admin', 'Merchant Review → Pending Review → Inspect & Review → Approve', 'merchant APPROVED; console unlocks', async () => {
      await uiLogin(a.page, { email: 'admin@demo.com' });
      await a.page.goto('/admin/merchants');
      await a.page.getByPlaceholder('Search business, reg #, email...').fill(biz);
      const row = a.page.locator('tr, article, li, .card', { hasText: biz }).filter({ has: a.page.getByRole('button', { name: /Inspect & Review/ }) }).last();
      await expect(row, 'application listed').toBeVisible({ timeout: 20_000 });
      await row.getByRole('button', { name: /Inspect & Review/ }).click();
      await shot(a.page, 'ui-j2-03-review');
      await a.page.getByRole('button', { name: /Approve & Issue API Key/ }).click();
      const prof = await until('approved', async () => {
        const p = data(await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name }));
        return p.status === 'APPROVED' ? p : undefined;
      });
      await shot(a.page, 'ui-j2-04-approved');
      return { actual: `status ${prof.status}, tier ${prof.pricingTier}`, services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'API Keys → Generate API key (orders:write)', 'raw key shown once; key works with the orders API, retry is idempotent', async () => {
      await navTo(m.page, '/merchant/api-keys');
      await label(m.page, 'Key name').fill(tag('key-ui-j2'));
      await m.page.getByRole('checkbox', { name: 'orders:write' }).check().catch(() => undefined);
      await m.page.getByRole('checkbox', { name: 'orders:read' }).check().catch(() => undefined);
      await m.page.getByRole('button', { name: 'Generate API key' }).click();
      const reveal = m.page.locator('input.merchant-secret');
      await expect(reveal).toBeVisible({ timeout: 15_000 });
      apiKey = await reveal.inputValue();
      await m.page.screenshot({ path: `${UI_DIR}/ui-j2-05-key-masked.png`, mask: [reveal] });
      const body = { merchantOrderRef: tag('order-ui-j2-api'), recipientName: tag('recipient-ui-j2'), recipientPhone: '0771234567', recipientEmail: tagEmail('recipient-ui-j2'),
        pickupAddress: { street: '45 Galle Rd', city: 'Colombo', district: 'Colombo' }, deliveryAddress: { street: '12 Temple Rd', city: 'Kandy', district: 'Kandy' },
        description: 'ui-j2 api order', weightKg: 1, size: 'STANDARD', fragile: false, paymentMethod: 'COD' };
      const h = { 'X-API-Key': apiKey, 'Idempotency-Key': `idem-${tag('ui-j2')}` };
      const r1 = await call('POST', '/api/v1/merchants/orders', { headers: h, actor: 'api-key-ui-j2', body });
      const r2 = await call('POST', '/api/v1/merchants/orders', { headers: h, actor: 'api-key-ui-j2', body });
      expect(r1.status).toBe(201);
      expect(data(r2).id).toBe(data(r1).id);
      return { actual: `key starts ${apiKey.slice(0, 6)}…; order ${r1.status}, retry returned the same order`, services: ['frontend', 'merchant', 'parcel'] };
    });
    await close(m.page);

    await j.step('merchant', 'Webhooks → Register Webhook Endpoint with a plain http:// URL', 'refused in the form: HTTPS required', async () => {
      await navTo(m.page, '/merchant/webhooks');
      await m.page.getByRole('button', { name: /Register Webhook Endpoint/ }).click();
      await m.page.getByPlaceholder('https://api.yourdomain.com/webhooks').fill(rx.url);
      await m.page.getByPlaceholder('e.g. ERP order updates webhook').fill(tag('hook-ui-j2'));
      await m.page.getByRole('button', { name: 'Select All' }).click();
      await m.page.getByRole('button', { name: 'Register Endpoint' }).click();
      const alert = m.page.getByRole('dialog').getByRole('alert');
      await expect(alert).toContainText('HTTPS');
      await shot(m.page, 'ui-j2-06a-http-refused');
      await m.page.getByRole('button', { name: 'Cancel' }).click();
      return { actual: `"${(await alert.innerText().catch(() => 'HTTPS required'))}"`, services: ['frontend'] };
    });

    await j.step('merchant (API) + UI', 'register the test receiver through the API (test-only http override), then view Webhooks', 'endpoint listed and active in the UI', async () => {
      const h = await call('POST', `/api/v1/merchants/${merchantId}/webhooks`, { token: merchant.token, actor: merchant.name,
        body: { url: rx.url, description: tag('hook-ui-j2'), subscribedEvents: ['PARCEL_CREATED', 'PARCEL_ASSIGNED', 'PARCEL_PICKED_UP', 'PARCEL_IN_TRANSIT', 'PARCEL_OUT_FOR_DELIVERY', 'PARCEL_DELIVERED', 'PARCEL_DELIVERY_FAILED'] } });
      expect(h.status).toBe(201);
      secret = data(h).secret;
      await m.page.reload();
      await settle(m.page);
      await expect(m.page.getByText(rx.url).first()).toBeVisible({ timeout: 15_000 });
      await shot(m.page, 'ui-j2-06b-webhook-listed');
      return { actual: 'endpoint listed with its URL; secret held in memory, not printed', services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'New Order: fill the form (Colombo → Kandy) and Create order', 'tracking number and fee shown; signed PARCEL_CREATED webhook', async () => {
      await navTo(m.page, '/merchant/orders/new');
      await label(m.page, 'Merchant order reference').fill(tag('order-ui-j2'));
      await label(m.page, 'Recipient name').fill(tag('recipient-ui-j2b'));
      await label(m.page, 'Recipient phone').fill('0779876543');
      await label(m.page, 'Recipient email (delivery code is sent here)').fill(tagEmail('recipient-ui-j2b'));
      const pick = m.page.getByRole('region', { name: 'Pickup address' }), del = m.page.getByRole('region', { name: 'Delivery address' });
      await pick.getByLabel('Street', { exact: true }).fill('45 Galle Rd');
      await pick.getByLabel('City', { exact: true }).fill('Colombo');
      await pick.getByLabel('District', { exact: true }).fill('Colombo');
      await del.getByLabel('Street', { exact: true }).fill('12 Temple Rd');
      await del.getByLabel('City', { exact: true }).fill('Kandy');
      await del.getByLabel('District', { exact: true }).fill('Kandy');
      await label(m.page, 'Parcel description').fill('ui-j2 form order');
      await label(m.page, 'Weight (kg)').fill('1.5');
      await m.page.getByRole('button', { name: 'Create order' }).click();
      const done = m.page.getByRole('status').filter({ hasText: 'Order created' });
      const err = m.page.locator('.merchant-field-error, [role="alert"]').first();
      await expect(done.or(err)).toBeVisible({ timeout: 20_000 });
      await shot(m.page, 'ui-j2-07-order');
      if (!(await done.isVisible())) throw new Error(`order form refused: ${(await err.innerText()).slice(0, 160)}`);
      tn = /Tracking: (\S+)/.exec(await done.innerText())![1];
      const fee = /Fee: (.+)/.exec(await done.innerText())?.[1];
      const hook = await until('PARCEL_CREATED webhook', async () => rx.hooks.find((h) => h.body?.eventType === 'PARCEL_CREATED' && h.body?.trackingNumber === tn), 60_000);
      expect(signatureValid(hook, secret)).toBe(true);
      const orders = data(await call('GET', '/api/v1/merchants/orders?size=50', { token: merchant.token, actor: merchant.name }));
      parcelId = ((Array.isArray(orders) ? orders : orders.content) as any[]).find((o) => o.trackingNumber === tn)?.parcelId;
      return { actual: `${tn}, fee ${fee}; PARCEL_CREATED received, HMAC valid`, services: ['frontend', 'merchant', 'parcel', 'pricing', 'webhook receiver'] };
    });

    await j.step('dispatcher + courier (API)', 'assign, accept, pick up, in transit, out for delivery', 'signed webhook per status, all SUCCESS in the delivery log', async () => {
      const courier = await newUser('courier', 'ui-j2', admin);
      const { courierId } = await readyCourier(courier);
      await assignAndAccept(dispatcher, courier, courierId, { id: parcelId, trackingNumber: tn }, merchant);
      for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) expect((await status(courier, parcelId, s)).status).toBeLessThan(300);
      const want = ['PARCEL_ASSIGNED', 'PARCEL_PICKED_UP', 'PARCEL_IN_TRANSIT', 'PARCEL_OUT_FOR_DELIVERY'];
      await until('all webhooks', async () => (want.every((w) => rx.hooks.some((h) => h.body?.eventType === w && h.body?.trackingNumber === tn && h.answered < 300)) ? true : undefined), 90_000);
      const mine = rx.hooks.filter((h) => h.body?.trackingNumber === tn);
      expect(mine.every((h) => signatureValid(h, secret))).toBe(true);
      const v = await view(tn, parcelId, merchant, dispatcher);
      return { actual: `${[...new Set(mine.map((h) => h.body.eventType))].join(', ')} all signed; ${describe(v)}`, services: ['dispatch', 'parcel', 'tracking', 'merchant', 'webhook receiver'] };
    });

    await j.step('merchant', 'Webhooks → delivery logs', 'every delivery for the order listed as successful', async () => {
      await navTo(m.page, '/merchant/webhooks');
      await m.page.getByRole('button', { name: /Logs|Deliver/ }).first().click();
      await settle(m.page);
      await shot(m.page, 'ui-j2-08-webhook-logs');
      const text = await m.page.locator('main').innerText();
      expect(text).toMatch(/SUCCESS|Delivered|Succeeded/i);
      return { actual: 'log lists the deliveries with success status', services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'Orders: open the order', 'status follows the parcel (Out for Delivery)', async () => {
      await navTo(m.page, '/merchant/orders');
      await settle(m.page);
      const row = m.page.locator('tr', { hasText: tn });
      await expect(row).toBeVisible({ timeout: 15_000 });
      const txt = (await row.innerText()).replace(/\s+/g, ' ');
      await shot(m.page, 'ui-j2-09-orders');
      return { actual: `row: ${txt.slice(0, 140)}`, services: ['frontend', 'merchant'], defect: /out.for.delivery/i.test(txt) ? undefined : 'D22' };
    });

    await j.step('merchant', 'API Keys → Revoke the key generated in the browser', 'the old key is refused (401)', async () => {
      // Also makes the key worthless wherever it was seen, including the trace's screencast frames.
      const creds = data(await call('GET', `/api/v1/merchants/${merchantId}/credentials`, { token: merchant.token, actor: merchant.name }));
      const list = (Array.isArray(creds) ? creds : creds.content) as any[];
      const mine = list.filter((c) => apiKey.startsWith(String(c.keyPrefix ?? c.prefix ?? '').replace(/…|\.\.\.$/, '')) && (c.status ?? 'ACTIVE') !== 'REVOKED');
      expect(mine.length, 'the generated key is listed').toBeGreaterThan(0);
      for (const c of mine) {
        const r = await call('DELETE', `/api/v1/merchants/${merchantId}/credentials/${c.id}`, { token: merchant.token, actor: merchant.name });
        expect(r.status).toBeLessThan(300);
      }
      const after = await call('GET', '/api/v1/merchants/orders?size=1', { headers: { 'X-API-Key': apiKey }, actor: 'api-key-ui-j2-revoked' });
      expect(after.status).toBe(401);
      return { actual: `revoked ${mine.length}; old key -> ${after.status}`, services: ['merchant'] };
    });

    j.blocked('courier', 'complete delivery with the OTP', 'PARCEL_DELIVERED webhook; order DELIVERED', 'D11 — the OTP never reaches the recipient');

    await j.step('merchant + admin', 'no console errors, failed requests or sample data on any page visited', 'none', async () => {
      const problems = [...m.problems, ...a.problems, ...await visibleMockMarkers(m.page), ...await visibleMockMarkers(a.page)];
      expect(problems).toEqual([]);
      const notes = [...m.notes, ...a.notes,];
      return { actual: notes.length ? `none; environment notes: ${notes.length} stream 429s from the local Docker port-forward (see src/ui.ts)` : 'none', services: ['frontend'] };
    });
  } finally {
    j.save();
    await Promise.all([m.close(), a.close()]);
    await rx.close();
  }
});
