# SwiftDrop endpoint map (Phase 0, from code on main)

Access = the service's SecurityConfig rule (first match). Ownership checks in code (owner/merchant/courier) come on top. `authenticated` = any signed-in role.


## auth-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/auth/admin/users` | ADMIN | yes | getUsers |
| GET | `/api/v1/auth/admin/users/{userId}` | ADMIN | yes | getUserById |
| PUT | `/api/v1/auth/admin/users/{userId}/role` | ADMIN | yes | updateUserRole |
| GET | `/api/v1/auth/admin/stats` | ADMIN | yes | getUserStats |
| POST | `/api/v1/auth/register` | authenticated | yes | register |
| POST | `/api/v1/auth/login` | authenticated | yes | login |
| POST | `/api/v1/auth/google` | authenticated | yes | googleLogin |

## courier-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/couriers/me` | COURIER, ADMIN | yes | getMyProfile |
| PUT | `/api/v1/couriers/me/availability` | COURIER, ADMIN | yes | updateMyAvailability |
| GET | `/api/v1/couriers/{id}` | DISPATCHER, ADMIN, service | yes | getCourierById |

## dispatch-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/dispatch/courier/jobs/my-jobs` | COURIER | yes | getMyJobs |
| POST | `/api/v1/dispatch/courier/jobs/{id}/decision` | COURIER | yes | submitDecision |
| POST | `/api/v1/dispatch/projections/couriers/sync` | ADMIN | yes | syncCourierStatus |
| POST | `/api/v1/dispatch/jobs` | DISPATCHER, ADMIN | yes | createJob |
| GET | `/api/v1/dispatch/jobs` | DISPATCHER, ADMIN | yes | getJobs |
| GET | `/api/v1/dispatch/jobs/unassigned` | DISPATCHER, ADMIN | yes | getUnassignedJobs |
| GET | `/api/v1/dispatch/jobs/active-assignments` | DISPATCHER, ADMIN | yes | getActiveAssignments |
| GET | `/api/v1/dispatch/jobs/summary` | DISPATCHER, ADMIN | yes | getSummary |
| GET | `/api/v1/dispatch/jobs/{id}` | DISPATCHER, ADMIN | yes | getJobById |
| GET | `/api/v1/dispatch/jobs/tracking/{trackingNumber}` | DISPATCHER, ADMIN | yes | getJobByTracking |
| GET | `/api/v1/dispatch/jobs/{id}/candidates` | DISPATCHER, ADMIN | yes | getCandidates |
| POST | `/api/v1/dispatch/jobs/{id}/assign` | DISPATCHER, ADMIN | yes | manualAssign |
| POST | `/api/v1/dispatch/jobs/{id}/cancel` | DISPATCHER, ADMIN | yes | cancelJob |
| POST | `/api/v1/dispatch/jobs/auto-dispatch` | DISPATCHER, ADMIN | yes | triggerAutoDispatch |
| POST | `/api/v1/dispatch/zones` | DISPATCHER, ADMIN | yes | createZone |
| GET | `/api/v1/dispatch/zones` | DISPATCHER, COURIER, ADMIN | yes | listActiveZones |
| GET | `/api/v1/dispatch/zones/{id}` | DISPATCHER, COURIER, ADMIN | yes | getZoneById |

