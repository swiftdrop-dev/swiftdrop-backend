import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { BASE_URL } from './env';

/**
 * Read-only cross-service checks against the LOCAL compose stack only (docker exec into the
 * postgres and rabbitmq containers). Disabled automatically for non-local BASE_URLs, so the
 * suite runs unchanged against AWS; tests that need these call test.skip(!LOCAL, ...).
 */
export const LOCAL = process.env.E2E_LOCAL_CHECKS
  ? process.env.E2E_LOCAL_CHECKS === '1'
  : /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(BASE_URL);

/** Container-name prefix of the local stack (SWIFTDROP_CONTAINER_PREFIX in its .env.local); lets two stacks coexist. */
export const PREFIX = process.env.E2E_CONTAINER_PREFIX ?? 'swiftdrop';
/** Local container name for a compose service, e.g. cname('postgres') -> swiftdrop-postgres. */
export const cname = (service: string) => `${PREFIX}-${service}`;

const desktopSock = `${process.env.HOME}/.docker/desktop/docker.sock`;
const env = { ...process.env, DOCKER_HOST: process.env.DOCKER_HOST ?? (existsSync(desktopSock) ? `unix://${desktopSock}` : undefined) };

function docker(args: string[]) {
  return execFileSync('docker', args, { env: env as NodeJS.ProcessEnv, encoding: 'utf8', timeout: 30_000 }).trim();
}

/** Runs one read-only SQL query in a service database; returns rows of '|'-separated columns. */
export function sql(db: string, query: string): string[][] {
  if (!LOCAL) throw new Error('sql() is only available against the local stack');
  if (!/^\s*select\b/i.test(query)) throw new Error('sql() is read-only: SELECT only');
  const out = docker(['exec', cname('postgres'), 'psql', '-U', 'postgres', '-d', db, '-At', '-F', '|', '-c', query]);
  return out ? out.split('\n').map((l) => l.split('|')) : [];
}

/** Queue name -> { messages, consumers } from the local broker. */
export function queues(): Record<string, { messages: number; consumers: number }> {
  if (!LOCAL) throw new Error('queues() is only available against the local stack');
  const out = docker(['exec', cname('rabbitmq'), 'rabbitmqctl', '-q', 'list_queues', 'name', 'messages', 'consumers']);
  return Object.fromEntries(out.split('\n').slice(1).map((l) => l.trim().split(/\s+/))
    .filter((p) => p.length === 3).map(([n, m, c]) => [n, { messages: Number(m), consumers: Number(c) }]));
}

/** Stops or starts one local container (used only by resilience-style contract checks). */
export function container(action: 'stop' | 'start', name: string) {
  if (!LOCAL) throw new Error('container() is only available against the local stack');
  docker([action, name]);
}

/**
 * True when merchant-service runs with the test-only `MERCHANT_WEBHOOK_ALLOW_LOCALHOST=true` (compose.e2e.yml), which
 * turns off its private-address (SSRF) checks so webhooks can reach the harness receiver. Elsewhere set
 * E2E_WEBHOOK_PRIVATE_ALLOWED=1 if the target stack does the same.
 */
export function webhookPrivateTargetsAllowed(): boolean {
  if (process.env.E2E_WEBHOOK_PRIVATE_ALLOWED) return process.env.E2E_WEBHOOK_PRIVATE_ALLOWED === '1';
  if (!LOCAL) return false;
  try { return docker(['exec', 'swiftdrop-merchant-service', 'printenv', 'MERCHANT_WEBHOOK_ALLOW_LOCALHOST']) === 'true'; } catch { return false; }
}

/**
 * The local stack's JWT signing secret, read from the generated .env.local (never logged). Lets the gateway
 * contract forge an expired token without the caller exporting E2E_JWT_SECRET. Undefined off the local stack.
 */
