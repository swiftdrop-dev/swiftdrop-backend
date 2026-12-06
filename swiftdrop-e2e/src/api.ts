import { request, type APIRequestContext } from '@playwright/test';
import { appendFileSync, mkdirSync } from 'node:fs';
import { API_URL, RUN_ID, redact } from './env';

export type Res<T = any> = { status: number; body: T; ms: number; headers: Record<string, string> };
export type CallOpts = { token?: string | null; body?: unknown; headers?: Record<string, string>; actor?: string };

const EVIDENCE_DIR = `artifacts/${RUN_ID}`;
mkdirSync(EVIDENCE_DIR, { recursive: true });

/** Fields never written to evidence. */
const SECRET_KEYS = /^(token|accessToken|refreshToken|password|apiKey|rawKey|rawApiKey|key|secret|webhookSecret|signingSecret|rawSecret|otp|otpCode)$/i;
export function scrub(v: unknown, depth = 0): unknown {
  if (depth > 6 || v === null || typeof v !== 'object') return v;
  if (Array.isArray(v)) return v.slice(0, 5).map((x) => scrub(x, depth + 1));
  return Object.fromEntries(Object.entries(v as Record<string, unknown>).map(([k, x]) =>
    [k, SECRET_KEYS.test(k) ? (typeof x === 'string' ? redact(x) : '<redacted>') : scrub(x, depth + 1)]));
}

let ctx: APIRequestContext | undefined;
async function context() {
  ctx ??= await request.newContext({ baseURL: API_URL, timeout: 30_000 });
  return ctx;
}

/** One HTTP call through the gateway, recorded as evidence (secrets redacted). */
export async function call<T = any>(method: string, path: string, o: CallOpts = {}): Promise<Res<T>> {
  const c = await context();
  const headers: Record<string, string> = { Accept: 'application/json', ...(o.headers ?? {}) };
  if (o.token) headers.Authorization = `Bearer ${o.token}`;
  const t = Date.now();
  const r = await c.fetch(path, { method, headers, data: o.body as any, failOnStatusCode: false });
  const ms = Date.now() - t;
  const text = await r.text();
  let body: any = text;
  try { body = text ? JSON.parse(text) : null; } catch { /* keep text */ }
  appendFileSync(`${EVIDENCE_DIR}/evidence.jsonl`, JSON.stringify({
    at: new Date().toISOString(), actor: o.actor ?? (o.token ? 'token' : 'anonymous'), method, path,
    status: r.status(), ms, response: scrub(typeof body === 'string' ? body.slice(0, 300) : body),
  }) + '\n');
  return { status: r.status(), body: body as T, ms, headers: r.headers() };
}

/** Unwraps the { success, data } envelope some services use. */
export const data = <T = any>(r: Res): T => (r.body && typeof r.body === 'object' && 'data' in r.body ? r.body.data : r.body);

/** Text for assertion messages: status plus the scrubbed body (never raw secrets). */
export const show = (r: Res) => `${r.status} ${JSON.stringify(scrub(r.body)).slice(0, 400)}`;
