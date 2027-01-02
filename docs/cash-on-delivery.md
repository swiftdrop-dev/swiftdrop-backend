# Cash on delivery (COD) and payouts

A merchant sets `codAmount` on an order. That cash is followed until it is in the merchant's bank account:

| Step | Who | Collection status |
|---|---|---|
| Parcel delivered; the courier confirmed the exact amount | courier | `COLLECTED` |
| Cash counted and taken in | admin | `HANDED_IN` |
| Bank transfer prepared (`PENDING`), then marked `PAID` | admin | `IN_PAYOUT` |

The delivery fee of each order is deducted from its payout. Amounts are LKR.

## Rules

- `POST /api/v1/parcels/{id}/complete` needs `codCollectedAmount` equal to the parcel's `codAmount`; otherwise `400`.
- Only merchant-service may book a parcel with `codAmount`.
- The `PARCEL_DELIVERED` event carries `codAmount`. merchant-service records one collection per order, however often
  the event arrives. An event it cannot match to an order goes to the dead-letter queue `merchant.webhook.dlq`.
- A hand-in must equal everything the courier holds; otherwise `409`. Shortages are settled with the courier first.
- A payout takes everything handed in for one merchant and copies the bank details, so a later change of account
  cannot redirect it. Cancelling a pending payout makes its cash ready for payout again. A paid one is final.
- SwiftDrop does not move money. An admin makes the bank transfer and records its reference.

## Endpoints (all under `/api/v1/merchants`, wrapped in `{success, message, data}`)

| Endpoint | Role |
|---|---|
| `GET /cod/courier/me` | courier: cash in hand |
| `GET /{merchantId}/cod/balance`, `/collections`, `/payouts` | the merchant, or admin |
| `GET /admin/cod/couriers` | admin: cash per courier |
| `POST /admin/cod/hand-ins` `{courierId, amount}` | admin |
| `GET /admin/cod/payable` | admin: amount owed per merchant |
| `GET`, `POST /admin/cod/payouts` `{merchantId}` | admin |
| `POST /admin/cod/payouts/{id}/paid` `{bankReference}` | admin |
| `POST /admin/cod/payouts/{id}/cancel` | admin |

## Deployment

Migrations: parcel-service `V11`, merchant-service `V7`. Both only add. Deploy them before the new services start.
