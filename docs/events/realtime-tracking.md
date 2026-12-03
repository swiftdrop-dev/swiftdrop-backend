# Real-time tracking & notifications

Live parcel status, live courier location, and live in-app notifications are pushed to browsers over
**Server-Sent Events (SSE)** through the API gateway. Couriers report their position with a plain REST call.

## Endpoints (via the gateway, `/api/v1`)

| Method | Path | Auth | Purpose |
| :--- | :--- | :--- | :--- |
| `GET` | `/tracking/{trackingNumber}/stream` | Bearer: parcel owner, admin, dispatcher | Status + courier location for one parcel |
| `GET` | `/tracking/public/{trackingNumber}/stream` | none | Status only (privacy-safe) |
| `GET` | `/notifications/stream` | Bearer: any user | The caller's own new notifications |
| `POST` | `/tracking/couriers/me/location` | Bearer: courier | Report the courier's current GPS fix |

Streams respond with `Content-Type: text/event-stream`. Authorization errors are returned as normal
HTTP responses before the stream starts (`401`, `403`, `404`), and so are limits (`429` too many streams
for this user, `503` capacity reached).

### Authentication
Send the normal `Authorization: Bearer <jwt>` header. Browsers' built-in `EventSource` cannot send
headers, so the frontend reads the stream with `fetch` (see `swiftdrop-frontend/src/lib/sse-client.ts`).
Tokens are never put in URLs. When the token expires the server sends an `expired` event and closes the
stream; reconnect with a fresh token.

## Event model: snapshot, then deltas

Every stream starts with a `snapshot` event holding the **complete current state**. Later events are
deltas. After any reconnect the client receives a fresh snapshot, so nothing is replayed and no event IDs
are needed. Clients should replace their state with each snapshot.

Comment lines (`: ping`) are sent every 20s as heartbeats; ignore them.

### Owner tracking stream
```text
event: snapshot
data: {"tracking": {"trackingNumber":"SD-…","parcelId":"…","currentStatus":"out_for_delivery",
        "latestUpdate":"2026-12-03T10:00:00Z","timeline":[…]},
       "locationSharingActive": true,
       "courierLocation": {"latitude":6.927079,"longitude":79.861244,"accuracyMeters":12.0,
                           "headingDegrees":90.0,"speedMps":8.5,"recordedAt":"2026-12-03T10:00:00Z"}}

event: status
data: {"trackingNumber":"SD-…","status":"delivered","statusUpdatedAt":"…",
       "item":{"status":"delivered","title":"Delivered","description":"…","timestamp":"…","location":"Colombo"}}

event: location
data: {"latitude":6.928,"longitude":79.862,"accuracyMeters":10.0,"headingDegrees":92.0,"speedMps":7.9,
       "recordedAt":"2026-12-03T10:00:05Z"}
```
`courierLocation` is `null` when no recent fix exists. Show the map only while `locationSharingActive`
is true, and hide it when a `status` event moves the parcel out of `picked_up` / `in_transit` /
`out_for_delivery`.

### Public tracking stream
Same `snapshot` (the public tracking response) and `status` events. **It never carries location or
courier data.**

### Notification stream
```text
event: snapshot
data: {"unreadCount": 3}

event: notification
data: {"notification": { …NotificationResponse… }, "unreadCount": 4}
```

## Courier location reporting
```http
POST /api/v1/tracking/couriers/me/location
Authorization: Bearer <courier jwt>
Content-Type: application/json

{"latitude": 6.927079, "longitude": 79.861244, "accuracyMeters": 12, "headingDegrees": 90,
 "speedMps": 8.5, "recordedAt": "2026-12-03T10:00:00Z"}
```
Response `202 {"stored": true, "sharedWithParcels": 2}`.

- The courier is taken from the JWT, never from the body.
- `recordedAt` must be no more than 30s in the future and no more than 2 min old (`400` otherwise).
  Fixes older than the last stored one are ignored (`stored: false`).
- One fix per 2s per courier is accepted. Faster updates get `429` with `Retry-After`. The frontend
  sends at most one fix every 5s.
- A fix is only stored and shared while the courier carries a parcel in `picked_up`, `in_transit` or
  `out_for_delivery`. Otherwise the response is `202 {"stored": false, "sharedWithParcels": 0}`.

## Privacy rules
- Location goes only to the parcel owner, admins and dispatchers, never to the public stream, and only
  during the statuses above.
- Only the **last known** position is stored (table `courier_locations`), with no history. It is
  deleted once the courier has no active delivery. Positions older than 10 minutes are never shown.

## Architecture
```text
parcel/dispatch events ─► tracking.lifecycle.queue ─► TrackingLifecycleEventConsumer
                                                       ├─ tracking_events (timeline)
                                                       └─ parcel_tracking_state (projection)
                                                             │ after commit
courier POST location ─► CourierLocationService ─────────────┤
                         └─ courier_locations                ▼
                                                swiftdrop.realtime (topic exchange)
                                                  │ one exclusive queue per instance, TTL 10s
                                                  ▼
                                         SseHub (per instance) ─► open SSE streams
```
- Updates are published only **after the database commit**, so clients never see uncommitted state.
- Every service instance has its own auto-delete queue, so updates reach a stream whichever instance
  holds it (horizontal scaling).
- Real-time delivery is best effort. If the broker is briefly unavailable, clients resync from the
  snapshot on their next reconnect. Business processing is never affected.
- The gateway relays streams with `SseProxyController` (no buffering, no read timeout, virtual
  threads). The frontend nginx disables proxy buffering for `/stream` paths.

## Limits & tuning (environment variables)
| Variable | Default | Service |
| :--- | :--- | :--- |
| `REALTIME_SSE_MAX_STREAMS_PER_USER` | `5` | tracking, notification |
| `REALTIME_SSE_MAX_STREAMS_PER_TOPIC` | `200` (tracking) / `5` (notification) | tracking, notification |
| `REALTIME_SSE_MAX_STREAMS_TOTAL` | `2000` | tracking, notification |
| `REALTIME_SSE_TIMEOUT` | `30m` | tracking, notification |
| `REALTIME_SSE_HEARTBEAT_INTERVAL` | `20s` | tracking, notification |
| `GATEWAY_SSE_MAX_STREAM_DURATION` | `35m` (must exceed the stream timeout) | api-gateway |
| `GATEWAY_SSE_RESPONSE_HEADERS_TIMEOUT` | `15s` | api-gateway |
