import { defineConfig, devices } from '@playwright/test';
import { BASE_URL, RUN_ID } from './src/env';

export default defineConfig({
  testDir: './tests',
  outputDir: `artifacts/${RUN_ID}/test-output`,
  // Redacts secrets in every trace written by this run (see scripts/redact-trace.py).
  globalTeardown: './src/teardown.ts',
  // Each UI test runs 2-3 browsers next to 13 containers; more workers ran a 15 GB host out of memory (Docker's VM was killed).
  workers: Number(process.env.E2E_WORKERS ?? 3),
  reporter: [['list'], ['./src/progress-reporter.ts'], ['html', { outputFolder: `artifacts/${RUN_ID}/report`, open: 'never' }]],
  timeout: 60_000,
  // A hung run stops instead of running forever (a full local run takes about 8 minutes).
  globalTimeout: Number(process.env.E2E_GLOBAL_TIMEOUT_MS ?? 30 * 60_000),
  retries: 0,
  use: {
    baseURL: BASE_URL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    { name: 'smoke', testMatch: /smoke\/.*\.spec\.ts/, use: { ...devices['Desktop Chrome'] } },
    { name: 'contracts', testMatch: /contracts\/.*\.spec\.ts/ },
    { name: 'access', testMatch: /access\/.*\.spec\.ts/ },
    { name: 'journeys', testMatch: /journeys\/.*\.spec\.ts/, timeout: 300_000 },
    // One browser journey at a time: three in parallel plus the full stack exhaust the local Docker VM's memory.
    { name: 'ui', workers: 1, testMatch: /ui\/.*\.spec\.ts/, use: { ...devices['Desktop Chrome'], trace: 'off', actionTimeout: 15_000, navigationTimeout: 20_000 }, timeout: 300_000 },
    // Stops/starts containers: only after every other project has finished.
    // One at a time: each test stops containers the others need.
    { name: 'disruptive', testMatch: /disruptive\/.*\.spec\.ts/, dependencies: ['smoke', 'contracts', 'access', 'journeys', 'ui'], timeout: 300_000, workers: 1 },
  ],
});
