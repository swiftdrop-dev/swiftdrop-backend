import { expect, test } from '@playwright/test';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { call, data, show } from '../../src/api';
import { API_URL, RUN_ID } from '../../src/env';
import { newUser, seed, type Actor } from '../../src/actors';
import { onboardMerchant, merchantOrder } from '../../src/fixtures';
import { assignAndAccept, book, readyCourier, until } from '../../src/lifecycle';
import { scan, type Endpoint } from '../../src/endpoints';
import { renderMap, type Measured } from '../../src/endpoint-map';

/**
 * Item 0: measured access for every endpoint, as anonymous, each role, and a same-role wrong owner.
 * GETs use real tagged resources; mutating calls use non-existent ids or an empty body so nothing but
 * tagged data can change. Writes artifacts/<run>/access-matrix.json; E2E_WRITE_MAP=1 regenerates docs/endpoint-map.md.
 */
const ZERO = '00000000-0000-0000-0000-000000000000';
const ROLES = ['anonymous', 'customer', 'merchant', 'courier', 'dispatcher', 'admin'] as const;

async function probe(method: string, path: string, token?: string) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), 15_000);
  try {
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (token) headers.Authorization = `Bearer ${token}`;
    const body = method === 'GET' || method === 'DELETE' ? undefined : '{}';
    if (body) headers['Content-Type'] = 'application/json';
    const r = await fetch(API_URL + path, { method, headers, body, signal: ctl.signal, redirect: 'manual' });
    const type = r.headers.get('content-type') ?? '';
    if (type.includes('text/event-stream')) { ctl.abort(); return { status: r.status, kind: 'sse' }; }
    await r.arrayBuffer();
    return { status: r.status, kind: type.includes('text/html') ? 'html' : 'json' };
  } catch (e) {
    return { status: 0, kind: String(e).slice(0, 60) };
  } finally { clearTimeout(timer); }
}

