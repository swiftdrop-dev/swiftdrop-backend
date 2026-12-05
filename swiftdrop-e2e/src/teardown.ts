import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { RUN_ID } from './env';

/** After every run: strip JWTs, API keys and webhook secrets from all trace zips Playwright wrote for this run. */
export default function teardown() {
  const dir = join('artifacts', RUN_ID);
  if (!existsSync(dir)) return;
  const zips: string[] = [];
  const walk = (d: string) => { for (const f of readdirSync(d)) { const p = join(d, f); if (statSync(p).isDirectory()) walk(p); else if (p.endsWith('.zip')) zips.push(p); } };
  walk(dir);
  if (zips.length) execFileSync('python3', ['-I', fileURLToPath(new URL('../scripts/redact-trace.py', import.meta.url)), ...zips], { stdio: 'ignore' });
}
