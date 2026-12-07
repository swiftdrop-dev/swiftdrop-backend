# AWS follow-ups (not applied)

Changes the AWS deployment needs after the E2E fixes. They belong in `swiftdrop-infrastructure`, which the
deployment session owns; nothing here has been applied. Each item names the file, the change and how to check it.

## 1. parcel-service may send email through SES (D11 delivery code)

parcel-service now emails the delivery OTP itself (`OtpSender`, `PARCEL_OTP_SENDER=ses` uses the SES API v2
`SendEmail`). Today only notification-service may call SES.

`terraform/pod-identity.tf`, `local.service_policies["parcel-service"]`: add a third statement, the same shape as
notification-service's:

```hcl
      {
        # Delivery OTP emails (D11). Without a domain there is no SES identity; the statement then grants nothing.
        actions   = ["ses:SendEmail"]
        resources = length(aws_sesv2_email_identity.domain) > 0 ? [aws_sesv2_email_identity.domain[0].arn] : ["arn:${local.partition}:ses:${local.region}:${local.account_id}:identity/none"]
      },
```

`ses:SendRawEmail` is not needed (the SDK sender uses simple content). Check: `terraform plan` shows only the
`aws_iam_role_policy` for `swiftdrop-prod-parcel-service` changing.

## 2. Helm: turn the SES sender on

`helm/swiftdrop/values.yaml`, `services.parcel-service.env`:

```yaml
      # Delivery OTP by email (D11): SES API through Pod Identity. The From domain must be the SES identity.
      PARCEL_OTP_SENDER: "ses"
      PARCEL_OTP_MAIL_FROM: 'SwiftDrop <no-reply@{{ .Values.global.emailDomain }}>'
```

`global.emailDomain` does not exist yet; add it next to `appHost` (it is `var.hosted_zone_name`, the domain the SES
identity in `terraform/email.tf` verifies) and fill it from the same place `appHost` is filled (`ci-values.tf`).
Without a custom domain (`use_custom_domain = false`) there is no SES identity: leave `PARCEL_OTP_SENDER` unset. The
OTP request then answers 503 and no parcel can be delivered, so a deployment without a domain cannot complete
deliveries.

Also needed outside Terraform:

- SES production access for the account (new accounts are in the sandbox, where only verified addresses receive mail;
  recipients are real customers).
- Optional: a configuration set with bounce/complaint events. No code depends on it.

Check after deploy: book a parcel to an address you control, take it to out for delivery, request the code from the
courier app; the email arrives from `no-reply@<domain>` with subject "Your SwiftDrop delivery code for SWF-…".
parcel-service logs show no code.

## 3. Photo storage must be configured, so D21 cannot happen on AWS

parcel-service picks S3 when `DELIVERY_PHOTO_BUCKET` is set, Cloudinary when configured, and otherwise a
development store that keeps only metadata and throws the photo away (D21). Helm sets
`DELIVERY_PHOTO_BUCKET: "{{ .Values.global.podBucket }}"`, but `global.podBucket` defaults to `""`, which silently
selects the discarding store.

`helm/swiftdrop/values.yaml`, `services.parcel-service.env`:

```yaml
      DELIVERY_PHOTO_BUCKET: '{{ required "global.podBucket is required: proof-of-delivery photos are stored there" .Values.global.podBucket }}'
```

If the chart renders `env` values with `tpl`, `required` fails the render when the bucket is missing; if not, add the
same check in `templates/_helpers.tpl` where the env is rendered. Pod Identity already grants
`s3:PutObject/GetObject/DeleteObject` on `pod/*` and `receipts/*` and `kms:GenerateDataKey/Decrypt`, so no IAM change.

The matching code change (D21, P3, not yet done) is for parcel-service to refuse to start with the discarding store
outside the local/dev profile; the Helm check above stops it on AWS until then.

Check after deploy: complete one delivery and confirm an object appears under `s3://<pod bucket>/pod/`.

## 4. New database migrations

Flyway does not run at normal start-up (`SWIFTDROP_DB_MIGRATE` defaults to `false`), so these need the deployment's migration step (locally: `scripts/stack-local.sh migrate`) before the new images roll out; Hibernate schema validation stops a service whose migration is missing.

