-- SwiftDrop Parcel Service: Schema Migration V10 (D13)
-- Optional map pins for pickup and delivery, so dispatch can match couriers by distance.
-- Nullable: older parcels and bookings without a pin keep NULL (dispatch then labels the pickup location unknown).
-- Additive only: no rows are changed or deleted.

ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS pickup_latitude NUMERIC(10, 7);
ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS pickup_longitude NUMERIC(10, 7);
ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS delivery_latitude NUMERIC(10, 7);
ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS delivery_longitude NUMERIC(10, 7);
