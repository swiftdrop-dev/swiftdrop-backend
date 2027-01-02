-- =============================================================================
-- Version: V7
-- Description: cash on delivery. Each delivered COD order becomes one collection:
-- COLLECTED (the courier holds the cash) -> HANDED_IN (SwiftDrop holds it) -> IN_PAYOUT.
-- Additive only.
-- =============================================================================

ALTER TABLE merchant_orders ADD COLUMN IF NOT EXISTS cod_amount NUMERIC(12, 2);

CREATE TABLE cod_payouts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID NOT NULL REFERENCES merchants (id),
    gross_amount NUMERIC(14, 2) NOT NULL,
    fee_amount NUMERIC(14, 2) NOT NULL,
    net_amount NUMERIC(14, 2) NOT NULL,
    order_count INTEGER NOT NULL,
    status VARCHAR(20) NOT NULL,
    bank_name VARCHAR(150) NOT NULL,
    branch_name VARCHAR(150) NOT NULL,
    account_number VARCHAR(50) NOT NULL,
    account_holder_name VARCHAR(255) NOT NULL,
    bank_reference VARCHAR(100),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    closed_by UUID,
    closed_at TIMESTAMPTZ,
    CONSTRAINT chk_cod_payout_status CHECK (status IN ('PENDING', 'PAID', 'CANCELLED')),
    CONSTRAINT chk_cod_payout_net CHECK (net_amount > 0 AND net_amount = gross_amount - fee_amount)
);
CREATE INDEX idx_cod_payouts_merchant ON cod_payouts (merchant_id, created_at DESC);

CREATE TABLE cod_collections (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id UUID NOT NULL UNIQUE,
    merchant_id UUID NOT NULL REFERENCES merchants (id),
    tracking_number VARCHAR(100) NOT NULL,
    merchant_order_ref VARCHAR(100) NOT NULL,
    courier_id VARCHAR(128) NOT NULL,
    amount NUMERIC(12, 2) NOT NULL,
    fee NUMERIC(12, 2) NOT NULL,
    status VARCHAR(20) NOT NULL,
    collected_at TIMESTAMPTZ NOT NULL,
    handed_in_at TIMESTAMPTZ,
    handed_in_by UUID,
    payout_id UUID REFERENCES cod_payouts (id),
    CONSTRAINT chk_cod_collection_status CHECK (status IN ('COLLECTED', 'HANDED_IN', 'IN_PAYOUT')),
    CONSTRAINT chk_cod_collection_amount CHECK (amount > 0 AND fee >= 0),
    CONSTRAINT chk_cod_collection_payout CHECK ((status = 'IN_PAYOUT') = (payout_id IS NOT NULL))
);
CREATE INDEX idx_cod_collections_courier ON cod_collections (courier_id, status);
CREATE INDEX idx_cod_collections_merchant ON cod_collections (merchant_id, status);
