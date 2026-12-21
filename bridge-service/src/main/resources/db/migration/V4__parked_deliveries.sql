-- The metrics count parked documents on every scrape, in a table that only grows.
CREATE INDEX idx_outbox_deliveries_parked ON outbox_deliveries (id) WHERE status = 'PARKED';
