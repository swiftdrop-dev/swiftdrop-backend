-- SwiftDrop Parcel Service: Schema Migration V11
-- Cash the courier collects from the recipient for the merchant (cash on delivery).
-- Nullable: NULL means nothing is collected. Additive only: no rows are changed or deleted.

ALTER TABLE public.parcels ADD COLUMN IF NOT EXISTS cod_amount NUMERIC(12, 2);
