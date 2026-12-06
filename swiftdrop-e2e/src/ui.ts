import { expect, type Browser, type BrowserContext, type BrowserContextOptions, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import { BASE_URL, RUN_ID } from './env';
import { LOCAL } from './local';
import type { Actor } from './actors';

export const UI_DIR = join('artifacts', RUN_ID, 'ui');
mkdirSync(UI_DIR, { recursive: true });

/** Text that must never be visible where real data belongs. */
export const MOCK_MARKERS = [/sample data/i, /development preview/i, /integration is unavailable/i, /\bMOCK_/, /lorem ipsum/i,
  /\[object Object\]/, /\bNaN\b/, /\bundefined\b/, /John Doe|Jane Smith/];

/** Requests cancelled by navigation or by closing a live stream are not failures. */
const benign = (url: string, err: string) => /net::ERR_ABORTED|NS_BINDING_ABORTED|cancelled/i.test(err) || /\/stream(\?|$)/.test(url);

export type RolePage = { page: Page; context: BrowserContext; problems: string[]; notes: string[]; close: () => Promise<void> };

/**
 * tracking-service accepts one location fix per courier per short interval and answers 429 to a faster one. The
 * harness posts a fix through the API when it readies a courier (readyCourier), and an on-duty courier's page sends
 * its own first fix moments later (D13), so that first fix can get 429. The page backs off and retries
 * (useCourierLocationSharing), so this is recorded as a note, not a problem.
 */
const LOCATION_RATE_LIMIT = /(http 429: POST \/api\/v1\/tracking\/couriers\/me\/location|status of 429 \(\) \[\/api\/v1\/tracking\/couriers\/me\/location\])/;

/**
 * Local stack only: Docker Desktop's port forwarding keeps a closed browser stream open on the container side until
 * its 30-minute timeout (checked from inside the Docker network: there notification-service frees it within 40 s).
 * The single seed admin, signed in by several runs, then hits the 5-streams-per-user cap. Such 429s on a live
 * stream are recorded as environment notes, not failures; the client backs off and reconnects.
 */
const LOCAL_STREAM_CAP = /(http 429: GET |status of 429\b.*)\/api\/v1\/(notifications|tracking\/[^ \]]+)\/stream\b/;

/** One browser context per role, traced; console errors, page errors, failed requests and 4xx/5xx API calls are collected. */
export async function rolePage(browser: Browser, name: string, opts: { allow?: RegExp[]; context?: BrowserContextOptions } = {}): Promise<RolePage> {
  const context = await browser.newContext({ baseURL: BASE_URL, viewport: { width: 1366, height: 900 }, ...opts.context });
  await context.tracing.start({ screenshots: true, snapshots: true, title: name });
  const page = await context.newPage();
  const problems: string[] = [], notes: string[] = [];
  const allowed = (s: string) => (opts.allow ?? []).some((r) => r.test(s));
  const push = (s: string) => {
    if (allowed(s)) return;
    const line = `${page.url().replace(BASE_URL, '')} :: ${s}`.slice(0, 300);
    ((LOCAL && LOCAL_STREAM_CAP.test(s)) || LOCATION_RATE_LIMIT.test(s) ? notes : problems).push(line);
  };
  page.on('console', (m) => { if (m.type() === 'error') push(`console: ${m.text()}${/Failed to load resource/.test(m.text()) ? ` [${m.location().url.replace(BASE_URL, '')}]` : ''}`); });
  page.on('pageerror', (e) => push(`pageerror: ${e.message}`));
  page.on('requestfailed', (r) => { const err = r.failure()?.errorText ?? ''; if (!benign(r.url(), err)) push(`requestfailed: ${r.method()} ${r.url().replace(BASE_URL, '')} ${err}`); });
  page.on('response', (r) => { if (r.status() >= 400 && r.url().startsWith(BASE_URL)) push(`http ${r.status()}: ${r.request().method()} ${r.url().replace(BASE_URL, '')}`); });
  // Chromium's emulated GPS keeps the timestamp of the moment the position was set, so on a long journey every fix
  // looks minutes old and tracking-service rightly refuses fixes older than 2 minutes. A real phone keeps producing
  // fresh fixes: re-set the same position every 30 s, as a device standing still would report it.
  const geo = opts.context?.geolocation;
  const gps = geo ? setInterval(() => { void context.setGeolocation(geo).catch(() => undefined); }, 30_000) : undefined;
  return {
    page, context, problems, notes,
    close: async () => {
      if (gps) clearInterval(gps);
      const trace = join(UI_DIR, `${name}-trace.zip`);
      await context.tracing.stop({ path: trace });
      await context.close();
      // Traces hold raw request/response bodies: strip JWTs, API keys and webhook secrets before anyone opens them.
      execFileSync('python3', ['-I', fileURLToPath(new URL('../scripts/redact-trace.py', import.meta.url)), trace], { stdio: 'ignore' });
    },
  };
}

