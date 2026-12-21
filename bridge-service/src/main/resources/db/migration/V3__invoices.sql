-- Invoices go through the outbox too. The type says where in the warehouse a document belongs.
ALTER TABLE outbox_deliveries
    ADD COLUMN document_type TEXT NOT NULL DEFAULT 'DESPATCH_ADVICE'
        CHECK (document_type IN ('DESPATCH_ADVICE', 'INVOICE'));
ALTER TABLE outbox_deliveries ALTER COLUMN document_type DROP DEFAULT; -- it was for the old rows

-- An invoice can be about several deliveries and has to wait for the despatch advice of each, so a
-- document can have several ordering keys now. Documents that share one go out in order.
DROP INDEX idx_outbox_deliveries_pending;
ALTER TABLE outbox_deliveries
    ALTER COLUMN ordering_key TYPE TEXT[] USING ARRAY[ordering_key];
ALTER TABLE outbox_deliveries RENAME COLUMN ordering_key TO ordering_keys;
CREATE INDEX idx_outbox_deliveries_pending ON outbox_deliveries (id) WHERE status = 'PENDING';
CREATE INDEX idx_outbox_deliveries_pending_keys
    ON outbox_deliveries USING gin (ordering_keys) WHERE status = 'PENDING';
