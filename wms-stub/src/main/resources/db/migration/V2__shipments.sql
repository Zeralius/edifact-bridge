-- Shipments that are ready. Each row is its own outbox entry: storing the shipment and noting that
-- the bridge must hear of it is one insert.
CREATE TABLE shipments (
    number          TEXT        PRIMARY KEY,
    payload         TEXT        NOT NULL, -- JSON, as the bridge gets it
    status          TEXT        NOT NULL DEFAULT 'PENDING'
                                CHECK (status IN ('PENDING', 'REPORTED', 'REFUSED')),
    attempts        INTEGER     NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_answer     TEXT, -- what the bridge said, or why it could not be reached
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_shipments_pending ON shipments (next_attempt_at) WHERE status = 'PENDING';