export async function shot(page: Page, name: string) {
  await page.screenshot({ path: join(UI_DIR, `${name}.png`), fullPage: true, timeout: 45_000 });
}

/** Signs in through the real login form and waits to leave /login. */
export async function uiLogin(page: Page, a: Pick<Actor, 'email'> & { password?: string }) {
  await page.goto('/login');
  await page.getByLabel('Email Address').fill(a.email);
  await page.getByLabel('Password', { exact: true }).fill(a.password ?? 'demo1234');
  await page.locator('button[type="submit"]').click();
  await expect(page).not.toHaveURL(/\/login/, { timeout: 15_000 });
}

/** Lets React Query settle; SSE keeps the network busy, so 'networkidle' would never fire. */
export async function settle(page: Page, ms = 1200) {
  await page.waitForLoadState('load');
  await page.waitForTimeout(ms);
  await expect(page.locator('.spinner, [aria-busy="true"]').first()).toBeHidden({ timeout: 10_000 }).catch(() => undefined);
}

export async function visibleMockMarkers(page: Page) {
  const text = await page.locator('body').innerText();
  return MOCK_MARKERS.filter((r) => r.test(text)).map((r) => `${r} → "${(text.match(r) ?? [''])[0]}"`);
}

/** Courier browser context: geolocation granted and pinned to Colombo, so live location sharing works without prompts. */
export const COURIER_CONTEXT: BrowserContextOptions = { permissions: ['geolocation'], geolocation: { latitude: 6.9271, longitude: 79.8612, accuracy: 10 } };

/** Dispatcher: Assign Courier → find the job → Proximity Match → Assign the named courier. */
/** Dispatcher: find the job in the unassigned queue and open its Proximity Match. */
export async function dispatcherOpenMatch(page: Page, trackingNumber: string) {
  await page.goto('/dispatcher/assign');
  await page.getByLabel('Search unassigned jobs').fill(trackingNumber);
  const row = page.locator('tr', { hasText: trackingNumber });
  // The search only filters the 20 jobs on the current page (D27), so page through like a dispatcher would.
  // The job is created from an event just after booking, so refresh the queue if it is not there yet.
  for (let round = 0; round < 4 && !(await row.isVisible()); round++) {
    if (round > 0) { await page.waitForTimeout(2000); await page.getByRole('button', { name: /Refresh Queue/ }).click(); }
    await page.locator('table, .empty-state, h3').first().waitFor({ timeout: 20_000 });
    await page.waitForTimeout(500);
    for (let i = 0; i < 60 && !(await row.isVisible()); i++) {
      const next = page.getByRole('button', { name: /^Next/ });
      if (!(await next.isEnabled())) break;
      await next.click();
      await page.waitForTimeout(400);
    }
  }
  await expect(row, 'job listed in the unassigned queue').toBeVisible({ timeout: 10_000 });
  await row.getByRole('button', { name: /Proximity Match/ }).click();
}

