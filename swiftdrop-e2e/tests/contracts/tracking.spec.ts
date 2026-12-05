import { expect, test } from '@playwright/test';
import { call, data } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { assignAndAccept, book, readyCourier, status, statusSequence, until } from '../../src/lifecycle';

test('history is chronological, ends at the parcel status, and is the same for the owner and public views (polling fallback)', async () => {
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  const customer = await newUser('customer', 'track'), courier = await newUser('courier', 'track', admin);
  const p = await book(customer, 'track');
  await until('booking visible', async () => ((await call('GET', `/api/v1/tracking/public/${p.trackingNumber}`)).status === 200 || undefined));
  await new Promise((r) => setTimeout(r, 4000)); // let the dispatch "job created" event land first (see P3 note on ordering)
  const { courierId } = await readyCourier(courier);
  await assignAndAccept(dispatcher, courier, courierId, p, customer);
  for (const s of ['picked_up', 'in_transit', 'out_for_delivery']) await status(courier, p.id, s);
  const owner = await until('tracking caught up', async () => {
    const t = data(await call('GET', `/api/v1/tracking/${p.trackingNumber}`, { token: customer.token, actor: customer.name }));
    return t.currentStatus === 'out_for_delivery' ? t : undefined;
  });
  const times = owner.timeline.map((e: any) => Date.parse(e.timestamp));
  expect(times, 'chronological').toEqual([...times].sort((a, b) => a - b));
  const { seq, late } = statusSequence(owner.timeline);
  if (late) test.info().annotations.push({ type: 'D7', description: 'late Booking Confirmed after assignment' });
  expect(seq).toEqual(['pending', 'assigned', 'picked_up', 'in_transit', 'out_for_delivery']);
  const parcel = data(await call('GET', `/api/v1/parcels/${p.id}`, { token: customer.token, actor: customer.name }));
  expect(String(parcel.status).toLowerCase()).toBe(owner.currentStatus);
  const pub = (await call('GET', `/api/v1/tracking/public/${p.trackingNumber}`)).body;
  expect(pub.currentStatus).toBe(owner.currentStatus);
  expect(statusSequence(pub.timeline).seq).toEqual(seq);
  expect((await call('GET', '/api/v1/tracking/public/SWF-2026-00000000')).status).toBe(404);
});

test('D19: reconnecting to a stream right after the previous one was closed never fails', async () => {
  // D19 (P3): a stream the client closes is only released when the next 20 s heartbeat write fails. Effects:
  // intermittent (0-10%) 502 from nginx / socket closed by the gateway on the next request, and abandoned streams
  // count against the 200-per-parcel cap ("Too many viewers", 503) and the 5-per-user cap (429).
  // Too intermittent for an expected-fail test: opt in with E2E_REPRO_D19=1 (regression test for the Phase 6 fix;
  // expects zero failures over 200 rounds).
  test.skip(process.env.E2E_REPRO_D19 !== '1', 'D19 repro is opt-in (E2E_REPRO_D19=1)');
  test.setTimeout(300_000);
  const customer = await newUser('customer', 'sse-abort');
  const p = await book(customer, 'sse-abort');
  await until('public tracking', async () => ((await call('GET', `/api/v1/tracking/public/${p.trackingNumber}`)).status === 200 || undefined));
  const url = `${process.env.API_URL ?? process.env.BASE_URL ?? 'http://localhost:15173'}/api/v1/tracking/public/${p.trackingNumber}/stream`;
  const codes: Record<string, number> = {};
  // Pattern of a tracking page being left and reopened: open a stream, close it, reopen it, then a normal GET.
  const open = async (u: string) => {
    const ctl = new AbortController();
    let status = 'ERR';
    try { status = String((await fetch(u, { signal: ctl.signal, headers: { Authorization: `Bearer ${customer.token}` } })).status); } catch { /* socket closed */ }
    ctl.abort();
    return status;
  };
  const ROUNDS = 200;
  for (let i = 0; i < ROUNDS; i++) {
    const ctl = new AbortController();
    await fetch(url, { signal: ctl.signal }).catch(() => undefined);
    ctl.abort();
    for (const u of [url, url.replace(/\/stream$/, '')]) { const s = await open(u); codes[s] = (codes[s] ?? 0) + 1; }
  }
  test.info().annotations.push({ type: 'D19', description: JSON.stringify(codes) });
  expect(codes).toEqual({ 200: ROUNDS * 2 });
});
