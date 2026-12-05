-- SwiftDrop Parcel Service: Schema Migration V9 (D11)
-- The delivery OTP is emailed. recipient_email is optional on a booking; sender_email is the booking
-- customer's account email (from their token), used when no recipient email was given.
-- Additive only: no rows are changed or deleted.

ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS recipient_email VARCHAR(254);
ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS sender_email VARCHAR(254);
