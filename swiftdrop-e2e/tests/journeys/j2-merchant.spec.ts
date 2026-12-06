import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { newUser, seed, type Actor } from '../../src/actors';
import { tag, tagEmail } from '../../src/env';
import { onboardMerchant } from '../../src/fixtures';
import { deliver, jobFor, readyCourier, status, until } from '../../src/lifecycle';
import { startReceiver, signatureValid } from '../../src/webhook-receiver';
import { Journey, describe, view } from '../../src/journey';
import { LOCAL, queues, redeliverToQueue } from '../../src/local';

test.describe.configure({ mode: 'serial' });

const J = new Journey('j2-merchant', 'Journey 2: merchant path');
const PORT = 18991;
let rx: Awaited<ReturnType<typeof startReceiver>>;
let admin: Actor, dispatcher: Actor, merchant: Actor, courier: Actor;
let merchantId = '', apiKey = '', secret = '', orderId = '', tn = '', parcelId = '';

/** Structured addresses: the district decides the price and the dispatch zone (text-only addresses are refused, D20). */
const RECIPIENT_EMAIL = tagEmail('j2-recipient');
const order = (ref: string) => ({
  merchantOrderRef: ref, recipientName: tag('j2-recipient'), recipientPhone: '0771234567', recipientEmail: RECIPIENT_EMAIL,
  pickupAddress: { street: '45 Galle Rd', city: 'Colombo', district: 'Colombo', postalCode: '00300' },
  deliveryAddress: { street: '12 Temple Rd', city: 'Kandy', district: 'Kandy', postalCode: '20000' },
  description: 'e2e j2 order', weightKg: 2.5, size: 'STANDARD', fragile: false, paymentMethod: 'COD',
});
const hooksFor = (type: string) => rx.hooks.filter((h) => h.body?.eventType === type && h.body?.trackingNumber === tn);

test.beforeAll(async () => { rx = await startReceiver(PORT, { keepAliveMs: 300_000 }); });
test.afterAll(async () => { await rx?.close(); J.save(); });

