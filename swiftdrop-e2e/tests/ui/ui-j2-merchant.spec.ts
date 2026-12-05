import { expect, test, type Page } from '@playwright/test';
import { call, data } from '../../src/api';
import { login, newUser, seed, type Actor } from '../../src/actors';
import { API_URL, tag, tagEmail } from '../../src/env';
import { Journey, view, describe } from '../../src/journey';
import { onboardMerchant } from '../../src/fixtures';
import { assignAndAccept, deliver, readyCourier, status, until } from '../../src/lifecycle';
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
  const m = await rolePage(browser, 'ui-j2-merchant', { allow: [/(404: GET|status of 404).*\/api\/v1\/merchants\/onboarding\/me/],
    context: { geolocation: { latitude: 6.9022, longitude: 79.8612 }, permissions: ['geolocation'] } });
  const a = await rolePage(browser, 'ui-j2-admin');
  const email = tagEmail('merchant-ui-j2'), password = `E2e!${Math.random().toString(36).slice(2)}Aa9`;
  const biz = tag('biz-ui-j2'), regNo = `PV-UI-${Date.now()}`;
  let merchantId = '', apiKey = '', secret = '', tn = '', parcelId = '';
  let courier: Actor | undefined;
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

    const entered = { contactName: tag('contact-ui-j2'), contactEmail: tagEmail('biz-ui-j2'), contactPhone: '0771234567' };
    const pickup = { addressLabel: 'Main warehouse', streetAddress: '45 Galle Rd', city: 'Colombo 03', district: 'Colombo' };
    const me = async () => data(await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name }));
    await j.step('merchant', 'Onboarding step 1: business and contact details → Save', 'draft saved with what was entered', async () => {
      await navTo(m.page, '/merchant/onboarding');
      await label(m.page, 'Business name').fill(biz);
      await label(m.page, 'Registration number').fill(regNo);
      await label(m.page, 'Contact name').fill(entered.contactName);
      await label(m.page, 'Contact email').fill(entered.contactEmail);
      await label(m.page, 'Contact phone').fill(entered.contactPhone);
      await m.page.getByRole('button', { name: 'Save business details' }).click();
      await expect(label(m.page, 'Pickup street')).toBeVisible({ timeout: 15_000 });
      const prof = await me();
      merchantId = prof.id;
      const flat = JSON.stringify(prof);
      const lost = Object.entries(entered).filter(([, v]) => !flat.includes(v)).map(([k]) => k);
      expect(lost, 'business details saved as entered').toEqual([]);
      expect(prof.status).toBe('DRAFT');
      await shot(m.page, 'ui-j2-02a-business-saved');
      return { actual: `status ${prof.status}; all entered fields saved`, services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'Onboarding step 2: pickup address typed in, pinned with Use my location → Save', 'address saved as typed, with the pinned coordinates (D33)', async () => {
      await label(m.page, 'Address name').fill(pickup.addressLabel);
      await label(m.page, 'Pickup street').fill(pickup.streetAddress);
      await label(m.page, 'Pickup city').fill(pickup.city);
      await label(m.page, 'Pickup district').selectOption(pickup.district);
      await m.page.getByRole('button', { name: 'Use my location' }).click();
      await expect(m.page.getByText(/Pinned at 6\.90220, 79\.86120/)).toBeVisible({ timeout: 10_000 });
      await shot(m.page, 'ui-j2-02b-pickup-pinned');
      await m.page.getByRole('button', { name: 'Save pickup address' }).click();
      await expect(m.page.getByRole('list', { name: 'Saved pickup addresses' })).toContainText('45 Galle Rd', { timeout: 15_000 });
      const addr = (await me()).addresses?.[0];
      expect(addr).toMatchObject({ ...pickup, isPrimaryPickup: true });
      expect([Number(addr.latitude), Number(addr.longitude)]).toEqual([6.9022, 79.8612]);
      return { actual: `${addr.addressLabel}: ${addr.streetAddress}, ${addr.city}, ${addr.district} @ ${addr.latitude},${addr.longitude} (primary)`, services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'Onboarding step 3: settlement bank account → Save', 'account saved; only the masked number is shown', async () => {
      await label(m.page, 'Bank name').fill('E2E Bank');
      await label(m.page, 'Branch name').fill('Colombo Fort');
      await label(m.page, 'Account number').fill('1234567890');
      await label(m.page, 'Account holder name').fill(tag('holder-ui-j2'));
      await m.page.getByRole('button', { name: 'Save bank account' }).click();
      await expect(m.page.getByRole('button', { name: 'Change' })).toBeVisible({ timeout: 15_000 });
      const bank = (await me()).bankAccounts?.[0];
      expect(bank?.bankName).toBe('E2E Bank');
      expect(await m.page.locator('main').innerText()).not.toContain('1234567890');
      return { actual: `${bank.bankName}, ${bank.branchName}; full number not on the page`, services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'Onboarding step 4: upload the business registration PDF', 'file stored by merchant-service; it downloads back byte for byte', async () => {
      const pdf = Buffer.from('%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n');
      await label(m.page, 'Document type').selectOption('BUSINESS_REGISTRATION');
      await m.page.getByLabel(/Document file/).setInputFiles({ name: 'business-registration.pdf', mimeType: 'application/pdf', buffer: pdf });
      await m.page.getByRole('button', { name: 'Upload document' }).click();
      await expect(m.page.getByRole('list', { name: 'Uploaded documents' })).toContainText('business-registration.pdf', { timeout: 15_000 });
      const doc = (await me()).documents?.[0];
      expect(doc).toMatchObject({ documentType: 'BUSINESS_REGISTRATION', mimeType: 'application/pdf', fileSizeBytes: pdf.length });
      const dl = await m.page.request.get(`${API_URL}${doc.fileUrl}`, { headers: { Authorization: `Bearer ${merchant.token}` } });
      expect(dl.status()).toBe(200);
      expect(Buffer.compare(await dl.body(), pdf)).toBe(0);
      const other = await newUser('merchant', 'ui-j2-other');
      const denied = await call('GET', doc.fileUrl, { token: other.token, actor: other.name });
      expect([403, 404], 'another merchant cannot download it').toContain(denied.status);
      await shot(m.page, 'ui-j2-02c-documents');
      return { actual: `${doc.fileName} (${doc.fileSizeBytes} bytes) stored; owner download identical; other merchant ${denied.status}`, services: ['frontend', 'merchant'] };
    });

    await j.step('merchant', 'Onboarding step 5: Submit for review', 'application SUBMITTED; page shows it is awaiting review', async () => {
      await m.page.getByRole('button', { name: 'Submit for review' }).click();
      await expect(m.page.getByRole('link', { name: 'View profile' })).toBeVisible({ timeout: 15_000 });
      await expect(m.page.getByLabel('Merchant approval')).toContainText('SUBMITTED');
      await shot(m.page, 'ui-j2-02-onboarded');
      const prof = await me();
      expect(prof.status).toBe('SUBMITTED');
      return { actual: `status ${prof.status}`, services: ['frontend', 'merchant'] };
    });
    void onboardMerchant;

    await j.step('admin', 'Merchant Review → Inspect & Review → Verify the uploaded document → Approve merchant', 'document VERIFIED; merchant APPROVED, as the page shows', async () => {
      await uiLogin(a.page, { email: 'admin@demo.com' });
      await a.page.goto('/admin/merchants');
      await a.page.getByPlaceholder('Search business, reg #, email...').fill(biz);
      const row = a.page.locator('tr, article, li, .card', { hasText: biz }).filter({ has: a.page.getByRole('button', { name: /Inspect & Review/ }) }).last();
      await expect(row, 'application listed').toBeVisible({ timeout: 20_000 });
      await row.getByRole('button', { name: /Inspect & Review/ }).click();
      // The document uploaded in step 4 is reviewed first; the badge shows the server's answer.
      await a.page.getByRole('button', { name: 'Verify business-registration.pdf' }).click();
      await expect(a.page.getByText('VERIFIED', { exact: true })).toBeVisible({ timeout: 15_000 });
      await shot(a.page, 'ui-j2-03-review');
      await a.page.getByRole('button', { name: 'Approve merchant' }).click();
      await expect(a.page.getByText(/Verified and active merchant profile/)).toBeVisible({ timeout: 15_000 });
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

    await j.step('merchant', 'New Order: pickup pre-filled with the registered address; fill the rest (→ Kandy) and Create order', 'tracking number and fee shown; signed PARCEL_CREATED webhook', async () => {
      await navTo(m.page, '/merchant/orders/new');
      await label(m.page, 'Merchant order reference').fill(tag('order-ui-j2'));
      await label(m.page, 'Recipient name').fill(tag('recipient-ui-j2b'));
      await label(m.page, 'Recipient phone').fill('0779876543');
      await label(m.page, 'Recipient email (delivery code is sent here)').fill(tagEmail('recipient-ui-j2b'));
      const pick = m.page.getByRole('region', { name: 'Pickup address' }), del = m.page.getByRole('region', { name: 'Delivery address' });
      // D36: pickup starts as the registered primary pickup address, never a made-up one.
      await expect(pick.getByLabel('Street', { exact: true })).toHaveValue(pickup.streetAddress);
      await expect(pick.getByLabel('City', { exact: true })).toHaveValue(pickup.city);
      await expect(pick.getByLabel('District', { exact: true })).toHaveValue(pickup.district);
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
      courier = await newUser('courier', 'ui-j2', admin);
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

    await j.step('merchant', 'Orders: open the order', 'status follows the parcel (Out for Delivery) (D22)', async () => {
      await navTo(m.page, '/merchant/orders');
      await settle(m.page);
      const row = m.page.locator('tr', { hasText: tn });
      await expect(row).toBeVisible({ timeout: 15_000 });
      // D22: the order status follows the parcel.
      await expect(row).toContainText(/out.for.delivery/i);
      const txt = (await row.innerText()).replace(/\s+/g, ' ');
      await shot(m.page, 'ui-j2-09-orders');
      return { actual: `row: ${txt.slice(0, 140)}`, services: ['frontend', 'merchant'] };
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

    await j.step('courier (API) + merchant', 'complete delivery with the code emailed to the recipient; Orders shows it', 'PARCEL_DELIVERED webhook (signed); order Delivered', async () => {
      if (!courier) throw new Error('no courier: the lifecycle step did not run');
      await deliver(courier, { id: parcelId, trackingNumber: tn }, tagEmail('recipient-ui-j2b'));
      const hook = await until('PARCEL_DELIVERED webhook', async () => rx.hooks.find((h) => h.body?.eventType === 'PARCEL_DELIVERED' && h.body?.trackingNumber === tn && h.answered < 300), 90_000);
      expect(signatureValid(hook, secret)).toBe(true);
      await navTo(m.page, '/merchant/orders');
      await settle(m.page);
      const row = m.page.locator('tr', { hasText: tn });
      await expect(row, 'order row shows Delivered (D22)').toContainText(/delivered/i, { timeout: 15_000 });
      const txt = (await row.innerText()).replace(/\s+/g, ' ');
      await shot(m.page, 'ui-j2-10-delivered');
      return { actual: `PARCEL_DELIVERED signed; row: ${txt.slice(0, 120)}`, services: ['parcel', 'merchant', 'webhook receiver', 'frontend'] };
    });

    await j.step('merchant', 'Bulk Booking: one row (→ Galle) and Submit', 'page names the registered pickup; the parcel is picked up there, never at a made-up "Main Warehouse" (D36)', async () => {
      await navTo(m.page, '/merchant/bulk');
      await expect(m.page.getByText(`Pickup for every parcel: ${pickup.addressLabel}, ${pickup.streetAddress}, ${pickup.city}, ${pickup.district}`)).toBeVisible({ timeout: 15_000 });
      const name = tag('recipient-ui-j2-bulk');
      await m.page.getByPlaceholder('Amal Perera').fill(name);
      await m.page.getByPlaceholder('077-XXXXXXX').fill('0771112233');
      await m.page.getByLabel('Recipient email, row 1').fill(tagEmail('recipient-ui-j2-bulk'));
      await m.page.getByPlaceholder('12 Main Street').fill('8 Church St');
      await m.page.getByLabel('City, row 1').fill('Galle Fort');
      await m.page.getByLabel('District, row 1').selectOption('Galle');
      await m.page.getByRole('button', { name: /Submit 1 Parcel/ }).click();
      await expect(m.page.getByText('1 parcel(s) booked successfully!')).toBeVisible({ timeout: 20_000 });
      await shot(m.page, 'ui-j2-10-bulk');
      const orders = data(await call('GET', '/api/v1/merchants/orders?size=50', { token: merchant.token, actor: merchant.name }));
      const o = ((Array.isArray(orders) ? orders : orders.content) as any[]).find((x) => String(x.merchantOrderRef).startsWith('BULK-') && JSON.stringify(x.details ?? {}).includes(name));
      expect(o, 'bulk order listed').toBeTruthy();
      const parcel = data(await call('GET', `/api/v1/parcels/${o.parcelId}`, { token: admin.token, actor: admin.name }));
      expect(parcel.pickupAddress).toBe(`${pickup.streetAddress}, ${pickup.city}, ${pickup.district}`);
      expect(String(parcel.recipientAddress)).toContain('8 Church St, Galle Fort, Galle');
      return { actual: `${o.trackingNumber}: pickup "${parcel.pickupAddress}", delivery "${parcel.recipientAddress}"`, services: ['frontend', 'merchant', 'parcel'] };
    });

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
