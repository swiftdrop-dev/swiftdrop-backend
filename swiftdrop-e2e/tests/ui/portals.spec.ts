import { expect, test } from '@playwright/test';
import { newUser, seed, type Actor, seedPassword } from '../../src/actors';
import { approvedMerchant } from '../../src/fixtures';
import { readyCourier } from '../../src/lifecycle';
import { rolePage, settle, shot, uiLogin, visibleMockMarkers } from '../../src/ui';

/** Every sidebar link per portal (from SidebarAndHeader.tsx), plus Settings and Notifications in the shell. */
const LINKS: Record<string, string[]> = {
  customer: ['/customer', '/customer/book', '/customer/parcels', '/customer/notifications', '/track'],
  merchant: ['/merchant', '/merchant/orders/new', '/merchant/bulk', '/merchant/orders', '/merchant/onboarding', '/merchant/profile', '/merchant/api-keys', '/merchant/webhooks', '/merchant/parcels', '/track'],
  courier: ['/courier', '/courier/deliveries', '/courier/proof', '/track'],
  dispatcher: ['/dispatcher', '/dispatcher/parcels', '/dispatcher/assign', '/dispatcher/reports', '/track'],
  admin: ['/admin/users', '/admin/merchants', '/admin/pricing', '/dispatcher'],
};
const SHELL = ['/settings', '/notifications'];
/** Deliberate redirects: "All Shipments" is an alias of Orders (two sidebar entries, one page). */
const ALIASES: Record<string, string> = { '/merchant/parcels': '/merchant/orders' };

for (const role of Object.keys(LINKS)) {
  test(`${role} portal: every link routes, renders real data, no console or network errors`, async ({ browser }) => {
    test.setTimeout(240_000);
    const admin = await seed('admin');
    let who: Actor;
    if (role === 'admin') who = { ...admin, password: seedPassword('admin') }; // its own seed password when set
    else if (role === 'merchant') who = (await approvedMerchant('ui-portal', admin)).merchant;
    else { who = await newUser(role as any, 'ui-portal', admin); if (role === 'courier') await readyCourier(who); }
    const rp = await rolePage(browser, `portal-${role}`);
    const findings: string[] = [];
    try {
      await uiLogin(rp.page, who);
      for (const to of [...LINKS[role], ...SHELL]) {
        await test.step(`open ${to}`, async () => {
          const link = rp.page.locator(`aside a[href="${to}"], nav a[href="${to}"]`).first();
          if (await link.count()) await link.click(); else await rp.page.goto(to);
          await settle(rp.page);
          const path = new URL(rp.page.url()).pathname;
          if (path !== (ALIASES[to] ?? to)) findings.push(`${to} → landed on ${path}`);
          for (const m of await visibleMockMarkers(rp.page)) findings.push(`${to} shows ${m}`);
          await shot(rp.page, `portal-${role}${to.replace(/\//g, '_')}`);
        });
      }
    } finally { await rp.close(); }
    test.info().annotations.push({ type: 'findings', description: [...findings, ...rp.problems].join('\n') || 'none' });
    if (rp.notes.length) test.info().annotations.push({ type: 'environment', description: rp.notes.join('\n') });
    expect.soft(findings, 'routing / mock data').toEqual([]);
    expect.soft(rp.problems, 'console and network').toEqual([]);
  });
}
