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
- auth-service `V4__users_token_version.sql`: `users.token_version INTEGER NOT NULL DEFAULT 0` (D25). Additive; existing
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
  1. Migrate auth-service (V4).
  2. Release auth-service and the frontend together (the new claims, `/refresh`, `/internal/users/{id}/token-state`, silent renewal).
  3. Then the gateway.

  A gateway released first would answer 503 to signed-in users until auth-service has the endpoint.
- **What users notice:**
  - Deactivating an account or changing its role ends its sessions within about 30 s (the gateway's cache).
  - Users are asked to sign in again after 7 days.
  - If auth-service is down for more than 5 minutes, signed-in requests get 503 instead of being let through unchecked.

