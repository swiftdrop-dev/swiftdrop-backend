-- SwiftDrop Parcel Service: Schema Migration V8
-- Tables for the customer booking API (com.swiftdrop.parcel.customer.CustomerParcel).
-- The entity shipped without a migration, so ddl-auto=validate stopped parcel-service starting
-- ("missing table [customer_parcel_history]"). V8, not V7: some databases already record a V7
-- from an unmerged branch, and spring.flyway.out-of-order=true lets V8 apply after it.

CREATE TABLE IF NOT EXISTS public.customer_parcels (
    id                      VARCHAR(36)   PRIMARY KEY,
    version                 BIGINT        NOT NULL DEFAULT 0,
    tracking_number         VARCHAR(64)   NOT NULL,
    status                  VARCHAR(32)   NOT NULL,
    sender_id               VARCHAR(100)  NOT NULL,
    sender_name             VARCHAR(100),
    sender_phone            VARCHAR(32),
    recipient_name          VARCHAR(100)  NOT NULL,
    recipient_phone         VARCHAR(32)   NOT NULL,
    pickup_street           VARCHAR(200),
    pickup_city             VARCHAR(100),
    pickup_district         VARCHAR(100),
    pickup_postal_code      VARCHAR(5),
    recipient_street        VARCHAR(200),
    recipient_city          VARCHAR(100),
    recipient_district      VARCHAR(100),
    recipient_postal_code   VARCHAR(5),
    description             VARCHAR(500)  NOT NULL,
    weight                  NUMERIC(7,3)  NOT NULL,
    size                    VARCHAR(2)    NOT NULL,
    declared_value          NUMERIC(12,2),
    fragile                 BOOLEAN       NOT NULL DEFAULT FALSE,
    special_instructions    VARCHAR(1000),
    total_fee               NUMERIC(12,2) NOT NULL,
    payment_method          VARCHAR(16)   NOT NULL,
    payment_status          VARCHAR(16)   NOT NULL,
    created_at              TIMESTAMPTZ   NOT NULL,
    estimated_delivery_date DATE,
    rating                  INTEGER,
    feedback_comment        VARCHAR(1000),
    feedback_submitted_at   TIMESTAMPTZ,
    CONSTRAINT uq_customer_parcels_tracking_number UNIQUE (tracking_number),
    CONSTRAINT chk_customer_parcels_status CHECK (status IN
        ('CREATED','ASSIGNED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','FAILED','CANCELLED','RETURNED')),
    CONSTRAINT chk_customer_parcels_rating CHECK (rating IS NULL OR rating BETWEEN 1 AND 5)
);

CREATE INDEX IF NOT EXISTS idx_customer_parcel_sender_created
    ON public.customer_parcels (sender_id, created_at);

CREATE TABLE IF NOT EXISTS public.customer_parcel_history (
    parcel_id   VARCHAR(36)  NOT NULL,
    event_order INTEGER      NOT NULL,
    status      VARCHAR(32)  NOT NULL,
    "timestamp" TIMESTAMPTZ  NOT NULL,
    note        VARCHAR(500),
    CONSTRAINT pk_customer_parcel_history PRIMARY KEY (parcel_id, event_order),
    CONSTRAINT fk_customer_parcel_history_parcel FOREIGN KEY (parcel_id)
        REFERENCES public.customer_parcels (id) ON DELETE CASCADE
);