- parcel-service `V9__parcel_contact_emails.sql`: nullable `recipient_email` and `sender_email` (additive).
- dispatch-service `V3__job_zone_code.sql`: `zone_code` with a backfill and an index (D35).
- merchant-service `V6__merchant_order_status_tracking.sql`: nullable `status_updated_at` and `last_status_event_id` on `merchant_orders` (D22). Additive.
- merchant-service `V5__merchant_document_files.sql`: new table `merchant_document_files` (KYC files, up to 5 MB each, stored as `bytea`; D34). Additive. merchant-service will not start until it is applied (schema validation).
  The gateway and any ingress in front of merchant-service must accept request bodies of at least 6 MB on `POST /api/v1/merchants/onboarding/*/documents/file`.
- parcel-service `V10__parcel_pickup_delivery_coordinates.sql`: nullable `pickup_/delivery_latitude/longitude` NUMERIC(10,7) (D13). Additive.
- dispatch-service `V4__courier_cache_optional_contact.sql`: `courier_status_cache.courier_name` and `courier_phone` become nullable (D13). Relaxes constraints only.
- dispatch-service `V5__seed_dispatch_zones.sql`: inserts the four dispatch zones (§5). Keeps existing rows.
- auth-service `V5__users_token_version.sql`: `users.token_version INTEGER NOT NULL DEFAULT 0` (D25). Additive; existing
  tokens count as version 0, so nobody is signed out.

## 5. Dispatch zones are seeded by migration (D13)

A booking without a map pin is matched only to couriers currently inside its dispatch zone (`dispatch_zones`, keyed
by the pricing zone code the booking carries). dispatch-service `V5__seed_dispatch_zones.sql` creates one zone per
pricing zone, so a fresh database dispatches correctly with no manual step. It runs with the other migrations (§4).
Existing rows are kept (`ON CONFLICT DO NOTHING`), so a zone an admin already created or adjusted is not overwritten.

| zoneCode | centre (lat, lng) | radiusKm | covers |
|---|---|---|---|
| ZONE_WP_COLOMBO | 6.9271, 79.8612 | 40 | Colombo district |
| ZONE_WP_SUBURB | 6.84, 79.96 | 60 | Gampaha, Kalutara |
| ZONE_CP_KANDY | 8.29, 80.74 | 200 | Kandy and the other 17 districts priced in this zone, Jaffna to Monaragala |
| ZONE_SP_GALLE | 6.27, 80.66 | 90 | Galle, Matara, Hambantota, Ratnapura |

Each circle is the smallest around its districts' capitals plus at least 25 km for the districts' extent (checked by
`SeededDispatchZonesTest`). The pricing zones are coarse, so `ZONE_CP_KANDY` covers most of the island: an unpinned
booking there lists couriers anywhere in it, labelled "pickup location unknown". Pinned bookings are matched by
distance and are not affected. `FreshDatabaseDispatchTest` starts dispatch-service on an empty PostgreSQL database and
checks the zones exist and an unpinned Jaffna booking finds a courier in Jaffna. If a pricing zone is added later, add
its dispatch zone in a new migration.

## 6. On-duty courier locations go to dispatch (D13, decided 2026-12-06)

tracking-service now forwards a fix from a courier who is not on a delivery to dispatch only (routing key
`tracking.courier.location`); it stores nothing and no customer sees it. dispatch-service keeps the fix only while the
courier directory says the courier is on duty (one lookup per fix, service credential on `GET /api/v1/couriers/{id}`),
clears it when they are off duty, and ignores it after 15 minutes. The courier app shares while the courier is on duty
on My Deliveries, with a banner saying only dispatch sees it. Courier-service must accept the dispatch service
credential on that endpoint in every environment (it already does locally).

## 7. Token revocation needs a new secret and a release order (D25)

- **New secret `GATEWAY_SERVICE_TOKEN`** (32+ random bytes), given to api-gateway and auth-service only. The gateway
  refuses to start without it. Add it to the AWS secret store and to `swiftdrop-secrets` (the k8s manifests,
  `secrets.example.yaml`, `render-k8s-secret-env.py` and `validate-k8s.py` already expect it).
