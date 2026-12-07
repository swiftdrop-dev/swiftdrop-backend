import { expect, test } from '@playwright/test';
import { call, data } from '../../src/api';
import { newUser, seed, seedEmail, seedPassword } from '../../src/actors';
import { onboardMerchant } from '../../src/fixtures';
import { rolePage, shot, uiLogin } from '../../src/ui';

// D32: Merchant Review used to say "Approved" whatever the server answered. Here a second admin approves the same
// application first (through the API), so the browser's Approve is refused and must say so.
test('UI: a refused approval is shown as a failure with the reason, never as Approved (D32)', async ({ browser }) => {
  const admin = await seed('admin');
  const merchant = await newUser('merchant', 'ui-d32');
  const { id } = await onboardMerchant(merchant, 'ui-d32');
  const biz = data(await call('GET', '/api/v1/merchants/onboarding/me', { token: merchant.token, actor: merchant.name })).businessName as string;
  const rp = await rolePage(browser, 'ui-d32-admin', { allow: [/(status of|http) 40[09].*\/approve/] });
  try {
    await uiLogin(rp.page, { email: seedEmail('admin'), password: seedPassword('admin') });
    await rp.page.goto('/admin/merchants');
    await rp.page.getByPlaceholder('Search business, reg #, email...').fill(biz);
    const row = rp.page.locator('tr, article, li, .card', { hasText: biz }).filter({ has: rp.page.getByRole('button', { name: /Inspect & Review/ }) }).last();
    await row.getByRole('button', { name: /Inspect & Review/ }).click();
    const approve = rp.page.getByRole('button', { name: 'Approve merchant' });
    await expect(approve).toBeVisible({ timeout: 15_000 });

    const other = await call('POST', `/api/v1/merchants/admin/${id}/approve`, { token: admin.token, actor: 'second-admin', body: { pricingTier: 'STANDARD' } });
    expect(other.status).toBe(200);

    const [res] = await Promise.all([
      rp.page.waitForResponse((r) => r.url().endsWith(`/merchants/admin/${id}/approve`)),
      approve.click(),
    ]);
    expect([400, 409], 'the server refuses the second approval').toContain(res.status());
    const alert = rp.page.getByRole('alert').filter({ hasText: 'Approval failed' }).first();
    await expect(alert).toContainText('Only SUBMITTED or UNDER_REVIEW merchants can be approved');
    await shot(rp.page, 'ui-d32-refused-approval');
    await expect(rp.page.getByText(/approved successfully/i)).toHaveCount(0);
    expect(rp.problems).toEqual([]);
  } finally { await rp.close(); }
});
