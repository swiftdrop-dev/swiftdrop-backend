import { execFileSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { BASE_URL } from './env';

/**
 * Read-only cross-service checks against the LOCAL compose stack only (docker exec into the
 * postgres and rabbitmq containers). Disabled automatically for non-local BASE_URLs, so the
 * suite runs unchanged against AWS; tests that need these call test.skip(!LOCAL, ...).
 */
export const LOCAL = process.env.E2E_LOCAL_CHECKS
  ? process.env.E2E_LOCAL_CHECKS === '1'
  : /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(BASE_URL);

const desktopSock = `${process.env.HOME}/.docker/desktop/docker.sock`;
const env = { ...process.env, DOCKER_HOST: process.env.DOCKER_HOST ?? (existsSync(desktopSock) ? `unix://${desktopSock}` : undefined) };

function docker(args: string[]) {
  return execFileSync('docker', args, { env: env as NodeJS.ProcessEnv, encoding: 'utf8', timeout: 30_000 }).trim();
}

/** Runs one read-only SQL query in a service database; returns rows of '|'-separated columns. */
export function sql(db: string, query: string): string[][] {
  if (!LOCAL) throw new Error('sql() is only available against the local stack');
  if (!/^\s*select\b/i.test(query)) throw new Error('sql() is read-only: SELECT only');
  const out = docker(['exec', 'swiftdrop-postgres', 'psql', '-U', 'postgres', '-d', db, '-At', '-F', '|', '-c', query]);
  return out ? out.split('\n').map((l) => l.split('|')) : [];
}

/** Queue name -> { messages, consumers } from the local broker. */
export function queues(): Record<string, { messages: number; consumers: number }> {
  if (!LOCAL) throw new Error('queues() is only available against the local stack');
  const out = docker(['exec', 'swiftdrop-rabbitmq', 'rabbitmqctl', '-q', 'list_queues', 'name', 'messages', 'consumers']);
  return Object.fromEntries(out.split('\n').slice(1).map((l) => l.trim().split(/\s+/))
    .filter((p) => p.length === 3).map(([n, m, c]) => [n, { messages: Number(m), consumers: Number(c) }]));
}

/** Stops or starts one local container (used only by resilience-style contract checks). */
export function container(action: 'stop' | 'start', name: string) {
  if (!LOCAL) throw new Error('container() is only available against the local stack');
  docker([action, name]);
}
