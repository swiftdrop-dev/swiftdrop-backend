import { expect, test } from '@playwright/test';
import { call, data, show } from '../../src/api';
import { API_URL } from '../../src/env';
import { newUser, seed, type Actor } from '../../src/actors';
import { book, until, type Parcel } from '../../src/lifecycle';

// Item 3: same-role ownership. Any read or change of another user's data is P0.
test.describe.configure({ mode: 'serial' });

let admin: Actor, dispatcher: Actor, owner: Actor, stranger: Actor, courier: Actor, merchant: Actor;
let parcel: Parcel, notificationId: string;

test.beforeAll(async () => {
  admin = await seed('admin'); dispatcher = await seed('dispatcher');
  owner = await newUser('customer', 'owner'); stranger = await newUser('customer', 'stranger');
  courier = await newUser('courier', 'own', admin); merchant = await newUser('merchant', 'own');
  parcel = await book(owner, 'ownership');
  notificationId = await until<string>('owner notification', async () => {
    const r = await call('GET', '/api/v1/notifications', { token: owner.token, actor: owner.name });
    const list = data(r)?.content ?? data(r);
    return Array.isArray(list) && list.length ? String(list[0].id) : undefined;
  });
  // tracking-service builds its record from the same event as notification-service, independently: wait for it too.
  await until('tracking record', async () => {
    const r = await call('GET', `/api/v1/tracking/${parcel.trackingNumber}`, { token: owner.token, actor: owner.name });
    return r.status === 200 ? true : undefined;
  });
});

const reads = () => [
  `/api/v1/parcels/${parcel.id}`,
  `/api/v1/parcels/track/${parcel.trackingNumber}`,
  `/api/v1/receipts/${parcel.trackingNumber}`,
  `/api/v1/tracking/${parcel.trackingNumber}`,
  `/api/v1/notifications/${notificationId}`,
];

test('owner, dispatcher and admin can read the parcel, tracking, receipt; owner reads own notification', async () => {
  for (const path of reads()) {
    const r = await call('GET', path, { token: owner.token, actor: owner.name });
    expect(r.status, `owner ${path}: ${show(r)}`).toBe(200);
  }
  for (const staff of [dispatcher, admin]) {
    for (const path of reads().slice(0, 4)) {
      const r = await call('GET', path, { token: staff.token, actor: staff.name });
      expect(r.status, `${staff.name} ${path}: ${show(r)}`).toBe(200);
    }
  }
});

test('another customer, an unassigned courier and a merchant are refused everything', async () => {
  for (const a of [stranger, courier, merchant]) {
    for (const path of reads()) {
      const r = await call('GET', path, { token: a.token, actor: a.name });
      expect([403, 404], `${a.name} ${path}: ${show(r)}`).toContain(r.status);
    }
    const mark = await call('PATCH', `/api/v1/notifications/${notificationId}/read`, { token: a.token, actor: a.name });
    expect([403, 404], `${a.name} mark read: ${show(mark)}`).toContain(mark.status);
    const list = await call('GET', '/api/v1/notifications', { token: a.token, actor: a.name });
    expect(JSON.stringify(list.body)).not.toContain(notificationId);
    expect(JSON.stringify(list.body)).not.toContain(parcel.trackingNumber);
  }
  const mine = await call('GET', '/api/v1/parcels/customer/me?size=100', { token: stranger.token, actor: stranger.name });
  expect(JSON.stringify(mine.body)).not.toContain(parcel.id);
  // Owner's notification still unread after the attempts.
  const n = await call('GET', `/api/v1/notifications/${notificationId}`, { token: owner.token, actor: owner.name });
  expect(data(n).read ?? data(n).isRead, show(n)).toBe(false);
});

test('anonymous is refused (401) everywhere except public tracking', async () => {
  for (const path of reads()) expect((await call('GET', path)).status, path).toBe(401);
  expect((await call('GET', `/api/v1/tracking/public/${parcel.trackingNumber}`)).status).toBe(200);
});

test('tracking stream: owner 200, stranger and unassigned courier refused', async () => {
  const open = async (a?: Actor) => {
    const ctrl = new AbortController(); setTimeout(() => ctrl.abort(), 3_000);
    try {
      const r = await fetch(`${API_URL}/api/v1/tracking/${parcel.trackingNumber}/stream`, {
        headers: { Accept: 'text/event-stream', ...(a ? { Authorization: `Bearer ${a.token}` } : {}) }, signal: ctrl.signal });
      const s = r.status; ctrl.abort(); return s;
    } catch { return -1; }
  };
  expect(await open(owner)).toBe(200);
  expect([403, 404]).toContain(await open(stranger));
  expect([403, 404]).toContain(await open(courier));
  expect(await open()).toBe(401);
});

test('public tracking exposes no PII', async () => {
  const r = await call('GET', `/api/v1/tracking/public/${parcel.trackingNumber}`);
  const text = JSON.stringify(r.body);
  for (const pii of ['0771234567', '0711234567', 'Temple Rd', 'Galle Rd', 'recipient-ownership', 'sender-ownership', owner.email, owner.id]) {
    expect(text, `public tracking leaks ${pii}`).not.toContain(pii);
  }
});

test('owner marks own notification read', async () => {
  const r = await call('PATCH', `/api/v1/notifications/${notificationId}/read`, { token: owner.token, actor: owner.name });
  expect(r.status, show(r)).toBeLessThan(300);
});