export async function dispatcherAssign(page: Page, trackingNumber: string, courierName: string) {
  await dispatcherOpenMatch(page, trackingNumber);
  // Innermost block holding both the courier's name and an Assign button (the name also appears in the fleet panel).
  const card = page.locator('div').filter({ has: page.getByText(courierName, { exact: true }) }).filter({ has: page.getByRole('button', { name: 'Assign', exact: true }) }).last();
  await expect(card, `${courierName} among the candidates`).toBeVisible({ timeout: 20_000 });
  await card.getByRole('button', { name: 'Assign', exact: true }).click();
}

/** Courier: My Deliveries → Accept (or Decline) the pending offer for this parcel; returns the decision request and response. */
export async function courierAccept(page: Page, trackingNumber: string, button: 'Accept' | 'Decline' = 'Accept') {
  await page.goto('/courier/deliveries');
  const offers = page.getByLabel('Incoming delivery offers');
  const offer = offers.locator('article, li, div', { hasText: trackingNumber }).filter({ has: page.getByRole('button', { name: 'Accept' }) }).last();
  await expect(offer, 'offer visible to the courier').toBeVisible({ timeout: 30_000 });
  const [res] = await Promise.all([
    page.waitForResponse((r) => /\/dispatch\/courier\/jobs\/[^/]+\/decision$/.test(r.url()), { timeout: 15_000 }),
    offer.getByRole('button', { name: button }).click(),
  ]);
  return { status: res.status(), body: await res.text().catch(() => ''), sent: res.request().postDataJSON() as Record<string, unknown> };
}

/** Waits for the parcel to show in the courier's delivery queue (reloading once, as a courier would). */
export async function courierQueueShows(page: Page, trackingNumber: string) {
  const manage = page.locator('tr, article, li', { hasText: trackingNumber }).getByRole('button', { name: 'Manage delivery' });
  // parcel-service learns of the acceptance by event a moment later, and the page does not refetch the queue by itself.
  // Few, spaced reloads: each one leaves a notification stream open on the server until its next 20 s heartbeat,
  // and more than 5 per user get 429 (the client backs off and recovers).
  for (let i = 0; i < 4 && !(await manage.isVisible()); i++) {
    await page.waitForTimeout(2500);
    await page.reload();
    await manage.waitFor({ timeout: 5000 }).catch(() => undefined);
  }
  await expect(manage, 'delivery in the courier queue').toBeVisible({ timeout: 5_000 });
}

/** Courier: Manage delivery → choose a status option → Confirm. */
export async function courierStatus(page: Page, trackingNumber: string, option: string, reason?: string) {
  // The Manage delivery modal stays open after an update; open it only when it is closed.
  if (!(await page.locator('.modal-backdrop').isVisible())) await page.locator('tr, article, li', { hasText: trackingNumber }).getByRole('button', { name: 'Manage delivery' }).click();
  await page.getByRole('button', { name: option, exact: true }).click();
  if (reason) await page.getByLabel(/Failure reason/).fill(reason);
  const confirm = page.getByRole('button', { name: `Confirm: ${option}` });
  await confirm.click();
  await expect(confirm, 'status update completed').toBeHidden({ timeout: 20_000 }).catch(() => undefined);
}

const TIMELINE: Record<string, string> = { pending: 'Booking Confirmed', assigned: 'Courier Assigned', picked_up: 'Package Picked Up',
  in_transit: 'In Transit', out_for_delivery: 'Out for Delivery', delivered: 'Delivered', failed: 'Delivery Failed', returned: 'Returned to Sender' };

/** Customer's My Parcels detail: the timeline's current (active) step shows this status, without a reload. */
export async function timelineShows(page: Page, status: string, timeout = 20_000) {
  const active = page.locator('.timeline-item', { has: page.locator('.timeline-icon.active') }).locator('.timeline-title');
  await expect(active, `timeline current step = ${status}`).toHaveText(TIMELINE[status], { timeout });
}

