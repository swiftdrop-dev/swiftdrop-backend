import { expect, test, type Page } from '@playwright/test';
import { API_URL, BASE_URL } from '../../src/env';
import { seedEmail, seedPassword } from '../../src/actors';

/** Collects console errors and failed or cross-origin API calls while a page is used. */
function watch(page: Page) {
  const consoleErrors: string[] = [];
  const failed: string[] = [];
  const apiOrigins = new Set<string>();
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()); });
  page.on('pageerror', (e) => consoleErrors.push(`pageerror: ${e.message}`));
  page.on('requestfailed', (r) => {
    const error = r.failure()?.errorText;
    // net::ERR_ABORTED is the browser cancelling its own request: leaving /login aborts the Google
    // sign-in button's font and telemetry loads, and the dashboard cancels tracking fetches and SSE
    // streams when it re-renders. No server refused anything. Every other net:: error still fails,
    // and so does every 4xx/5xx response (below).
    if (error !== 'net::ERR_ABORTED') failed.push(`${r.method()} ${r.url()} ${error}`);
  });
  page.on('response', (r) => {
    const url = new URL(r.url());
    if (url.pathname.startsWith('/api/')) {
      apiOrigins.add(url.origin);
      if (r.status() >= 400) failed.push(`${r.request().method()} ${url.pathname} -> ${r.status()}`);
    }
  });
  return { consoleErrors, failed, apiOrigins };
}

test('frontend loads with no console errors or failed requests', async ({ page }) => {
  const w = watch(page);
  await page.goto('/');
  await expect(page.getByRole('navigation', { name: 'Main navigation' })).toBeVisible();
  await page.waitForLoadState('networkidle');
  await page.goto('/login');
  await expect(page.locator('#login-email')).toBeVisible();
  await page.waitForLoadState('networkidle');
  expect(w.consoleErrors).toEqual([]);
  expect(w.failed).toEqual([]);
});

test('customer signs in through the UI and the app calls the gateway on its own origin', async ({ page }) => {
  const w = watch(page);
  await page.goto('/login');
  await page.locator('#login-email').fill(seedEmail('customer'));
  await page.locator('#login-password').fill(seedPassword('customer'));
  // Listen before signing in: the dashboard may call the API before the URL check returns.
  const parcels = page.waitForResponse((r) => new URL(r.url()).pathname.startsWith('/api/v1/parcels'), { timeout: 30_000 });
  await page.locator('button[type="submit"]').click();
  await expect(page).not.toHaveURL(/\/login/, { timeout: 15_000 });
  // Signed-in pages hold an SSE stream open, so the network never goes idle: wait for the
  // dashboard's own API calls, then a short settle for any late errors.
  await parcels;
  await page.waitForTimeout(2_000);
  expect(w.consoleErrors.filter((e) => /CORS|Access-Control/i.test(e))).toEqual([]);
  expect(w.consoleErrors).toEqual([]);
  expect(w.failed).toEqual([]);
  expect([...w.apiOrigins]).toEqual([new URL(API_URL).origin]);
  expect(new URL(API_URL).origin).toBe(new URL(BASE_URL).origin);
});
