import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { seed } from '../../src/actors';
import { apiOrder, approvedMerchant } from '../../src/fixtures';
import { until } from '../../src/lifecycle';
import { LOCAL, queues } from '../../src/local';
import { startReceiver, signatureValid } from '../../src/webhook-receiver';
import { Journey } from '../../src/journey';

/**
 * Journey 5 takes ~43 minutes: merchant-service retries at +30 s, +2 min, +10 min, +30 min (5 attempts, hard-coded)
 * before marking a delivery FAILED. Opt in with E2E_LONG=1.
 */
test.skip(process.env.E2E_LONG !== '1', 'long journey (~45 min): set E2E_LONG=1');
test.describe.configure({ mode: 'serial' });
const J = new Journey('j5-webhook-resilience', 'Journey 5: webhook resilience');
let rx: Awaited<ReturnType<typeof startReceiver>>;
test.beforeAll(async () => { rx = await startReceiver(18995, { keepAliveMs: 3_600_000 }); });
test.afterAll(async () => { await rx?.close(); J.save(); });

test('journey 5: endpoint fails -> retries -> FAILED -> replay -> delivered', async () => {
  test.setTimeout(60 * 60_000);
  const admin = await seed('admin');
  const m = await approvedMerchant('j5', admin, rx.url);
  const deliveries = async () => (data(await call('GET', `/api/v1/merchants/${m.merchantId}/webhooks/deliveries?size=50`, { token: m.merchant.token, actor: m.merchant.name })).content ?? []) as any[];
  const created = (tn: string) => rx.hooks.filter((h) => h.body?.trackingNumber === tn && h.body?.eventType === 'PARCEL_CREATED');
  let tns: string[] = [];

  await J.step('merchant endpoint', 'start answering 500; two API orders are placed', 'first attempt of each PARCEL_CREATED gets 500; delivery RETRYING', async () => {
    rx.state.respond = 500;
    tns = [(await apiOrder(m.apiKey, 'j5-a')).trackingNumber, (await apiOrder(m.apiKey, 'j5-b')).trackingNumber];
    await until('first attempts', async () => tns.every((t) => created(t).length >= 1) || undefined, 30_000);
    const d = await until('retrying', async () => { const x = await deliveries(); return x.filter((y) => y.status === 'RETRYING').length >= 2 ? x : undefined; }, 30_000);
    return { actual: `attempt 1 -> 500 for both; ${d.filter((y) => y.status === 'RETRYING').length} RETRYING`, services: ['merchant', 'harness receiver'] };
  });
  await J.step('merchant-service', 'retries with backoff until it gives up', '5 attempts at ~+30 s, +2 min, +10 min, +30 min; then FAILED', async () => {
    const d = await until('FAILED', async () => { const x = await deliveries(); const f = x.filter((y) => y.status === 'FAILED'); return f.length >= 2 ? x : undefined; }, 50 * 60_000, 30_000);
    const gaps = tns.map((t) => created(t).map((h) => h.at)).map((ts) => ts.slice(1).map((x, i) => Math.round((x - ts[i]) / 1000)));
    for (const t of tns) {
      const hs = created(t);
      expect(hs.length).toBe(5);
      expect(new Set(hs.map((h) => h.headers['x-swiftdrop-event-id'])).size, 'same event id on every retry').toBe(1);
      expect(hs.every((h) => signatureValid(h, m.secret, 3600))).toBe(true);
    }
    const dlq = LOCAL ? queues()['merchant.webhook.dlq']?.messages : -1;
    return { actual: `5 attempts each, gaps (s) ${JSON.stringify(gaps)}; status FAILED; same event id, all signed; merchant.webhook.dlq=${dlq} (failed deliveries are kept in merchant_webhook_deliveries, not the broker DLQ)`, services: ['merchant', 'harness receiver', 'rabbitmq'] };
  });
  await J.step('merchant', 'fix the endpoint and replay delivery A', 'delivered once more with the same event id and a fresh signature; SUCCESS', async () => {
    rx.state.respond = 200;
    const a = (await deliveries()).find((x) => x.status === 'FAILED' && JSON.stringify(x).includes(created(tns[0])[0].headers['x-swiftdrop-event-id']))
      ?? (await deliveries()).find((x) => x.status === 'FAILED');
    const r = await call('POST', `/api/v1/merchants/${m.merchantId}/webhooks/deliveries/${a.id}/retry`, { token: m.merchant.token, actor: m.merchant.name });
    expect(r.status, show(r)).toBeLessThan(300);
    const ok = await until('replayed A', async () => { const x = (await deliveries()).find((y) => y.id === a.id); return x?.status === 'SUCCESS' ? x : undefined; }, 120_000, 3_000);
    const last = rx.hooks.at(-1)!;
    expect(last.answered).toBe(200);
    expect(signatureValid(last, m.secret)).toBe(true);
    return { actual: `retry -> ${r.status}; delivery SUCCESS after ${ok.attemptCount} attempts`, services: ['merchant', 'harness receiver'] };
  });
  await J.step('admin', 'replay delivery B for the merchant', 'admin may replay; SUCCESS', async () => {
    const b = (await deliveries()).find((x) => x.status === 'FAILED');
    const r = await call('POST', `/api/v1/merchants/${m.merchantId}/webhooks/deliveries/${b.id}/retry`, { token: admin.token, actor: admin.name });
    const ok = r.status < 300 ? await until('replayed B', async () => { const x = (await deliveries()).find((y) => y.id === b.id); return x?.status === 'SUCCESS' ? x : undefined; }, 120_000, 3_000) : undefined;
    return { actual: `admin retry -> ${r.status} ${r.body?.message ?? ''}; ${ok ? 'SUCCESS' : 'not replayed'}`, services: ['merchant'] };
  });
  await J.step('merchant', 'replaying a delivered webhook is refused', '409/400', async () => {
    const s = (await deliveries()).find((x) => x.status === 'SUCCESS');
    const r = await call('POST', `/api/v1/merchants/${m.merchantId}/webhooks/deliveries/${s.id}/retry`, { token: m.merchant.token, actor: m.merchant.name });
    expect([400, 409]).toContain(r.status);
    return { actual: `${r.status} "${r.body?.message}"`, services: ['merchant'] };
  });
});
