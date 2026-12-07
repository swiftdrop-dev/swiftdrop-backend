import { expect } from '@playwright/test';
import { call, data, show } from './api';
import { tag, tagEmail } from './env';

export type Role = 'customer' | 'merchant' | 'courier' | 'dispatcher' | 'admin';
export type Actor = { name: string; role: Role; token: string; id: string; email: string; password?: string };

/** Password of the seed accounts (`demo1234` locally; E2E_SEED_PASSWORD elsewhere). */
export const SEED_PASSWORD = process.env.E2E_SEED_PASSWORD ?? 'demo1234';

export async function login(email: string, password: string, name: string): Promise<Actor> {
  const r = await call('POST', '/api/v1/auth/login', { body: { email, password }, actor: name });
  expect(r.status, `login ${name}`).toBe(200);
  return { name, role: String(r.body.role).toLowerCase() as Role, token: r.body.token, id: r.body.id, email };
}

/**
 * The existing account the suite signs in as for a role: the dev-profile seed users locally (`<role>@demo.com`).
 * Elsewhere set E2E_SEED_EMAIL to a pattern with `{role}` (e.g. `qa.{role}@swiftdrop.test`) and E2E_SEED_PASSWORD
 * (or E2E_SEED_PASSWORD_<ROLE> for a role whose password differs, e.g. E2E_SEED_PASSWORD_ADMIN);
 * each account must exist, be active and have that role.
 */
const SEED_EMAIL = process.env.E2E_SEED_EMAIL ?? '{role}@demo.com';
export const seedEmail = (role: Role) => SEED_EMAIL.replaceAll('{role}', role);
/** A role's own seed password (E2E_SEED_PASSWORD_ADMIN, ...) when one is set, otherwise E2E_SEED_PASSWORD. */
export const seedPassword = (role: Role) => process.env[`E2E_SEED_PASSWORD_${role.toUpperCase()}`] || SEED_PASSWORD;
export const seed = (role: Role) => login(seedEmail(role), seedPassword(role), `seed-${role}`);

/** Registers a new tagged user; courier and dispatcher accounts are activated by the admin. */
export async function newUser(role: Role, label: string, admin?: Actor): Promise<Actor> {
  const email = tagEmail(`${role}-${label}`);
  const password = `E2e!${Math.random().toString(36).slice(2)}Aa9`;
  const r = await call('POST', '/api/v1/auth/register', {
    body: { name: tag(`${role}-${label}`), email, password, role, phone: '0771234567' }, actor: `new-${role}-${label}`,
  });
  expect(r.status, `register ${role}: ${show(r)}`).toBe(201);
  if (r.body.pendingApproval) {
    if (!admin) throw new Error(`${role} needs admin activation`);
    const a = await call('PATCH', `/api/v1/auth/admin/users/${r.body.id}/status`, {
      token: admin.token, body: { active: true }, actor: admin.name,
    });
    expect(a.status, `activate ${role}: ${show(a)}`).toBeLessThan(300);
  }
  return { ...(await login(email, password, `${role}-${label}`)), password };
}
export { data };
