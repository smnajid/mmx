-- rejection_origin: why an order is REJECTED (TRADER desk decision vs ROUTING_FAILURE).
-- Nullable, no backfill: NULL honestly reads "rejected before origin tracking".
ALTER TABLE money_market_order
    ADD COLUMN rejection_origin VARCHAR(20) NULL
        CHECK (rejection_origin IN ('TRADER', 'ROUTING_FAILURE'));