## merchant-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/merchants/admin/pending` | ADMIN | yes | getPending |
| GET | `/api/v1/merchants/admin` | ADMIN | yes | getAll |
| POST | `/api/v1/merchants/admin/{id}/approve` | ADMIN | yes | approve |
| POST | `/api/v1/merchants/admin/{id}/reject` | ADMIN | yes | reject |
| POST | `/api/v1/merchants/admin/{id}/documents/{docId}/review` | ADMIN | yes | reviewDocument |
| POST | `/api/v1/merchants/admin/{id}/suspend` | ADMIN | yes | suspend |
| GET | `/api/v1/merchants/admin/{id}/audit-logs` | ADMIN | yes | getAuditLogs |
| POST | `/api/v1/merchants/{merchantId}/credentials` | DENY ALL | yes | generateKey |
| GET | `/api/v1/merchants/{merchantId}/credentials` | DENY ALL | yes | listKeys |
| DELETE | `/api/v1/merchants/{merchantId}/credentials/{credentialId}` | MERCHANT, ADMIN (+ owner check) | yes | revokeKey |
| POST | `/api/v1/merchants/onboarding/register` | MERCHANT, ADMIN | yes | register |
| GET | `/api/v1/merchants/onboarding/me` | MERCHANT | yes | getMyProfile |
| GET | `/api/v1/merchants/onboarding/{id}` | MERCHANT, ADMIN | yes | getById |
| PUT | `/api/v1/merchants/onboarding/{id}/profile` | MERCHANT, ADMIN | yes | updateProfile |
| POST | `/api/v1/merchants/onboarding/{id}/addresses` | MERCHANT, ADMIN | yes | addAddress |
| PUT | `/api/v1/merchants/onboarding/{id}/bank-account` | MERCHANT, ADMIN | yes | setBankAccount |
| POST | `/api/v1/merchants/onboarding/{id}/documents` | MERCHANT, ADMIN | yes | uploadDocument |
| POST | `/api/v1/merchants/onboarding/{id}/submit` | MERCHANT, ADMIN | yes | submit |
| PUT | `/api/v1/merchants/onboarding/{id}/webhook` | MERCHANT, ADMIN | yes | updateWebhook |
| POST | `/api/v1/merchants/orders` | DENY ALL | yes | createOrder |
| POST | `/api/v1/merchant/orders` | DENY ALL | yes | createOrder |
| POST | `/api/v1/merchants/orders/bulk` | DENY ALL | yes | createBulkOrders |
| POST | `/api/v1/merchant/orders/bulk` | DENY ALL | yes | createBulkOrders |
| GET | `/api/v1/merchants/orders` | DENY ALL | yes | listOrders |
| GET | `/api/v1/merchant/orders` | DENY ALL | yes | listOrders |
| GET | `/api/v1/merchants/orders/{id}` | DENY ALL | yes | getOrder |
| GET | `/api/v1/merchant/orders/{id}` | DENY ALL | yes | getOrder |
| POST | `/api/v1/merchants/{merchantId}/webhooks` | DENY ALL | yes | registerEndpoint |
| GET | `/api/v1/merchants/{merchantId}/webhooks` | DENY ALL | yes | listEndpoints |
| GET | `/api/v1/merchants/{merchantId}/webhooks/{endpointId}` | MERCHANT, ADMIN (+ owner check) | yes | getEndpoint |
| PUT | `/api/v1/merchants/{merchantId}/webhooks/{endpointId}` | MERCHANT, ADMIN (+ owner check) | yes | updateEndpoint |
| PATCH | `/api/v1/merchants/{merchantId}/webhooks/{endpointId}/toggle` | MERCHANT, ADMIN (+ owner check) | yes | toggleEndpoint |
| DELETE | `/api/v1/merchants/{merchantId}/webhooks/{endpointId}` | MERCHANT, ADMIN (+ owner check) | yes | deleteEndpoint |
| POST | `/api/v1/merchants/{merchantId}/webhooks/{endpointId}/rotate-secret` | MERCHANT, ADMIN (+ owner check) | yes | rotateSecret |
| GET | `/api/v1/merchants/{merchantId}/webhooks/deliveries` | MERCHANT, ADMIN (+ owner check) | yes | getDeliveries |
| GET | `/api/v1/merchants/{merchantId}/webhooks/deliveries/{deliveryId}` | MERCHANT, ADMIN (+ owner check) | yes | getDeliveryDetail |
| POST | `/api/v1/merchants/{merchantId}/webhooks/deliveries/{deliveryId}/retry` | MERCHANT, ADMIN (+ owner check) | yes | retryDelivery |

## notification-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/notifications` | authenticated | yes | getNotifications |
| GET | `/api/v1/notifications/{id}` | authenticated | yes | getNotificationById |
| PATCH | `/api/v1/notifications/{id}/read` | authenticated | yes | markAsRead |
| POST | `/api/v1/notifications/mark-all-read` | authenticated | yes | markAllAsRead |
| GET | `/api/v1/notifications/unread-count` | authenticated | yes | getUnreadCount |
| GET | `/api/v1/notifications/stream` | authenticated | yes | stream |