test('measured access matrix for every endpoint', async () => {
  test.setTimeout(600_000);
  const admin = await seed('admin');
  const customer = await newUser('customer', 'acl'), customer2 = await newUser('customer', 'acl-other');
  const dispatcher = await newUser('dispatcher', 'acl', admin), courier = await newUser('courier', 'acl', admin);
  const merchant = await newUser('merchant', 'acl'), merchant2 = await newUser('merchant', 'acl-other');
  const m1 = (await onboardMerchant(merchant, 'acl')).id;
  await onboardMerchant(merchant2, 'acl-other');
  expect((await call('POST', `/api/v1/merchants/admin/${m1}/approve`, { token: admin.token, actor: admin.name, body: { pricingTier: 'STANDARD' } })).status).toBeLessThan(300);
  const order = await call('POST', '/api/v1/merchants/orders', { token: merchant.token, actor: merchant.name, body: merchantOrder('acl') });
  expect(order.status, show(order)).toBeLessThan(300);
  const hook = await call('POST', `/api/v1/merchants/${m1}/webhooks`, { token: merchant.token, actor: merchant.name,
    body: { url: 'https://example.com/e2e-acl', description: 'e2e', subscribedEvents: ['parcel.delivered'] } });
  expect(hook.status, show(hook)).toBeLessThan(300);
  const p = await book(customer, 'acl');
  const { courierId } = await readyCourier(courier);
  const { job } = await assignAndAccept(dispatcher, courier, courierId, p, customer);
  const notif = await until('customer notification', async () => {
    const d = data(await call('GET', '/api/v1/notifications?size=5', { token: customer.token, actor: customer.name }));
    return (d.content ?? d)[0]?.id as string | undefined;
  });
  const own: Record<string, string> = {
    tn: p.trackingNumber, parcel: p.id, job: job.id,
    courier: courierId, notif, merchant: m1, order: data(order).id, hook: data(hook).id, user: customer.id,
  };

  /** Fills path variables; returns the path and which same-role actor would be a "wrong owner" for it. */
  function fill(e: Endpoint): { path: string; owner?: 'customer' | 'merchant' } {
    const mutate = e.method !== 'GET';
    let owner: 'customer' | 'merchant' | undefined;
    const path = e.path.replace(/\{(\w+)\}/g, (_m, name: string, at: number) => {
      const before = e.path.slice(0, at);
      if (name === 'trackingNumber') { if (mutate) return 'SWF-2026-00000000'; owner = 'customer'; return own.tn; }
      if (name === 'userId') return mutate ? ZERO : own.user;
      if (name === 'merchantId') { owner = 'merchant'; return own.merchant; }
      if (name === 'endpointId') return mutate ? ZERO : own.hook;
      if (name !== 'id') return ZERO;
      if (/\/zones\/admin\/$/.test(before)) return '999999999';
      if (mutate) return /\/parcels\/$/.test(before) ? 'prc_0000000000000000' : ZERO;
      if (/\/api\/v1\/parcels\/$/.test(before)) { owner = 'customer'; return own.parcel; }
      if (/\/dispatch\/jobs\/$/.test(before)) return own.job;
      if (/\/couriers\/$/.test(before)) return own.courier;
      if (/\/notifications\/$/.test(before)) { owner = 'customer'; return own.notif; }
      if (/\/merchants\/(onboarding|admin)\/$/.test(before)) { owner = before.includes('onboarding') ? 'merchant' : undefined; return own.merchant; }
      if (/\/merchants?\/orders\/$/.test(before)) { owner = 'merchant'; return own.order; }
      return ZERO;
    });
    return { path, owner };
  }

  const actors: Record<string, Actor | undefined> = { anonymous: undefined, customer, merchant, courier, dispatcher, admin };
  const rows: Measured[] = [];
  for (const e of scan()) {
    const { path, owner } = fill(e);
    const res: Measured['results'] = {};
    for (const r of ROLES) {
      if (e.path === '/api/v1/notifications/mark-all-read' && r === 'admin') { res[r] = { status: -1, kind: 'skipped (seed data)' }; continue; }
      res[r] = await probe(e.method, path, actors[r]?.token);
    }
    const wrong = owner && e.method === 'GET' ? await probe(e.method, path, (owner === 'customer' ? customer2 : merchant2).token) : undefined;
    rows.push({ ...e, probedPath: path, results: res, wrongOwner: wrong ? { actor: `other ${owner}`, ...wrong } : undefined });
  }

  const dir = join('artifacts', RUN_ID);
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, 'access-matrix.json'), JSON.stringify(rows, null, 1));
  if (process.env.E2E_WRITE_MAP === '1') writeFileSync(join('docs', 'endpoint-map.md'), renderMap(rows, RUN_ID));

  // Guard rails the matrix must always satisfy.
  const routed = rows.filter((r) => r.gateway === 'yes');
  // Known: 503 on delivery-otp is D11; 502 on a stream right after another stream was aborted is D19.
  const known = (r: Measured, s: number) => (s === 503 && r.path.endsWith('/delivery-otp')) || (s === 502 && r.path.endsWith('/stream'));
  const fiveXX = routed.flatMap((r) => ROLES.filter((k) => r.results[k].status >= 500 && !known(r, r.results[k].status)).map((k) => `${k} ${r.method} ${r.path} -> ${r.results[k].status}`));
  const wrongOwnerOk = rows.filter((r) => r.rule !== 'permitAll' && r.wrongOwner && r.wrongOwner.status >= 200 && r.wrongOwner.status < 300)
    .map((r) => `${r.method} ${r.path} -> ${r.wrongOwner!.status}`);
  const adminOnlyLeaks = routed.filter((r) => r.rule === 'ADMIN').flatMap((r) => ROLES.filter((k) => k !== 'admin' && r.results[k].status >= 200 && r.results[k].status < 300).map((k) => `${k} ${r.method} ${r.path}`));
  test.info().annotations.push({ type: 'summary', description: `${rows.length} endpoints; 5xx: ${fiveXX.length}; wrong-owner 2xx: ${wrongOwnerOk.length}; admin-only leaks: ${adminOnlyLeaks.length}` });
  expect(adminOnlyLeaks, 'ADMIN-only endpoints answered 2xx to another role').toEqual([]);
  expect(wrongOwnerOk, 'a wrong owner got 2xx').toEqual([]);
  expect(fiveXX, 'unexpected 5xx').toEqual([]);
});
