import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { tag, tagEmail } from '../../src/env';
import { apiOrder, approvedMerchant } from '../../src/fixtures';
import { newUser, seed, type Actor } from '../../src/actors';
import { book, booking, until } from '../../src/lifecycle';
import { LOCAL, sql } from '../../src/local';

test.describe.configure({ mode: 'serial' });

const ZONES = ['ZONE_WP_COLOMBO', 'ZONE_WP_SUBURB', 'ZONE_CP_KANDY', 'ZONE_SP_GALLE'];
const estimate = (body: object) => call('POST', '/api/v1/pricing/estimate', { body, actor: 'anonymous-estimate' });

test.describe('pricing-service', () => {
  test('estimate for every zone pair and several weights; unpriced routes say so (404)', async () => {
    const unpriced: string[] = [];
    for (const from of ZONES) for (const to of ZONES) for (const w of [0.05, 1, 2.5, 20]) {
      const r = await estimate({ fromZoneCode: from, toZoneCode: to, weightKg: w });
      if (r.status === 404 && /No delivery route/.test(r.body.message)) { if (w === 1) unpriced.push(`${from}->${to}`); continue; }
      expect(r.status, `${from}->${to} ${w}kg: ${show(r)}`).toBe(200);
      expect(Number(r.body.totalEstimatedFee)).toBeGreaterThan(0);
    }
    test.info().annotations.push({ type: 'route coverage', description: `unpriced pairs (P3 seed data): ${unpriced.join(', ') || 'none'}` });
    for (const z of ZONES) expect(unpriced, 'every zone reaches Colombo').not.toContain(`${z}->ZONE_WP_COLOMBO`);
    const r = await estimate({ fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: 2.5 });
    expect(Number(r.body.totalEstimatedFee)).toBeGreaterThanOrEqual(Number(r.body.baseFee));
  });

  test('invalid estimate input is refused', async () => {
    for (const [body, codes] of [
      [{ fromZoneCode: 'ZONE_NOPE', toZoneCode: 'ZONE_CP_KANDY', weightKg: 1 }, [400, 404]],
      [{ fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: 0 }, [400]],
      [{ fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: -1 }, [400]],
      [{ toZoneCode: 'ZONE_CP_KANDY', weightKg: 1 }, [400]],
      [{ fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY' }, [400]],
    ] as [object, number[]][]) {
      const r = await estimate(body);
      expect(codes, `${JSON.stringify(body)} -> ${show(r)}`).toContain(r.status);
    }
  });

  test('zones admin CRUD is ADMIN only', async () => {
    const admin = await seed('admin');
    const code = `ZONE_E2E_${Date.now().toString().slice(-6)}`;
    for (const role of ['dispatcher', 'customer', 'courier', 'merchant'] as const) {
      const a = await seed(role);
      for (const [m, path, body] of [['GET', '/api/v1/zones/admin/all'], ['GET', '/api/v1/zones/admin/rates'],
        ['POST', '/api/v1/zones/admin', { name: tag('zone'), code }]] as [string, string, unknown?][]) {
        const r = await call(m, path, { token: a.token, body, actor: a.name });
        expect(r.status, `${role} ${m} ${path}: ${show(r)}`).toBe(403);
      }
    }
    expect((await call('POST', '/api/v1/zones/admin', { body: { name: 'x', code } })).status).toBe(401);
    const created = await call('POST', '/api/v1/zones/admin', { token: admin.token, actor: admin.name, body: { name: tag('zone'), code, isActive: false } });
    expect([200, 201], show(created)).toContain(created.status);
    const id = data(created).id;
    const upd = await call('PUT', `/api/v1/zones/admin/${id}`, { token: admin.token, actor: admin.name, body: { name: tag('zone-renamed'), code, isActive: false } });
    expect(upd.status, show(upd)).toBe(200);
    const pub = await call('GET', '/api/v1/zones');
    expect(JSON.stringify(pub.body), 'inactive zone hidden from public list').not.toContain(code);
  });
});

test.describe('parcel-service', () => {
  let customer: Actor;
  test.beforeAll(async () => { customer = await newUser('customer', 'booker'); });

  test('booking: fee computed by pricing-service, not taken from the client; fields stored; CREATED', async () => {
    const quote = await estimate({ fromZoneCode: 'ZONE_WP_COLOMBO', toZoneCode: 'ZONE_CP_KANDY', weightKg: 2.5 });
    const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name,
      body: { ...booking('fee'), totalFee: 1, fee: 1, price: 1, baseFee: 1, status: 'delivered', courierId: 'cou_hijack' } });
    expect(r.status, show(r)).toBe(201);
    const p = data(r);
    expect(Number(p.totalFee)).toBe(Number(quote.body.totalEstimatedFee));
    expect(p.status).toBe('CREATED');
    expect(p.trackingNumber).toMatch(/^SWF-\d{4}-[0-9A-F]{8}$/);
    expect(p.courierId ?? null).toBeNull();
    const got = data(await call('GET', `/api/v1/parcels/${p.id}`, { token: customer.token, actor: customer.name }));
    expect(got.recipientName).toBe(tag('recipient-fee'));
    expect(got.senderName ?? got.sender?.name).toBe(tag('sender-fee'));
    expect(got.recipientAddress ?? got.deliveryAddress).toContain('Temple Rd');
  });

  test('tracking numbers are unique across bookings', async () => {
    const tns = new Set<string>();
    for (let i = 0; i < 5; i++) tns.add((await book(customer, `uniq-${i}`)).trackingNumber);
    expect(tns.size).toBe(5);
  });

  test('outbox row written with the parcel and published as parcel.created; exactly one dispatch job', async () => {
    test.skip(!LOCAL, 'database check: local stack only');
    const p = await book(customer, 'outbox');
    const rows = await until('outbox published', async () => {
      const r = sql('parcel_db', `select event_type, status from outbox_events where aggregate_id = '${p.id}'`);
      return r.length && r.every(([, s]) => s === 'PUBLISHED') ? r : undefined;
    });
    expect(rows.map(([t]) => t)).toEqual(['PARCEL_CREATED']);
    await until('dispatch job', async () => sql('dispatcherdb', `select count(*) from dispatch_jobs where tracking_number = '${p.trackingNumber}'`)[0][0] === '1' || undefined);
    await new Promise((r) => setTimeout(r, 2000));
    expect(sql('dispatcherdb', `select count(*) from dispatch_jobs where tracking_number = '${p.trackingNumber}'`)[0][0]).toBe('1');
  });

  test('booking validation: 400 on bad input, 401 anonymous', async () => {
    for (const over of [{ recipientName: '' }, { recipientPhone: '' }, { recipientEmail: '' }, { recipientEmail: undefined }, { recipientEmail: 'not-an-email' }, { weightKg: 0 }, { weightKg: -1 },
      { recipientAddress: '' }, { pickupAddress: '' }]) {
      const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('invalid', over) });
      expect(r.status, `${JSON.stringify(over)} -> ${show(r)}`).toBe(400);
    }
    expect((await call('POST', '/api/v1/parcels', { body: booking('anon') })).status).toBe(401);
  });

  test('a new booking needs the recipient email, and the 400 says why', async () => {
    const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('no-email', { recipientEmail: undefined }) });
    expect(r.status, show(r)).toBe(400);
    expect(String(r.body?.message)).toMatch(/Recipient email is required: the delivery code is emailed to the recipient/);
  });

  test('D16: only customers can book customer parcels; merchants book through the order API', async () => {
    const results: string[] = [];
    for (const role of ['courier', 'dispatcher', 'merchant', 'admin'] as const) {
      const a = await seed(role);
      const r = await call('POST', '/api/v1/parcels', { token: a.token, actor: a.name, body: booking(`as-${role}`) });
      results.push(`${role}=${r.status}`);
    }
    test.info().annotations.push({ type: 'D16', description: results.join(' ') });
    expect(results.every((x) => x.endsWith('=403')), results.join(' ')).toBe(true);
    const mine = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('as-customer') });
    expect(mine.status, show(mine)).toBe(201);
    // The service role merchant-service uses is not one a person can sign up for.
    const r = await call('POST', '/api/v1/auth/register', { body: { name: 'svc', email: tagEmail('svc-role'), password: 'Passw0rd!e2e', role: 'merchant_service' } });
    expect(r.status === 400 || String(r.body?.role ?? '').toLowerCase() === 'customer', `register as merchant_service -> ${show(r)}`).toBe(true);
    // The merchant path still books (merchant-service calls parcel-service with its service role).
    const m = await approvedMerchant('d16', await seed('admin'));
    const order = await apiOrder(m.apiKey, 'd16');
    expect(order.trackingNumber).toMatch(/^SWF-/);
  });

  test('D15: booking an unknown zone or unpriced route is a client error, not 503 "pricing unavailable"', async () => {
    // An unpriced route between two known zones depends on the environment's rate table (Kandy -> Galle has no rate
    // in the seed data but has one on AWS), so ask pricing-service first and only book a route it refuses.
    const route = { fromZoneCode: 'ZONE_CP_KANDY', toZoneCode: 'ZONE_SP_GALLE' };
    const quote = await estimate({ ...route, weightKg: 1.5, deliveryType: 'STANDARD' });
    const cases: Record<string, string>[] = [{ fromZoneCode: 'ZONE_NOPE' }];
    if (quote.status >= 400 && quote.status < 500) cases.push(route);
    else test.info().annotations.push({ type: 'D15', description: `route ${route.fromZoneCode}->${route.toZoneCode} is priced here (${quote.status}): not booked` });
    for (const over of cases) {
      const r = await call('POST', '/api/v1/parcels', { token: customer.token, actor: customer.name, body: booking('zone', over) });
      test.info().annotations.push({ type: 'D15', description: `${JSON.stringify(over)} -> ${r.status} ${r.body?.message}` });
      expect(r.status, show(r)).toBe(400); // D15 fixed: a client error, with pricing's reason
      expect(String(r.body?.message ?? '')).toMatch(/^Cannot price this booking/);
    }
  });

  test('customer list shows only own parcels; admin views are staff-only', async () => {
    const mine = await call('GET', '/api/v1/parcels/customer/me?size=100', { token: customer.token, actor: customer.name });
    expect(mine.status).toBe(200);
    const list = data(mine).content ?? data(mine);
    expect(list.length).toBeGreaterThan(0);
    for (const p of list) expect(JSON.stringify(p)).toContain('e2e-'); // only this run's tagged customer parcels
    for (const path of ['/api/v1/parcels/admin/all', '/api/v1/parcels/admin/summary', '/api/v1/parcels/admin/daily-volume']) {
      for (const role of ['admin', 'dispatcher'] as const) {
        const a = await seed(role);
        expect((await call('GET', path, { token: a.token, actor: a.name })).status, `${role} ${path}`).toBe(200);
      }
      expect((await call('GET', path, { token: customer.token, actor: customer.name })).status, `customer ${path}`).toBe(403);
    }
  });
});
