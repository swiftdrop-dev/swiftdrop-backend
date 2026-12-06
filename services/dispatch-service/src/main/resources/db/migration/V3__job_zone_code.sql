-- D35: zones are owned by pricing-service. A job keeps the zone code it was booked with (from parcel.created)
-- instead of depending on a dispatch_zones row that nothing populates. Additive only; no rows are deleted.

ALTER TABLE dispatch_jobs
    ADD COLUMN IF NOT EXISTS zone_code VARCHAR(50);

UPDATE dispatch_jobs j
   SET zone_code = z.zone_code
  FROM dispatch_zones z
 WHERE j.zone_id = z.id
   AND j.zone_code IS NULL;

CREATE INDEX IF NOT EXISTS idx_dispatch_jobs_zone_code_status ON dispatch_jobs (zone_code, status);
