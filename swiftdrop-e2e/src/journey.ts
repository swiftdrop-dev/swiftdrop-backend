import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from '@playwright/test';
import { call, data } from './api';
import { RUN_ID } from './env';
import type { Actor } from './actors';
import { LOCAL, queues } from './local';

export type Row = { n: number; actor: string; action: string; expected: string; actual: string; services: string; result: 'PASS' | 'FAIL' | 'BLOCKED' | string };

/** Records the brief's step table (step · actor · action · expected · actual · services checked · pass/fail). */
export class Journey {
  rows: Row[] = [];
  constructor(public name: string, public title: string) {}

  /** Runs one step; `fn` returns what was observed and which services were checked. A thrown error marks FAIL. */
  async step(actor: string, action: string, expected: string, fn: () => Promise<{ actual: string; services: string[]; defect?: string }>) {
    const n = this.rows.length + 1;
    return test.step(`${n}. ${actor}: ${action}`, async () => {
      try {
        const r = await fn();
        this.rows.push({ n, actor, action, expected, actual: r.actual, services: r.services.join(', '), result: r.defect ? `DEFECT (${r.defect})` : 'PASS' });
      } catch (e) {
        this.rows.push({ n, actor, action, expected, actual: String((e as Error).message).replace(/\u001b\[[0-9;]*m/g, '').split('\n')[0].slice(0, 200), services: '', result: 'FAIL' });
        this.save();
        throw e;
      }
    });
  }

  /** A step that cannot run because of a known defect; recorded, not executed. */
  blocked(actor: string, action: string, expected: string, defect: string) {
    this.rows.push({ n: this.rows.length + 1, actor, action, expected, actual: `not possible: ${defect}`, services: '', result: 'BLOCKED' });
  }

  save() {
    const dir = join('artifacts', RUN_ID, 'journeys');
    mkdirSync(dir, { recursive: true });
    const esc = (s: string) => s.replace(/\|/g, '\\|').replace(/\n/g, ' ');
    const md = [`# ${this.title}`, '', `Run \`${RUN_ID}\`. Evidence: \`artifacts/${RUN_ID}/evidence.jsonl\`.`, '',
      '| # | Actor | Action | Expected | Actual | Services checked | Result |', '|---|---|---|---|---|---|---|',
      ...this.rows.map((r) => `| ${r.n} | ${esc(r.actor)} | ${esc(r.action)} | ${esc(r.expected)} | ${esc(r.actual)} | ${esc(r.services)} | ${r.result} |`)].join('\n');
    writeFileSync(join(dir, `${this.name}.md`), md + '\n');
    writeFileSync(join(dir, `${this.name}.json`), JSON.stringify(this.rows, null, 1));
  }
}

/** Total messages sitting in dead-letter queues (local stack only; -1 elsewhere). */
export const dlqTotal = () => (LOCAL ? Object.entries(queues()).filter(([n]) => n.endsWith('.dlq')).reduce((s, [, v]) => s + v.messages, 0) : -1);

export type View = {
  parcel: string; job: string; tracking: string; timeline: string[]; notifications: string[]; dlq: number;
};

/** Reads the parcel's state from every service that holds a copy of it. */
export async function view(tn: string, parcelId: string, owner: Actor, staff: Actor): Promise<View> {
  const [p, j, t, n] = await Promise.all([
    call('GET', `/api/v1/parcels/${parcelId}`, { token: owner.token, actor: owner.name }),
    call('GET', `/api/v1/dispatch/jobs/tracking/${tn}`, { token: staff.token, actor: staff.name }),
    call('GET', `/api/v1/tracking/${tn}`, { token: owner.token, actor: owner.name }),
    call('GET', '/api/v1/notifications?size=100', { token: owner.token, actor: owner.name }),
  ]);
  const notes = (data(n).content ?? data(n) ?? []) as any[];
  return {
    parcel: String(data(p)?.status ?? `HTTP ${p.status}`).toLowerCase(),
    job: String(data(j)?.status ?? `HTTP ${j.status}`),
    tracking: String(data(t)?.currentStatus ?? `HTTP ${t.status}`),
    timeline: ((data(t)?.timeline ?? []) as any[]).map((e) => e.status),
    notifications: notes.filter((x) => x.trackingNumber === tn).map((x) => x.notificationType),
    dlq: dlqTotal(),
  };
}

export const describe = (v: View) =>
  `parcel=${v.parcel}; job=${v.job}; tracking=${v.tracking}; notifications=[${v.notifications.join(',')}]; dlq=${v.dlq}`;
