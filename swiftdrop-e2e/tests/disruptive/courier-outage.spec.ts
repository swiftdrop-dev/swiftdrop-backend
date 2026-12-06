import { expect, test } from '@playwright/test';
import { call, show } from '../../src/api';
import { newUser, seed } from '../../src/actors';
import { book, jobFor, until } from '../../src/lifecycle';
import { LOCAL, cname, container } from '../../src/local';

// Disruptive: stops a container. Runs in the `disruptive` project, after every other project has finished.
test('courier-service down: candidates return 503, not 500; recovers when it is back', async () => {
  test.skip(!LOCAL, 'stops a local container');
  test.slow();
  const admin = await seed('admin'), dispatcher = await seed('dispatcher');
  const customer = await newUser('customer', 'cs-down');
  const p = await book(customer, 'cs-down');
  const j = await jobFor(dispatcher, p.trackingNumber);
  try {
    container('stop', cname('courier-service'));
    const r = await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name });
    expect(r.status, show(r)).toBe(503);
  } finally {
    container('start', cname('courier-service'));
  }
  await until('courier-service back', async () => {
    const r = await call('GET', `/api/v1/dispatch/jobs/${j.id}/candidates`, { token: dispatcher.token, actor: dispatcher.name });
    return r.status === 200 ? true : undefined;
  }, 120_000, 3_000);
});