/** The status badge on the parcel's row in the My Parcels list. */
export const rowBadge = (page: Page, trackingNumber: string) => page.locator('tr', { hasText: trackingNumber }).locator('.badge').first().innerText();

/** What the customer's timeline marks: the current step, the completed ones and the exceptions (failed, returned). */
export async function timelineState(page: Page) {
  return {
    active: (await page.locator('.timeline-item', { has: page.locator('.timeline-icon.active') }).locator('.timeline-title').allInnerTexts()),
    done: (await page.locator('.timeline-item', { has: page.locator('.timeline-icon.done') }).locator('.timeline-title').allInnerTexts()),
    failed: (await page.locator('.timeline-item', { has: page.locator('.timeline-icon.failed') }).locator('.timeline-title').allInnerTexts()),
    steps: await page.locator('.timeline-title').allInnerTexts(),
  };
}

/** Waits until the customer's timeline shows exactly these steps, in order (live, without a reload). */
export async function timelineSteps(page: Page, steps: string[], timeout = 20_000) {
  await expect(page.locator('.timeline-title'), `timeline steps ${steps.join(' → ')}`).toHaveText(steps, { timeout });
}

/** In-app navigation like a user: sidebar link when there is one (keeps the single live stream), else a page load. */
export async function navTo(page: Page, path: string) {
  if (new URL(page.url()).pathname === path) { await page.reload(); return; }
  const link = page.locator(`aside a[href="${path}"], nav a[href="${path}"]`).first();
  if (await link.count()) await link.click(); else await page.goto(path);
  await expect(page).toHaveURL(new RegExp(`${path.replace(/\//g, '\\/')}(\\?|$)`));
}

const POD_PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

/**
 * Courier's Proof of Delivery page, as a courier uses it: pick the parcel, request the OTP, type the code the recipient
 * reads from their inbox (`inbox`), upload a photo, complete. Returns { blocked } when the page will not offer the OTP
 * for this parcel's status, so the caller can record the defect.
 */
export async function courierProofOfDelivery(page: Page, trackingNumber: string, inbox: string) {
  const { deliveryCodeFromInbox } = await import('./mailpit');
  // The Manage delivery dialog stays open after the last status change; close it as a courier would.
  if (await page.locator('.modal-backdrop').isVisible()) {
    await page.keyboard.press('Escape');
    if (await page.locator('.modal-backdrop').isVisible()) await page.locator('.modal-backdrop').click({ position: { x: 5, y: 5 } });
    await expect(page.locator('.modal-backdrop')).toBeHidden({ timeout: 5_000 });
  }
  await navTo(page, '/courier/proof');
  const select = page.locator('#pod-assignment');
  await expect(select).toBeVisible({ timeout: 20_000 });
  const value = await select.locator('option', { hasText: trackingNumber }).first().getAttribute('value');
  await select.selectOption(value!);
  const request = page.getByRole('button', { name: /Request OTP/ });
  const status = (await page.locator('.pod-status-ready, .pod-status-waiting').first().innerText()).trim();
  if (await request.isDisabled()) return { blocked: true, status };
  const since = Date.now();
  await request.click();
  await expect(page.getByRole('status')).toContainText('verification code was requested', { timeout: 15_000 });
  const mail = await deliveryCodeFromInbox(inbox, trackingNumber, since);
  await page.locator('#pod-otp').fill(mail.code);
  await page.getByRole('button', { name: /Verify OTP/ }).click();
  await expect(page.getByRole('status')).toContainText('OTP verified', { timeout: 15_000 });
  await page.locator('#pod-photo').setInputFiles({ name: 'pod.png', mimeType: 'image/png', buffer: POD_PNG });
  await page.getByRole('button', { name: /Upload proof photo/ }).click();
  await expect(page.getByText(/Photo proof accepted/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: /Complete delivery/ }).click();
  // The page replaces the workflow with the server-confirmed result.
  await expect(page.getByRole('heading', { name: 'Delivery completed' })).toBeVisible({ timeout: 15_000 });
  return { blocked: false, status, subject: mail.subject };
}