- **auth-service must not be reachable from outside the cluster** on `/internal/**`. The gateway does not route it and
  it needs the credential anyway; keep auth-service's Service `ClusterIP`.
- **Access tokens now last 1 hour** (`JWT_EXPIRATION_MS` default 3 600 000) and the frontend renews them silently with
  `POST /api/v1/auth/refresh` until 7 days after sign-in (`JWT_MAX_SESSION_MS`). If the environment sets
  `JWT_EXPIRATION_MS` explicitly, set it to 3600000.
- **Release order:**
  1. Migrate auth-service (V5).
  2. Release auth-service and the frontend together (the new claims, `/refresh`, `/internal/users/{id}/token-state`, silent renewal).
  3. Then the gateway.

  A gateway released first would answer 503 to signed-in users until auth-service has the endpoint.
- **What users notice:**
  - Deactivating an account or changing its role ends its sessions within about 30 s (the gateway's cache).
  - Users are asked to sign in again after 7 days.
  - If auth-service is down for more than 5 minutes, signed-in requests get 503 instead of being let through unchecked.


## 8. Hand-off to the AWS deployment (after backend #50 and frontend #31 merge)

Compared against `swiftdrop-infrastructure` main (`6101098`) and the deployment log. The database there is RDS
PostgreSQL (`database_mode = rds`); the steps are the same on Aurora. Merging to main does not deploy: both repos'
`deploy.yml` run only when `AWS_DEPLOY_ROLE_ARN` is set, and no repository variables exist yet.

### 8.1 Migrations to apply (deployment Phase 3), before the new images

Flyway does not run at start-up (`SWIFTDROP_DB_MIGRATE=false` in the chart), and Hibernate validation stops a service
whose migration is missing (deployment log row 21). AWS should currently be at main's versions; apply these on top:

| Database | Role | On main | New, in order |
|---|---|---|---|
| `auth_db` | auth-service | V3 (+ orphan V4, below) | `V5__users_token_version.sql` (column `token_version`, default 0) |
| `parcel_db` | parcel-service | V8 | `V9__parcel_contact_emails.sql`, `V10__parcel_pickup_delivery_coordinates.sql` (nullable columns) |
| `merchantdb` | merchant-service | V4 | `V5__merchant_document_files.sql` (new table), `V6__merchant_order_status_tracking.sql` (nullable columns) |
| `dispatcherdb` | dispatch-service | V2 | `V3__job_zone_code.sql` (column, backfill, index), `V4__courier_cache_optional_contact.sql` (drops NOT NULL), `V5__seed_dispatch_zones.sql` (four zones, keeps existing rows) |

courier, pricing, tracking and notification have no new migrations. All of them are additive or relax constraints,
so the running (old) images keep working after they are applied.

Prefer Flyway over hand-applied SQL, so `flyway_schema_history` gets the right checksums. Each service image can
migrate and exit; its guard refuses a shared database unless told explicitly. One Job per service, built from the
live Deployment (same secrets, service account and DB role) with the **new** image:

```bash
svc=parcel-service; img=<registry>/swiftdrop/$svc:<new sha>
kubectl -n swiftdrop get deploy "$svc" -o json | jq --arg img "$img" --arg n "migrate-$svc" '{
  apiVersion: "batch/v1", kind: "Job", metadata: {name: $n},
  spec: {backoffLimit: 0, ttlSecondsAfterFinished: 3600, template: {
    metadata: {labels: {"app.kubernetes.io/part-of": "swiftdrop"}},   # not the Service selector: no traffic
    spec: (.spec.template.spec | .restartPolicy = "Never"
      | .containers |= [.[0] | .image = $img | del(.livenessProbe, .readinessProbe, .startupProbe)
        | .env += [{name: "SWIFTDROP_DB_MIGRATE", value: "true"}, {name: "SWIFTDROP_MIGRATION_MODE", value: "shared"},
                   {name: "SWIFTDROP_SHARED_MIGRATION_CONFIRM", value: "yes"}, {name: "SWIFTDROP_MIGRATE_EXIT", value: "true"},
                   {name: "SPRING_MAIN_WEB_APPLICATION_TYPE", value: "none"}]])}}}' | kubectl apply -f -
kubectl -n swiftdrop wait --for=condition=complete "job/migrate-$svc" --timeout=10m && kubectl -n swiftdrop logs "job/migrate-$svc" | grep -E "Migrating|Successfully applied|up to date"
```

Run it for auth-service, parcel-service, merchant-service and dispatch-service. Flyway validates the applied versions
first and stops before changing anything if they don't match the files.

**AWS has two orphan rows that fail that validation** (checked 2026-12-06). The Neon restore brought migrations that
exist in no branch: `parcel_db` V7 "create parcel feedback" and `auth_db` V4 "create audit logs" (both
`neondb_owner`, 2026-12-03). The parcel Job fails with "Detected applied migration not resolved locally: 7" and the auth
Job with a checksum mismatch for version 4. That is why the token-version migration is V5. Before the Jobs, run
`flyway repair` once on `parcel_db` and `auth_db` (after an RDS snapshot): it marks those two rows as deleted and
leaves their tables (`parcel_feedback`, `audit_logs`) in place. V8 in `parcel_db` (applied by hand, row 23) matches the
file (checksum -886329188). Undo per migration is
`DROP` of what it added plus `DELETE FROM flyway_schema_history WHERE version = '<n>'`; V5 inserts only the four zone
codes listed in §5.

### 8.2 Environment variables and secrets

| Name | Service | Status | Value on AWS |
|---|---|---|---|
| `GATEWAY_SERVICE_TOKEN` | api-gateway, auth-service | **new secret, required** (the gateway does not start without it) | new Secrets Manager secret `swiftdrop/gateway-service-token`, 48 random characters (§8.4) |
| `PARCEL_OTP_SENDER` | parcel-service | **new, required to deliver** | `ses` (default `none`: OTP requests answer 503, no delivery can complete) |
| `PARCEL_OTP_MAIL_FROM` | parcel-service | new | `SwiftDrop <no-reply@<SES domain>>`; the domain must be the verified SES identity |
| `DELIVERY_PHOTO_BUCKET` | parcel-service | existing, now must not be empty | `global.podBucket` (§3); empty silently discards photos (D21) |
| `JWT_EXPIRATION_MS` | auth-service | default changed 24 h → **1 h** | leave unset (3600000); if set anywhere, set 3600000 |
| `JWT_MAX_SESSION_MS` | auth-service | new | leave unset (7 days, 604800000) |
| `GATEWAY_TOKEN_STATE_TTL` / `GATEWAY_TOKEN_STATE_STALE_FOR` | api-gateway | new | leave unset (30s / 5m) |
| `AUTH_SERVICE_URL` | api-gateway | now also used for the token-state check | already set by `swiftdrop-shared` (`http://auth-service:8081`) |
| `COURIER_SERVICE_URL` | dispatch-service | now used for every on-duty location fix (§6) | already set by `swiftdrop-shared`; `DISPATCH_SERVICE_TOKEN` already given to both |
| `PARCEL_OTP_LOCAL_DELIVERY_ENABLED` | parcel-service | **removed** (no longer read) | delete from `shared` |
| `PARCEL_SMTP_HOST/PORT/USERNAME/PASSWORD/AUTH/STARTTLS` | parcel-service | new, SMTP sender only | not used on AWS (`ses`); leave unset |
| `AWS_REGION` | parcel-service | now used by the SES client | already in `shared` |

Unchanged but relevant: merchant KYC uploads are up to 6 MB per request; the ALB has no body limit, the gateway passes
multipart through, and the frontend nginx allows 8 MB.

### 8.3 IAM

- **parcel-service needs `ses:SendEmail`** on the SES domain identity: `terraform/pod-identity.tf`,
  `local.service_policies["parcel-service"]`, third statement exactly as in §1. Nothing else needs `SendRawEmail`.
- No change for the new secret: External Secrets already reads `secret:swiftdrop/*` (`pod-identity.tf` line 68).
- No change for photos: parcel-service already has `s3:*Object` on `pod/*` and `receipts/*` and KMS.

### 8.4 Chart and Terraform changes against infra main

`helm/swiftdrop/values.yaml`:

```yaml
global:
  emailDomain: ""            # NEW: the SES identity's domain (var.hosted_zone_name), filled like appHost in ci-values.tf

shared:
  # PARCEL_OTP_LOCAL_DELIVERY_ENABLED: removed, no longer read

services:
  api-gateway:
    secrets:
      - { env: GEMINI_API_KEY, secret: gemini }
      - { env: GATEWAY_SERVICE_TOKEN, secret: gateway-service-token }   # NEW
  auth-service:
    secrets:
      - { env: GOOGLE_CLIENT_ID, secret: google-oauth }
      - { env: GATEWAY_SERVICE_TOKEN, secret: gateway-service-token }   # NEW
  parcel-service:
    env:
      DELIVERY_PHOTO_BUCKET: '{{ required "global.podBucket is required: proof-of-delivery photos are stored there" .Values.global.podBucket }}'   # CHANGED (§3)
      PARCEL_OTP_SENDER: "ses"                                                  # NEW (§2); leave out without a domain
      PARCEL_OTP_MAIL_FROM: 'SwiftDrop <no-reply@{{ .Values.global.emailDomain }}>'   # NEW
```

`terraform/secrets.tf`: add `random_password.gateway_service_token` (length 48, `special = false`) and an
`app_secrets["gateway-service-token"]` entry with `jsonencode({ GATEWAY_SERVICE_TOKEN = ... })`, the same shape as
`dispatch-service-token`; list it in the header comment.

`terraform/pod-identity.tf`: the parcel-service `ses:SendEmail` statement (§8.3).

Outside the code: SES production access (the sandbox delivers only to verified addresses, and recipients are customers).
No change to NetworkPolicies (any SwiftDrop pod may reach auth-service's port; `/internal/**` also needs the
credential), probes, resources or the ingress.

### 8.5 Release order

1. Apply the infra changes (secret, IAM, values) and SES access.
2. Run the migrations (§8.1) with the new images.
3. Roll out auth-service and the frontend first (new claims, `/auth/refresh`, `/internal/users/{id}/token-state`,
   silent renewal), with every other service.
4. Then api-gateway. A gateway released before auth-service has the token-state endpoint answers 503 to signed-in users.

Users notice: deactivation or a role change ends sessions within about 30 s; sessions end after 7 days; if
auth-service is down for more than 5 minutes, signed-in requests get 503.

### 8.6 Running the E2E suite against AWS

```bash
cd swiftdrop-e2e
E2E_TARGET=aws \
BASE_URL=https://app.<domain> \
E2E_SEED_EMAIL='qa.{role}@swiftdrop.test' E2E_SEED_PASSWORD='<from the team password store>' \
E2E_WORKERS=2 \
./run-e2e.sh -- --project=smoke --project=access --project=contracts --project=journeys --project=ui
```

- `BASE_URL` is the app origin; the API goes through it. Set `API_URL` only if the API has its own origin.
- Database, queue and container checks skip themselves because the target is not localhost (`E2E_LOCAL_CHECKS`).
- **Accounts:** the suite signs in as `qa.<role>@swiftdrop.test` for customer, merchant, courier, dispatcher and admin.
  Each must exist, be active and hold that role (the QA accounts in deployment log row 27 were registered as customers;
  promote them, and add `qa.customer`). Everything else it creates is tagged `e2e-<run id>-` with
  `@e2e.swiftdrop.test` emails, so it can be found later; cleanup needs approval.
- **Not run with `E2E_TARGET=aws`** (`playwright.config.ts`, `AWS_UNSAFE`): 91 of 113 tests in 18 of 29 files remain.
  - All disruptive tests: they stop containers or write to the outbox directly.
  - Read the delivery code from the Mailpit test inbox (on AWS it goes out through SES to addresses that do not exist):
    journeys j1 and j4, contracts `parcel-courier-actions`, UI j1.
  - Need the local webhook receiver, which AWS cannot reach: journeys j2, j3 and j5, UI j2.
- **Real couriers:** the D13 tests put test couriers on duty near Colombo and book pinned parcels. Auto-dispatch offers a
  pinned job to the nearest on-duty courier, which could be a real one. Run when no real courier is on duty, or skip
  `--grep-invert D13`.

## 9. Backlog from the AWS release (2026-12-06)

- **auth-service should fail fast without `GATEWAY_SERVICE_TOKEN`.** Today it starts, logs "GATEWAY_SERVICE_TOKEN is
  not set: /internal endpoints refuse every caller" and stays Ready, so a new gateway answers 503
  `AUTH_CHECK_UNAVAILABLE` to every signed-in request. That happened in the first release attempt: the pod started
  seconds before External Secrets added the key. Make readiness (or start-up, outside the local profile) fail when the
  token is missing, as the gateway already does.
- **Restart pods when their secrets change.** The chart reads secrets with `envFrom`, only at container start, and its
  `checksum/config` annotation covers the ConfigMaps, not the External Secrets output. Options: Stakater Reloader
  (annotate the Deployments), or a checksum of the ExternalSecret spec in the pod template. Until then the release
  runbook applies the ExternalSecrets first, waits for the key, and restarts auth-service after the upgrade.

## 10. D40: offers without an expiry never expire (found on AWS, 2026-12-07)

**Status: fixed** (backend PR #53: sweep treats a missing expiry as expired, oldest first; migration V6 stamps an expiry on old pending offers).

**Severity: medium.** No data loss, and new offers are not affected. But every courier holding such an offer is
left out of all dispatcher candidate lists, and nothing ever releases them. Nobody sees why: the dispatcher just gets
an empty list.

**Evidence (read-only, `dispatcherdb`):**
- Offers made by the current code expire as designed: 60 s window (`OFFER_TTL_SECONDS`), sweep every 15 s
  (`AutoDispatchEngine.sweepExpiredOffersAndAutoDispatch`). 196 assignments moved to `EXPIRED` in the 24 h before
  04:00Z, and the job goes back to the queue (`UNASSIGNED` includes `EXPIRED`).
- Five jobs from 2026-11-03 to 11-20 are `ASSIGNED_PENDING_ACCEPTANCE` with `offer_expires_at` NULL and **no
  assignment rows**. They were last updated 2026-11-23, before the offer window existed (Neon data, restored to RDS).

**Cause:** `sweepExpiredOffers` keeps only jobs whose `offerExpiresAt` is set and in the past, so a NULL expiry is
skipped forever. `CourierCandidateService.findCandidates` puts each `ASSIGNED_PENDING_ACCEPTANCE` job's courier in
`pendingOffer` and skips them, so those five couriers never appear as candidates. The sweep also reads only the first
50 pending offers in no fixed order, so enough stuck rows could starve real expiries.

**Backend issue / PR plan (operator decision 2026-12-07: not part of today's release).**
Title: "fix(dispatch): pending offers without an expiry never expire (D40)". One PR, three parts:
- A Flyway migration that stamps a past expiry on pending offers that have none:
  `UPDATE dispatch_jobs SET offer_expires_at = now() WHERE status = 'ASSIGNED_PENDING_ACCEPTANCE' AND offer_expires_at IS NULL`.
  The normal sweep then expires them and puts the jobs back in the queue.
- In code, treat a missing expiry as expired: a repository query
  `status = ASSIGNED_PENDING_ACCEPTANCE AND (offer_expires_at IS NULL OR offer_expires_at < :now) ORDER BY offer_expires_at NULLS FIRST`,
  and `expireOffer` accepting a NULL expiry.
- Unit test (`AutoDispatchEngineTest`): a pending offer with a NULL expiry is expired by one sweep, its courier is a
  candidate again, and an offer with a future expiry is left alone.

On AWS the five affected jobs were cancelled on 2026-12-07 (cleanup group B), so production has no such row today;
the migration still matters for any other restored data.

**Related, not a defect:** auto-dispatch handles only jobs with a pickup pin, oldest first, 20 per cycle, and offers
each to a courier not yet offered that job. With old pinned jobs open, it keeps every located courier busy with
60-second offers, so dispatcher candidate lists are often empty. On AWS, cancelling the old pinned jobs removes this;
see the pause switch below for the demo.

### Pausing auto-dispatch (proposal, not applied)

Today there is no switch: `@Scheduled(fixedDelay = 15000)` is hard-coded, and the sweep and the auto-dispatch run in
the same method. A pause needs a small backend change, a new image and a Helm upgrade:

```java
// AutoDispatchEngine
@Value("${dispatch.auto-dispatch.enabled:true}") private boolean autoDispatchEnabled;   // via constructor in practice

@Scheduled(fixedDelay = 15000)
public void sweepExpiredOffersAndAutoDispatch() {
    sweepExpiredOffers();                 // always: offers must keep expiring
    if (autoDispatchEnabled) {
        runAutoDispatchBatch();
    }
}
```
```properties
# application.properties
dispatch.auto-dispatch.enabled=${DISPATCH_AUTO_DISPATCH_ENABLED:true}
```
```yaml
# swiftdrop-infrastructure helm/swiftdrop/values.yaml, services.dispatch-service
    env:
      DISPATCH_AUTO_DISPATCH_ENABLED: "false"   # demo: dispatchers assign by hand
```
Default stays on, so nothing changes unless the value is set. Turning it back on is the same upgrade with `"true"`
(the ConfigMap checksum restarts dispatch-service). The manual `POST /api/v1/dispatch/jobs/auto-dispatch` stays.

**Without the change:** auto-dispatch never touches a booking without a pickup pin (the booking UI sends one only
when the customer drops it). For the viva, book without a pickup pin and keep no old pinned jobs open, and the
dispatcher assigns by hand.

## 11. D41: a dispatcher's cancel never reaches parcel-service (found on AWS, 2026-12-07)

**Status: fixed** (backend PR #52). Root cause was also the binding: parcel-service's queue was bound only to `courier.accepted`, so `dispatch.dispatchjobcancelledevent` never arrived. E2E: "D41: a dispatcher cancel reaches parcel-service".

**Severity: medium.** `POST /api/v1/dispatch/jobs/{id}/cancel` publishes `DISPATCH_CANCELLED` (no courier). tracking-service
records the parcel as `cancelled`, but parcel-service's `DispatchEventConsumer` drops any dispatch event without a
`courierId`, so the parcel stays `CREATED`. The customer's parcel list (parcel-service) and tracking then disagree.

Seen on AWS after the approved cleanup: five of qa2.customer's smoke bookings are `CREATED` in parcel-service and
`cancelled` in tracking. The customer dashboard streams the newest active parcel, learns from tracking that it is
cancelled, moves to the next one, and so opens and drops one live stream per parcel within a second. tracking-service
notices a dropped stream only at its next heartbeat (up to ~40 s through the gateway), so a reload inside that window
gets `429 Too Many Requests` (5 streams per user) and live tracking does not start. The five parcels were left as they
are (operator decision); a newer active booking puts the dashboard on that one.

**Backend fix (not made):** parcel-service applies `DISPATCH_CANCELLED` without a courier: the parcel moves to
`CANCELLED` unless it is already terminal (idempotent, same outbox/tracking event as any other cancellation).
Test: `DispatchEventConsumerTest`, a `DISPATCH_CANCELLED` event without `courierId` cancels a `CREATED` parcel, a
replay changes nothing, and a delivered parcel is left alone. Frontend, optional: the dashboard picks its active
parcel once per load instead of re-picking after each tracking refresh.

## 12. D42: courier phone numbers in list responses (2026-12-07)

**Status: fixed** (backend PR #54, frontend PR #32). Lists carry no phone; `GET /api/v1/couriers/{id}` keeps it.

**Severity: low.** `GET /api/v1/couriers` (directory) and the dispatch candidate list return every courier's phone to
dispatchers and admins. Decision: phones are need-to-know, so list responses carry none; a dispatcher or admin sees a
phone only on a single courier or assignment detail view. Fix (not made): drop `phone` from `CourierResponse` in
lists (a list DTO without it) and from `CourierCandidateResponse`; keep it on `GET /api/v1/couriers/{id}` and the
assignment detail; check the dispatcher UI still shows the phone where it needs it. The E2E contract "D42: the courier
directory list carries no phone numbers" is an expected failure until then (it fails only where couriers have a phone).

## 13. Backlog: change-password endpoint

auth-service has no way to change a password: on AWS, qa2.admin's password was rotated with an audited SQL update
of the BCrypt hash plus `token_version + 1` (deployment log). Add `POST /api/v1/auth/password` (signed-in user;
current password + new password, same strength rules as registration) that stores the new hash and calls
`User.revokeIssuedTokens()`, so every token issued before the change stops working; plus an admin reset that does the same.
