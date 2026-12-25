-- A document can go to several receivers. Each gets a delivery of its own, with its own attempts,
-- and one that is down or refuses a document changes nothing for the others. Until now there was
-- only the warehouse system.
ALTER TABLE outbox_deliveries ADD COLUMN receiver TEXT NOT NULL DEFAULT 'wms';
ALTER TABLE outbox_deliveries ALTER COLUMN receiver DROP DEFAULT; -- it was for the old rows

DROP INDEX idx_outbox_deliveries_pending;
CREATE INDEX idx_outbox_deliveries_pending ON outbox_deliveries (receiver, id) WHERE status = 'PENDING';
