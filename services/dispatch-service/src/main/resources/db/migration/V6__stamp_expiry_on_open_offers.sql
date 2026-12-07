-- D40: pending offers made before the 60 s offer window existed have no expiry, so the sweep never released
-- them and their couriers were left out of every candidate list. Give them an expiry in the past: the next sweep
-- (every 15 s) marks them EXPIRED and returns the jobs to the queue, through the normal code path.
UPDATE dispatch_jobs
   SET offer_expires_at = now(),
       updated_at = now(),
       version = version + 1
 WHERE status = 'ASSIGNED_PENDING_ACCEPTANCE'
   AND offer_expires_at IS NULL;
