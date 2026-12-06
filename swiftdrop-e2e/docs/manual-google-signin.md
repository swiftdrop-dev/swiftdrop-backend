# Journey 8 (manual): Google sign-in

Google's popup cannot be automated honestly (it needs a real Google account and consent screen), so this check is manual.
The backend verifies the Google ID token itself: signature against Google's JWKS, `iss` = accounts.google.com,
`aud` = `GOOGLE_CLIENT_ID`, expiry, and `email_verified = true`. It then issues its own SwiftDrop JWT.

## 1. One-time local setup (the e2e stack has no Google client configured)

1. In Google Cloud Console → APIs & Services → Credentials, use (or create) an **OAuth 2.0 Client ID** of type *Web application*.
   Add `http://localhost:15173` under **Authorized JavaScript origins**. No client secret is needed.
2. Add both lines to `swiftdrop-e2e/.env.local` (the client ID is public, not a secret):
   ```
   GOOGLE_CLIENT_ID=<your-client-id>.apps.googleusercontent.com
   VITE_GOOGLE_CLIENT_ID=<same value>
   ```
3. Rebuild the frontend (Vite reads the ID at build time) and restart auth-service:
   ```
   cd swiftdrop-e2e && npm run stack:up        # or: scripts/stack-local.sh up
   ```

## 2. Steps

| # | Do | Expect |
|---|---|---|
| 1 | Open http://localhost:15173/login in a private window | "Sign in with Google" button is shown |
| 2 | Click it and pick a Google account **that has never used SwiftDrop** | Popup closes; you land on the customer dashboard |
| 3 | Sign out, sign in with Google again | Same account, same dashboard (no duplicate user) |
| 4 | Register a normal account with email/password using the **same Gmail address**, sign out, then sign in with Google | Google links to the existing account (role unchanged), no second account |
| 5 | As admin, deactivate that user (Admin → Users), then try Google sign-in again | Refused: "Account is deactivated" |
| 6 | Reactivate it | Google sign-in works again |

## 3. Checks after step 2 (local database, read-only)

```
docker exec -it swiftdrop-postgres psql -U postgres -d auth_db -c \
  "select id, email, role, active, provider, (provider_id is not null) as has_google_sub,
          (password is null or password = '') as no_local_password, created_at
     from users where lower(email) = lower('<the gmail address>');"
```

Expect exactly **one** row: `role = customer`, `active = t`, `provider = google`, `has_google_sub = t`.
After step 4 the same single row has `provider = google` and keeps its bcrypt password and role.

## 4. Check the SwiftDrop JWT

In the browser DevTools console on the app (the token never leaves your machine):

```js
const t = localStorage.getItem('swiftdrop_token');
JSON.parse(atob(t.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
```

Expect: `sub` = the `id` from the query above, `role` = `customer`, `email` = the Gmail address, `exp - iat` ≤ 86400,
`iss` = `swiftdrop`. It must **not** be the Google ID token (no `accounts.google.com` issuer, no `picture`/`email_verified`).

## 5. Negative check (automated already)

`tests/contracts/gateway-auth.spec.ts` posts a forged Google ID token to `/api/v1/auth/google` and expects 400/401/503.
