# D25: revoking access tokens (implemented 2026-12-06)

Implemented as proposed below, with these differences:
- No password change, password reset or "sign out everywhere" endpoints exist yet, so the version is bumped on
  deactivation, reactivation and role change; those endpoints should call `User.revokeIssuedTokens()` when they are added.
- Reactivation bumps the version too. A token newer than the gateway's cached version makes it re-read the state, so
  a user who signs in right after being reactivated is not refused for up to 30 s.
- The gateway cache is a small bounded map with an injectable clock rather than Caffeine (the stale fallback needs
  custom logic either way).
- A refresh without any token gets auth-service's usual 403 for unauthenticated calls.
- Release notes: `aws-followups.md` §7.

## The problem

When an admin deactivates a user, changes their role, or the user resets their password, tokens already issued
keep working until they expire. Journey 7 measures it: a deactivated customer's old token still gets `200` from
`/api/v1/parcels/customer/me`. Access tokens last 24 hours (`JWT_EXPIRATION_MS`, default 86 400 000), there is no
refresh token, and the gateway and every service check only the signature and expiry.

## Proposal

Three small changes. Together they cut revocation to about 30 seconds without new infrastructure.

1. **Token version in auth-service.** Add `users.token_version INT NOT NULL DEFAULT 0` (V5, additive; shipped as V5 because shared databases already record an unrelated V4). Every token
   carries it as a `tv` claim. auth-service increments it when an account is deactivated, its role changes, its
   password is changed or reset, or the user chooses "sign out everywhere". Reactivating an account does not bring
   old tokens back.
2. **Gateway check with a short cache.** After verifying the signature, `JwtAuthenticationFilter` looks up
   `{active, tokenVersion}` for the token's user through a new internal auth endpoint,
   `GET /internal/users/{id}/token-state`. That endpoint accepts only the service credential and is not routed
   publicly. Results are cached in memory (Caffeine, 30 s TTL, at most 10 000 users). A token is refused with `401`
   when the user is inactive or its `tv` is lower than the current version. A token issued before the change has no
   `tv` and counts as version 0, so nobody is signed out at rollout.
   - **If auth-service is unreachable:** a cached entry is used for up to 5 minutes past its TTL. With no entry, the
     gateway answers `503 "sign-in check unavailable"`. It never lets the request through unchecked.
   - **Live streams:** SSE streams through the gateway repeat the check at each heartbeat (about every 20 s) and close
     when it fails.
3. **Shorter access tokens with silent renewal.** Access tokens last 1 hour. A new `POST /api/v1/auth/refresh` takes a
   still-valid token and returns a fresh one, but only if the account is active and `tv` matches. Sessions are
   capped at 7 days from sign-in (`auth_time` claim). The frontend calls refresh when less than 10 minutes remain.
   This needs no refresh-token table, and without it a 1-hour token would sign people out every hour.

## Trade-offs

- **Revocation delay:** up to 30 s, the cache TTL. A shorter TTL means more calls to auth-service. Each gateway
  replica makes at most one call per active user per 30 s. That is negligible at current traffic, and auth-service
  answers it with a primary-key read.
- **Gateway only:** services keep trusting the signature. A caller inside the cluster that bypasses the gateway would
  skip the check. Mitigation: a NetworkPolicy allowing only the gateway to reach services (k8s has none today). Later,
  the same check could move into the shared JWT validator in each service.
- **Availability:** the gateway now depends on auth-service for requests whose user isn't cached. The stale-cache
  window covers short auth outages; a long outage returns 503 rather than accepting revoked tokens.
- **Alternatives not chosen:**
  - A `jti` denylist in Redis: needs Redis, and grows with every revocation.
  - Only shortening tokens: revocation still waits for expiry.
  - The check in every service: N times the lookups for the same result.

## Tests

- **auth-service:** each event increments `tv`; `/internal/users/{id}/token-state` refuses user tokens; refresh is
  refused for inactive users, stale `tv` and sessions older than 7 days.
- **Gateway:** cache hit and miss, stale-cache fallback, 503 with no entry, a missing `tv` counts as 0, and an SSE
  stream closes after revocation.
- **E2E (journey 7):** the D25 step becomes strict. After deactivation the old token gets `401` within 35 s. The same
  holds after a role change and after a password reset. Reactivation needs a new sign-in.

## Rollout

Release auth-service (migration V5, the `tv` claim, the internal endpoint, refresh) before the gateway. Then release
the gateway check. Release the frontend's silent refresh before lowering `JWT_EXPIRATION_MS` to 1 hour.
