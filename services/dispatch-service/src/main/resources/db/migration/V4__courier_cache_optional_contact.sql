-- D13: dispatch now learns on-duty couriers' positions before their first job, from the courier directory and
-- tracking-service. The directory does not give dispatch couriers' phone numbers (and may not have a name),
-- so the matching cache keeps them optional instead of storing made-up values.
-- Relaxes constraints only: no rows are changed or deleted.

ALTER TABLE courier_status_cache
    ALTER COLUMN courier_name DROP NOT NULL,
    ALTER COLUMN courier_phone DROP NOT NULL;
