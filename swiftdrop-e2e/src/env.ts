/**
 * Suite configuration. Every target is an env var so the same suite runs against the
 * local compose stack (defaults) or AWS later (BASE_URL=https://app.<domain>).
 *   BASE_URL         frontend origin (the UI and, through its nginx, the API)
 *   API_URL          API gateway origin; defaults to BASE_URL (same-origin proxy)
 *   RABBIT_MGMT_URL  optional RabbitMQ management API, for queue/DLQ assertions
 * Live updates are SSE on the API origin, so no separate WS_URL is needed.
 */
export const BASE_URL = (process.env.BASE_URL ?? 'http://localhost:15173').replace(/\/$/, '');
export const API_URL = (process.env.API_URL ?? BASE_URL).replace(/\/$/, '');
export const RABBIT_MGMT_URL = process.env.RABBIT_MGMT_URL?.replace(/\/$/, '');

/** Tag for every record a run creates, so it can be found (and cleaned up) later. */
export const RUN_ID = process.env.E2E_RUN_ID ?? new Date().toISOString().replace(/\D/g, '').slice(0, 14);
// Pin it for the worker processes Playwright starts later, so one run writes one artifacts folder.
process.env.E2E_RUN_ID = RUN_ID;
export const tag = (name: string) => `e2e-${RUN_ID}-${name}`;
export const tagEmail = (name: string) => `${tag(name)}@e2e.swiftdrop.test`;

/** Redacts a JWT for logs: first 10 characters plus an ellipsis. */
export const redact = (token?: string | null) => (token ? `${token.slice(0, 10)}…` : '<none>');

/**
 * E2E_RECIPIENT_EMAIL: on AWS, while SES is in the sandbox, every parcel's recipient must be a verified address.
 * When set, every valid recipient email the suite books with is this address (validation tests keep theirs).
 */
export const RECIPIENT_EMAIL = process.env.E2E_RECIPIENT_EMAIL?.trim() || undefined;
export const recipientEmail = (label: string) => RECIPIENT_EMAIL ?? tagEmail(label);
