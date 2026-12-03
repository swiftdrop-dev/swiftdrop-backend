
CREATE TABLE IF NOT EXISTS public.parcel_tracking_state (
    tracking_number   VARCHAR(64) PRIMARY KEY,
    parcel_id         VARCHAR(64) NOT NULL,
    customer_id       VARCHAR(64),
    courier_id        VARCHAR(64),
    status            VARCHAR(32) NOT NULL,
    status_updated_at TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_parcel_tracking_state_courier_status
    ON public.parcel_tracking_state (courier_id, status);


CREATE TABLE IF NOT EXISTS public.courier_locations (
    courier_id      VARCHAR(64) PRIMARY KEY,
    latitude        NUMERIC(9, 6) NOT NULL,
    longitude       NUMERIC(9, 6) NOT NULL,
    accuracy_m      DOUBLE PRECISION,
    heading_deg     DOUBLE PRECISION,
    speed_mps       DOUBLE PRECISION,
    recorded_at     TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_courier_locations_lat CHECK (latitude BETWEEN -90 AND 90),
    CONSTRAINT chk_courier_locations_lng CHECK (longitude BETWEEN -180 AND 180)
);


INSERT INTO public.parcel_tracking_state
    (tracking_number, parcel_id, customer_id, courier_id, status, status_updated_at, updated_at)
SELECT latest.tracking_number,
       latest.parcel_id,
       (SELECT e.customer_id FROM public.tracking_events e
         WHERE e.tracking_number = latest.tracking_number AND e.customer_id IS NOT NULL
         ORDER BY e.timestamp DESC, e.created_at DESC LIMIT 1),
       (SELECT e.courier_id FROM public.tracking_events e
         WHERE e.tracking_number = latest.tracking_number AND e.courier_id IS NOT NULL
         ORDER BY e.timestamp DESC, e.created_at DESC LIMIT 1),
       CASE lower(latest.status)
           WHEN 'created' THEN 'pending'
           WHEN 'pending_dispatch' THEN 'pending'
           WHEN 'assigned_pending_acceptance' THEN 'assigned'
           WHEN 'accepted' THEN 'assigned'
           WHEN 'failed' THEN 'delivery_failed'
           ELSE lower(latest.status)
       END,
       latest.timestamp,
       CURRENT_TIMESTAMP
FROM (
    SELECT DISTINCT ON (tracking_number) tracking_number, parcel_id, status, timestamp
    FROM public.tracking_events
    ORDER BY tracking_number, timestamp DESC, created_at DESC
) latest
ON CONFLICT (tracking_number) DO NOTHING;
