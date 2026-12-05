-- =============================================================================
-- Version: V6
-- Description: merchant order status follows the parcel (D22). Records which
-- parcel event set the status and when it happened, so redelivered or
-- out-of-order events never move an order backwards.
-- =============================================================================

ALTER TABLE merchant_orders ADD COLUMN IF NOT EXISTS status_updated_at TIMESTAMPTZ;
ALTER TABLE merchant_orders ADD COLUMN IF NOT EXISTS last_status_event_id VARCHAR(100);