test('journey 2: merchant onboarding -> API order -> delivery with signed webhooks', async () => {
  admin = await seed('admin'); dispatcher = await newUser('dispatcher', 'j2', admin);

  await J.step('merchant', 'register and complete onboarding', 'application submitted, pending review', async () => {
    merchant = await newUser('merchant', 'j2');
    merchantId = (await onboardMerchant(merchant, 'j2')).id;
    const me = data(await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name }));
    return { actual: `merchant ${merchantId.slice(0, 8)} status ${me.status ?? me.onboardingStatus}`, services: ['auth', 'merchant'] };
  });
  await J.step('admin', 'review queue shows the merchant; approve it', 'listed as pending; approved', async () => {
    const pending = await call('GET', '/api/v1/merchants/admin/pending?size=200', { token: admin.token, actor: admin.name });
    expect(JSON.stringify(pending.body)).toContain(merchantId);
    const r = await call('POST', `/api/v1/merchants/admin/${merchantId}/approve`, { token: admin.token, actor: admin.name, body: { pricingTier: 'STANDARD' } });
    expect(r.status, show(r)).toBeLessThan(300);
    const audit = await call('GET', `/api/v1/merchants/admin/${merchantId}/audit-logs`, { token: admin.token, actor: admin.name });
    return { actual: `approved; audit log ${audit.status}, ${JSON.stringify(data(audit)).length} bytes`, services: ['merchant'] };
  });
  await J.step('merchant', 'generate an API key', 'raw key shown once', async () => {
    const r = await call('POST', `/api/v1/merchants/${merchantId}/credentials`, { token: merchant.token, actor: merchant.name, body: { label: 'e2e j2' } });
    expect(r.status, show(r)).toBe(201);
    apiKey = data(r).rawApiKey;
    expect(apiKey).toMatch(/^sk_live_/);
    return { actual: `key ${data(r).keyPrefix}… issued`, services: ['merchant'] };
  });
  await J.step('merchant', 'register the webhook endpoint (harness receiver)', '201 with a signing secret shown once', async () => {
    const r = await call('POST', `/api/v1/merchants/${merchantId}/webhooks`, { token: merchant.token, actor: merchant.name,
      body: { url: rx.url, description: 'e2e j2', subscribedEvents: ['PARCEL_CREATED', 'PARCEL_ASSIGNED', 'PARCEL_PICKED_UP', 'PARCEL_IN_TRANSIT', 'PARCEL_OUT_FOR_DELIVERY', 'PARCEL_DELIVERED', 'PARCEL_DELIVERY_FAILED'] } });
    expect(r.status, show(r)).toBe(201);
    secret = data(r).secret;
    expect(secret).toMatch(/^whsec_/);
    return { actual: `endpoint ${String(data(r).id).slice(0, 8)} → ${rx.url}`, services: ['merchant'] };
  });
  await J.step('merchant', 'create an order with the API key, then retry it', 'same order and tracking number both times', async () => {
    const body = order(tag('j2-order'));
    const headers = { 'X-API-Key': apiKey, 'Idempotency-Key': `idem-${body.merchantOrderRef}` };
    const a = await call('POST', '/api/v1/merchants/orders', { headers, body, actor: 'merchant-api-key' });
    expect(a.status, show(a)).toBe(201);
    const b = await call('POST', '/api/v1/merchants/orders', { headers, body, actor: 'merchant-api-key-retry' });
    expect(b.status, show(b)).toBeLessThan(300);
    expect(data(b).id).toBe(data(a).id);
    ({ id: orderId, trackingNumber: tn, parcelId } = data(a));
    const quote = await call('POST', '/api/v1/pricing/estimate', { body: { fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: 2.5 } });
    const fee = Number(data(a).totalFee ?? data(a).deliveryFee ?? data(a).fee);
    expect(fee, 'priced Colombo -> Kandy').toBe(Number(quote.body.totalEstimatedFee));
    return { actual: `${a.status} then ${b.status}, order ${orderId.slice(0, 8)}, ${tn}, fee ${fee}`, services: ['merchant', 'parcel', 'pricing'] };
  });
  await J.step('system', 'booking fans out; PARCEL_CREATED webhook arrives signed', 'dispatch job, tracking, signed webhook, no DLQ', async () => {
    const v = await until('fan-out', async () => { const x = await view(tn, parcelId, admin, dispatcher); return x.job === 'PENDING_DISPATCH' && x.tracking === 'pending' ? x : undefined; });
    const h = await until('PARCEL_CREATED webhook', async () => hooksFor('PARCEL_CREATED')[0], 30_000);
    expect(signatureValid(h, secret)).toBe(true);
    expect(h.body.merchantId).toBe(merchantId);
    expect(v.dlq).toBe(0);
    return { actual: `${describe(v)}; webhook PARCEL_CREATED signature valid`, services: ['parcel', 'dispatch', 'tracking', 'merchant (webhook)', 'rabbitmq'] };
  });
  await J.step('dispatcher + courier', 'assign and accept', 'parcel assigned; PARCEL_ASSIGNED webhook signed', async () => {
    courier = await newUser('courier', 'j2', admin);
    const { courierId } = await readyCourier(courier);
    const j = await jobFor(dispatcher, tn);
    expect((await call('POST', `/api/v1/dispatch/jobs/${j.id}/assign`, { token: dispatcher.token, actor: dispatcher.name, body: { courierId } })).status).toBeLessThan(300);
    expect((await call('POST', `/api/v1/dispatch/courier/jobs/${j.id}/decision`, { token: courier.token, actor: courier.name, body: { accept: true } })).status).toBeLessThan(300);
    const v = await until('assigned', async () => { const x = await view(tn, parcelId, admin, dispatcher); return x.parcel === 'assigned' ? x : undefined; });
    const h = await until('PARCEL_ASSIGNED webhook', async () => hooksFor('PARCEL_ASSIGNED')[0], 30_000);
    expect(signatureValid(h, secret)).toBe(true);
    return { actual: `${describe(v)}; PARCEL_ASSIGNED x${hooksFor('PARCEL_ASSIGNED').length}`, services: ['dispatch', 'parcel', 'tracking', 'merchant (webhook)'] };
  });
  for (const [s, ev] of [['picked_up', 'PARCEL_PICKED_UP'], ['in_transit', 'PARCEL_IN_TRANSIT'], ['out_for_delivery', 'PARCEL_OUT_FOR_DELIVERY']]) {
    await J.step('courier', `set status ${s}`, `parcel ${s}; ${ev} webhook signed`, async () => {
      expect((await status(courier, parcelId, s)).status).toBeLessThan(300);
      const v = await until(s, async () => { const x = await view(tn, parcelId, admin, dispatcher); return x.parcel === s && x.tracking === s ? x : undefined; });
      const h = await until(`${ev} webhook`, async () => hooksFor(ev)[0], 30_000);
      expect(signatureValid(h, secret)).toBe(true);
      expect(v.dlq).toBe(0);
      return { actual: `${describe(v)}; ${ev} x${hooksFor(ev).length}`, services: ['parcel', 'dispatch', 'tracking', 'merchant (webhook)'] };
    });
  }
  await J.step('courier + recipient', 'OTP emailed to the order recipient; verify, photo, complete', 'DELIVERED; PARCEL_DELIVERED webhook signed', async () => {
    const res = await deliver(courier, { id: parcelId, trackingNumber: tn }, RECIPIENT_EMAIL);
    const v = await until('delivered', async () => { const x = await view(tn, parcelId, admin, dispatcher); return x.parcel === 'delivered' && x.tracking === 'delivered' ? x : undefined; });
    const h = await until('PARCEL_DELIVERED webhook', async () => hooksFor('PARCEL_DELIVERED')[0], 30_000);
    expect(signatureValid(h, secret)).toBe(true);
    expect(v.dlq).toBe(0);
    return { actual: `code emailed to ${res.receipt.destinationMasked} (${res.mail.subject}); ${describe(v)}; PARCEL_DELIVERED x${hooksFor('PARCEL_DELIVERED').length}`, services: ['parcel', 'mailpit', 'tracking', 'merchant (webhook)'] };
  });

  await J.step('merchant', 'dashboard shows the order and its status', 'order listed; status follows the parcel (DELIVERED) (D22)', async () => {
    const list = data(await call('GET', '/api/v1/merchants/orders?size=50', { token: merchant.token, actor: merchant.name }));
    const row = (list.content ?? list).find((o: any) => o.id === orderId);
    expect(row).toBeTruthy();
    const one = await until('order DELIVERED', async () => {
      const o = data(await call('GET', `/api/v1/merchants/orders/${orderId}`, { headers: { 'X-API-Key': apiKey }, actor: 'merchant-api-key' }));
      return o.status === 'DELIVERED' ? o : undefined;
    });
    return { actual: `listed with ${tn}; order status ${one.status}, as the parcel`, services: ['merchant'] };
  });
  await J.step('merchant', 'delivery log shows every webhook delivered', 'one SUCCESS delivery per event, none failed', async () => {
    const d = data(await call('GET', `/api/v1/merchants/${merchantId}/webhooks/deliveries?size=50`, { token: merchant.token, actor: merchant.name }));
    const rows = (d.content ?? d) as any[];
    const ids = new Set(rx.hooks.filter((h) => h.body?.trackingNumber === tn).map((h) => h.headers['x-swiftdrop-event-id']));
    const mine = rows.filter((x) => ids.has(x.eventId));
    expect(mine.length).toBe(ids.size);
    expect(mine.every((x) => x.status === 'SUCCESS'), JSON.stringify(mine.map((x) => [x.eventType, x.status]))).toBe(true);
    const signedOk = rx.hooks.filter((h) => h.body?.trackingNumber === tn).every((h) => signatureValid(h, secret));
    expect(signedOk).toBe(true);
    const types = rx.hooks.filter((h) => h.body?.trackingNumber === tn).map((h) => h.body.eventType);
    return { actual: `${mine.length} deliveries all SUCCESS; received ${types.join(', ')}; all signatures valid`, services: ['merchant', 'harness receiver'] };
  });
  await J.step('anyone', 'a tampered payload or a wrong secret fails verification', 'signature check rejects it', async () => {
    const h = rx.hooks.find((x) => x.body?.trackingNumber === tn)!;
    expect(signatureValid({ ...h, raw: h.raw.replace(tn, 'SWF-2026-FFFFFFFF') }, secret)).toBe(false);
    expect(signatureValid(h, 'whsec_wrong')).toBe(false);
    return { actual: 'tampered body and wrong secret both rejected', services: ['harness receiver'] };
  });
});

