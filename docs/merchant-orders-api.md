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
| `recipient.name` / `recipientName` | **yes** | Recipient's name. |
| `recipient.phone` / `recipientPhone` | **yes** | Sri Lankan number. |
| `recipient.email` / `recipientEmail` | **yes** | The delivery code (OTP) is emailed here. The courier needs it from the recipient to complete the delivery, so orders without it are refused. Max 254 characters. |
| `pickupAddress` | **yes** | `{street, city, district, postalCode}`; street, city and district are required, postal code is optional. `district` must be one of Sri Lanka's 25 districts: it decides the pricing and dispatch zone. Text-only addresses (`pickupAddressText`) are refused. |
| `deliveryAddress` | **yes** | Same shape and rules as `pickupAddress`. |
| `pickupAddress.latitude` / `.longitude` (and the same on `deliveryAddress`) | no | Map pin, as a pair inside Sri Lanka (latitude 5.8–10.0, longitude 79.4–82.0). With a pickup pin the order can be offered to the nearest courier automatically; without one, a dispatcher assigns it from couriers in the pickup zone. Half a pin or a point outside Sri Lanka is refused with `400`. |
| `weightKg` | yes | At least 0.01. |
| `size` | no | `STANDARD` by default. |
| `description`, `declaredValue`, `fragile`, `specialInstructions` | no | |
| `paymentMethod` | no | `COD` by default. |
| `codAmount` | no | Cash (LKR) the courier collects from the recipient for you, up to 1,000,000 with 2 decimals. Only with `paymentMethod` `COD`. See [cash-on-delivery.md](cash-on-delivery.md). |

Nothing is filled in for you: a missing name, phone or address is refused, never replaced with a placeholder.

Responses:

- `201` with the order: `id`, `trackingNumber`, `parcelId`, `status`, fees.
- `400` when a required field is missing or invalid. Example:
  `recipientEmail (or recipient.email) is required: the delivery code is emailed to the recipient, and the parcel cannot be delivered without it`.
  Missing details are listed together: `Missing required order details: recipient.phone (or recipientPhone), pickupAddress.district`.
  An unknown district: `deliveryAddress.district 'Springfield' is not a Sri Lankan district: use one of the 25 districts (e.g. Colombo, Gampaha, Kandy, Galle)`.
- `401` without a valid key or token; `403` when the merchant is not approved.
- `503` when parcel-service is unavailable (nothing is booked).

## Bulk: `POST /api/v1/merchants/orders/bulk`

`{"orders": [ … ]}` with the same fields per order. Each order is validated and booked on its own; the response
lists the created orders and, per failed index, the error message.

## Read: `GET /api/v1/merchants/orders`, `GET /api/v1/merchants/orders/{id-or-ref}`

Paged list for the merchant, and one order by id or `merchantOrderRef`.
