import { defineConfig, devices } from '@playwright/test';
import { BASE_URL, RUN_ID } from './src/env';

export default defineConfig({
  testDir: './tests',
  outputDir: `artifacts/${RUN_ID}/test-output`,
  reporter: [['list'], ['html', { outputFolder: `artifacts/${RUN_ID}/report`, open: 'never' }]],
  timeout: 60_000,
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
    // Stops/starts containers: only after every other project has finished.
    { name: 'disruptive', testMatch: /disruptive\/.*\.spec\.ts/, dependencies: ['smoke', 'contracts', 'access', 'journeys'], timeout: 300_000 },
  ],
});
