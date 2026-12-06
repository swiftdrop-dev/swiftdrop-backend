import { expect, test } from '@playwright/test';
import { call } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { until } from '../../src/lifecycle';
import { rolePage, settle, shot, uiLogin } from '../../src/ui';

// D25 in the browser: an admin deactivates a signed-in customer; within the gateway's 30-second window the
// customer's next action ends the session and opens the sign-in page, which brings them back after signing in.
test('UI: a deactivated user is sent to sign in on their next action (D25)', async ({ browser }) => {
  test.setTimeout(120_000);
  const admin = await seed('admin');
  const customer = await newUser('customer', 'ui-d25');
  // The refused calls after deactivation are the point of this test, not page problems.
  const cust = await rolePage(browser, 'ui-d25-customer', { allow: [/\b401\b/] });
  try {
    await uiLogin(cust.page, customer);
    await settle(cust.page);
    const d = await call('PATCH', `/api/v1/auth/admin/users/${customer.id}/status`, { token: admin.token, actor: admin.name, body: { active: false } });
    expect(d.status).toBe(200);
    await until('session token refused', async () => {
      const token = await cust.page.evaluate(() => localStorage.getItem('swiftdrop_token'));
      const r = await call('GET', '/api/v1/parcels/customer/me', { token: token ?? '', actor: `${customer.name}-browser-token` });
      return r.status === 401 ? true : undefined;
    }, 35_000, 2_000);
    await cust.page.getByRole('link', { name: 'Book Parcel' }).click().catch(() => undefined);
    await cust.page.reload();
    await expect(cust.page).toHaveURL(/\/login(\?return=|$)/, { timeout: 15_000 });
    expect(await cust.page.evaluate(() => localStorage.getItem('swiftdrop_token')), 'stored token removed').toBeNull();
    await shot(cust.page, 'ui-d25-signed-out');
    expect(cust.problems).toEqual([]);
  } finally {
    await call('PATCH', `/api/v1/auth/admin/users/${customer.id}/status`, { token: admin.token, actor: admin.name, body: { active: true } });
    await cust.close();
  }
});