## parcel-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/parcels/admin/all` | ADMIN, DISPATCHER | yes | getAllParcels |
| GET | `/api/v1/parcels/admin/summary` | ADMIN, DISPATCHER | yes | getSummary |
| GET | `/api/v1/parcels/admin/daily-volume` | ADMIN, DISPATCHER | yes | getDailyVolume |
| POST | `/api/v1/parcels` | authenticated | yes | bookParcel |
| GET | `/api/v1/parcels/customer/me` | authenticated | yes | getMyParcels |
| GET | `/api/v1/parcels/{id}` | authenticated | yes | getParcelById |
| GET | `/api/v1/parcels/track/{trackingNumber}` | authenticated | yes | getParcelByTrackingNumber |
| POST | `/internal/v1/parcels/{parcelId}/assignments` | DENY ALL | NO | assign |
| GET | `/internal/v1/parcels` | DENY ALL | NO | findParcels |
| GET | `/internal/v1/parcels/{parcelId}/assignment-history` | DENY ALL | NO | getAssignmentHistory |
| GET | `/api/v1/parcels/me/assigned-deliveries` | authenticated | yes | getAssignedDeliveries |
| POST | `/api/v1/parcels/{id}/delivery-otp` | authenticated | yes | requestDeliveryOtp |
| POST | `/api/v1/parcels/{id}/delivery-otp/verify` | authenticated | yes | verifyDeliveryOtp |
| POST | `/api/v1/parcels/{id}/delivery-photo` | authenticated | yes | uploadDeliveryPhoto |
| POST | `/api/v1/parcels/{id}/complete` | authenticated | yes | completeDelivery |
| PATCH | `/api/v1/parcels/{id}/status` | authenticated | yes | updateParcelStatus |
| POST | `/api/v1/customer/parcels` | CUSTOMER | NO | create |
| GET | `/api/v1/customer/parcels` | CUSTOMER | NO | list |
| GET | `/api/v1/customer/parcels/{id}` | CUSTOMER | NO | get |
| GET | `/api/v1/customer/dashboard` | CUSTOMER | NO | dashboard |
| PUT | `/api/v1/customer/parcels/{id}/feedback` | CUSTOMER | NO | feedback |

## pricing-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| POST | `/api/v1/pricing/estimate` | PUBLIC | yes | calculateEstimate |
| GET | `/api/v1/pricing/ai-tool/estimate` | PUBLIC | yes | calculateForAiAssistant |
| GET | `/api/v1/receipts/{trackingNumber}` | authenticated | yes | downloadReceipt |
| GET | `/api/v1/zones` | PUBLIC | yes | getActiveZones |
| GET | `/api/v1/zones/admin/all` | ADMIN | yes | getAllZones |
| POST | `/api/v1/zones/admin` | ADMIN | yes | createZone |
| PUT | `/api/v1/zones/admin/{id}` | ADMIN | yes | updateZone |
| GET | `/api/v1/zones/admin/rates` | ADMIN | yes | getAllRates |
| PUT | `/api/v1/zones/admin/rates` | ADMIN | yes | saveOrUpdateRate |

## reporting-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/reports/dashboard-kpis` | ADMIN, DISPATCHER | yes | getDashboardKpis |
| GET | `/api/v1/reports/parcel-volume` | ADMIN, DISPATCHER | yes | getParcelVolume |
| GET | `/api/v1/reports/status-distribution` | ADMIN, DISPATCHER | yes | getStatusDistribution |
| GET | `/api/v1/reports/delivery-performance` | ADMIN, DISPATCHER | yes | getDeliveryPerformance |
| GET | `/api/v1/reports/courier-performance` | ADMIN, DISPATCHER | yes | getCourierPerformance |
| GET | `/api/v1/reports/merchant-volume` | ADMIN | yes | getMerchantVolume |

## tracking-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| POST | `/api/v1/tracking/couriers/me/location` | authenticated | yes | updateLocation |
| GET | `/api/v1/tracking/public/{trackingNumber}` | PUBLIC | yes | getPublicTracking |
| GET | `/api/v1/tracking/{trackingNumber}` | authenticated | yes | getCustomerTracking |
| GET | `/api/v1/tracking/{trackingNumber}/stream` | authenticated | yes | streamForOwner |
| GET | `/api/v1/tracking/public/{trackingNumber}/stream` | PUBLIC | yes | streamForPublic |

## webhook-service

| Method | Path | Access | Via gateway | Handler |
|---|---|---|---|---|
| GET | `/api/v1/merchant/webhooks/deliveries` | authenticated | yes | list |
| GET | `/api/v1/merchant/webhooks/deliveries/{id}` | authenticated | yes | detail |
| GET | `/api/v1/merchant/webhooks` | authenticated | yes | list |
| GET | `/api/v1/merchant/webhooks/{id}` | authenticated | yes | get |
| POST | `/api/v1/merchant/webhooks` | authenticated | yes | create |
| PATCH | `/api/v1/merchant/webhooks/{id}` | authenticated | yes | update |
| DELETE | `/api/v1/merchant/webhooks/{id}` | authenticated | yes | delete |