test('D22: the merchant order status follows its parcel; redelivered and late events change nothing', async () => {
  const get = async () => data(await call('GET', `/api/v1/merchants/orders/${orderId}`, { headers: { 'X-API-Key': apiKey }, actor: 'merchant-api-key' }));
  expect((await get()).status).toBe('DELIVERED');
  test.skip(!LOCAL, 'redelivery needs the local broker');
  // The original parcel events, as the broker would redeliver them: in-transit (older) and delivered again.
  const original = (type: string) => hooksFor(type)[0]?.body?.data;
  const inTransit = original('PARCEL_IN_TRANSIT'), delivered = original('PARCEL_DELIVERED');
  expect(inTransit?.eventId && delivered?.eventId, 'original events captured by the receiver').toBeTruthy();
  const webhooksBefore = rx.hooks.filter((h) => h.body?.trackingNumber === tn).length;
  await redeliverToQueue('merchant.webhook.queue', inTransit);
  await redeliverToQueue('merchant.webhook.queue', delivered);
  await until('merchant queue drained', async () => (queues()['merchant.webhook.queue']?.messages === 0 ? true : undefined), 30_000);
  await new Promise((r) => setTimeout(r, 2000));
  expect((await get()).status, 'still DELIVERED: the late in-transit and the repeated delivered event change nothing').toBe('DELIVERED');
  expect(rx.hooks.filter((h) => h.body?.trackingNumber === tn).length, 'no webhook sent again').toBe(webhooksBefore);
  expect(queues()['merchant.webhook.dlq']?.messages ?? 0, 'nothing dead-lettered').toBe(0);
});