export function localJwtSecret(): string | undefined {
  if (process.env.E2E_JWT_SECRET) return process.env.E2E_JWT_SECRET;
  if (!LOCAL) return undefined;
  const file = fileURLToPath(new URL('../.env.local', import.meta.url));
  if (!existsSync(file)) return undefined;
  const line = readFileSync(file, 'utf8').split('\n').find((l) => l.startsWith('JWT_SECRET='));
  return line ? line.slice('JWT_SECRET='.length).trim() || undefined : undefined;
}

/** A value from the local stack's generated .env.local (never logged). Undefined off the local stack. */
function localEnv(key: string): string | undefined {
  if (!LOCAL) return undefined;
  const file = fileURLToPath(new URL('../.env.local', import.meta.url));
  if (!existsSync(file)) return undefined;
  const line = readFileSync(file, 'utf8').split('\n').find((l) => l.startsWith(`${key}=`));
  return line ? line.slice(key.length + 1).trim() || undefined : undefined;
}

/**
 * Puts a message straight onto one queue of the LOCAL broker (default exchange, so no other service sees it),
 * as a broker redelivery would. Used to prove a consumer is idempotent. Local stack only.
 */
export async function redeliverToQueue(queue: string, payload: unknown) {
  if (!LOCAL) throw new Error('redeliverToQueue() is only available against the local stack');
  const user = localEnv('RABBITMQ_USERNAME'), pass = localEnv('RABBITMQ_PASSWORD');
  if (!user || !pass) throw new Error('RabbitMQ credentials not found in .env.local');
  const port = process.env.E2E_RABBIT_MGMT_PORT ?? '15672';
  const res = await fetch(`http://127.0.0.1:${port}/api/exchanges/%2F/amq.default/publish`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Basic ${Buffer.from(`${user}:${pass}`).toString('base64')}` },
    body: JSON.stringify({ properties: { content_type: 'application/json' }, routing_key: queue, payload: JSON.stringify(payload), payload_encoding: 'string' }),
  });
  const body = await res.json().catch(() => ({}));
  if (!res.ok || body.routed !== true) throw new Error(`redelivery to ${queue} not routed (HTTP ${res.status})`);
}

/** Docker health of one local container ('healthy', 'starting', 'unhealthy', or the state when it has no check). */
export function health(name: string): string {
  if (!LOCAL) throw new Error('health() is only available against the local stack');
  return docker(['inspect', '-f', '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}', name]);
}

/** Waits until the container reports healthy (JVM services take a while to start). */
export async function waitHealthy(name: string, timeoutMs = 240_000) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (health(name) === 'healthy') return;
    await new Promise((r) => setTimeout(r, 3000));
  }
  throw new Error(`${name} not healthy after ${timeoutMs / 1000}s (${health(name)})`);
}

/**
 * D39 test only, local stack only: queues `count` filler events in dispatch-service's outbox, ahead of anything
 * written afterwards. They are routed only to tracking-service (dispatch.#), which acks and ignores them (unknown
 * event type, no status): nothing is stored and nothing is dead-lettered. Tagged with the run's label.
 */
export function queueDispatchOutboxFiller(count: number, label: string) {
  if (!LOCAL) throw new Error('queueDispatchOutboxFiller() is only available against the local stack');
  if (!/^[a-z0-9-]+$/i.test(label) || !Number.isInteger(count) || count < 1 || count > 2000) throw new Error('bad filler arguments');
  const insert = `INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload, status, created_at)
    SELECT 'E2E', '${label}-' || g, 'E2E_BURST_NOOP',
           jsonb_build_object('trackingNumber', '${label}-' || g, 'eventType', 'E2E_BURST_NOOP'), 'PENDING',
           clock_timestamp() - interval '1 second'
    FROM generate_series(1, ${count}) g`;
  docker(['exec', cname('postgres'), 'psql', '-U', 'postgres', '-d', 'dispatcherdb', '-v', 'ON_ERROR_STOP=1', '-c', insert]);
}
