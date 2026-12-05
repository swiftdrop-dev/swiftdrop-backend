# Merchant orders API

Base path through the gateway: `/api/v1/merchants/orders`. Merchant-service books each order as a parcel in
parcel-service and returns the tracking number.

## Authentication

Send either an `X-API-Key: sk_live_…` header (server to server) or the merchant user's `Authorization: Bearer <JWT>`.
Only APPROVED (or ACTIVE) merchants can create orders or generate keys; others get `403`.

## Create an order: `POST /api/v1/merchants/orders`

Optional header `Idempotency-Key`: a retry with the same key (or the same `merchantOrderRef`) returns the original
order instead of booking a second parcel.

| Field | Required | Notes |
|---|---|---|
| `merchantOrderRef` | no | Your reference. Unique per merchant; generated (`ORD-…`) if absent. |
| `recipient.name` / `recipientName` | yes* | Recipient's name. |
| `recipient.phone` / `recipientPhone` | yes* | Sri Lankan number. |
| `recipient.email` / `recipientEmail` | **yes** | The delivery code (OTP) is emailed here. The courier needs it from the recipient to complete the delivery, so orders without it are refused. Max 254 characters. |
| `pickupAddress` | yes* | `{street, city, district, postalCode}`. The district decides the pricing zone. |
| `deliveryAddress` | yes | Same shape as `pickupAddress`. |
| `weightKg` | yes | At least 0.01. |
| `size` | no | `STANDARD` by default. |
| `description`, `declaredValue`, `fragile`, `specialInstructions` | no | |
| `paymentMethod` | no | `COD` by default. |

\* Until D36 is fixed, merchant-service still fills a missing name, phone or pickup address with placeholder values; it will answer `400` instead.

Responses:

- `201` with the order: `id`, `trackingNumber`, `parcelId`, `status`, fees.
- `400` when a required field is missing or invalid. Example:
  `recipientEmail (or recipient.email) is required: the delivery code is emailed to the recipient, and the parcel cannot be delivered without it`.
- `401` without a valid key or token; `403` when the merchant is not approved.
- `503` when parcel-service is unavailable (nothing is booked).

## Bulk: `POST /api/v1/merchants/orders/bulk`

`{"orders": [ … ]}` with the same fields per order. Each order is validated and booked on its own; the response
lists the created orders and, per failed index, the error message.

## Read: `GET /api/v1/merchants/orders`, `GET /api/v1/merchants/orders/{id-or-ref}`

Paged list for the merchant, and one order by id or `merchantOrderRef`.
