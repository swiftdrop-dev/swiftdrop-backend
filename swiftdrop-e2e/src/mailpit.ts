import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { LOCAL } from './local';

/**
 * The test inbox (Mailpit) that delivery-OTP emails land in on local/E2E stacks (D11). The suite reads a code
 * the way a recipient reads their email: find the message to their address about their parcel, read the body.
 * MAILPIT_URL overrides; otherwise the local stack's MAILPIT_UI_PORT from .env.local (compose default 8025).
 */
export function mailpitUrl(): string | undefined {
  if (process.env.MAILPIT_URL) return process.env.MAILPIT_URL.replace(/\/$/, '');
  if (!LOCAL) return undefined;
  const file = fileURLToPath(new URL('../.env.local', import.meta.url));
  const port = existsSync(file)
    ? readFileSync(file, 'utf8').split('\n').find((l) => l.startsWith('MAILPIT_UI_PORT='))?.slice('MAILPIT_UI_PORT='.length).trim()
    : undefined;
  return `http://localhost:${port || '8025'}`;
}

type Summary = { ID: string; Subject: string; To: { Address: string }[]; Created: string };

async function mp<T>(path: string): Promise<T> {
  const base = mailpitUrl();
  if (!base) throw new Error('No inbox: set MAILPIT_URL (or run against the local stack)');
  const r = await fetch(`${base}${path}`);
  if (!r.ok) throw new Error(`Mailpit ${path} -> ${r.status}`);
  return (await r.json()) as T;
}

/** Messages to `address` whose subject mentions `trackingNumber`, newest first. */
export async function inbox(address: string, trackingNumber: string): Promise<Summary[]> {
  const q = encodeURIComponent(`to:"${address}" subject:"${trackingNumber}"`);
  const r = await mp<{ messages: Summary[] }>(`/api/v1/search?query=${q}&limit=50`);
  return r.messages
    .filter((m) => m.To.some((t) => t.Address.toLowerCase() === address.toLowerCase()) && m.Subject.includes(trackingNumber))
    .sort((a, b) => Date.parse(b.Created) - Date.parse(a.Created));
}

/**
 * Waits for a delivery-code email to `address` for `trackingNumber` that arrived after `since` and returns the
 * code. Fails if the subject carries the code (it must only be in the body).
 */
export async function deliveryCodeFromInbox(address: string, trackingNumber: string, since: number, timeoutMs = 15_000) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const fresh = (await inbox(address, trackingNumber)).filter((m) => Date.parse(m.Created) >= since - 2_000);
    if (fresh.length) {
      const msg = await mp<{ Text: string; Subject: string; From: { Address: string } }>(`/api/v1/message/${fresh[0].ID}`);
      const code = /Delivery code:\s*(\d{6})/.exec(msg.Text)?.[1];
      if (!code) throw new Error(`delivery email for ${trackingNumber} has no code in its body`);
      if (msg.Subject.includes(code)) throw new Error('the delivery code must not appear in the subject');
      return { code, messageId: fresh[0].ID, subject: msg.Subject, from: msg.From.Address, count: fresh.length };
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`no delivery-code email to ${address} for ${trackingNumber} within ${timeoutMs} ms`);
}
