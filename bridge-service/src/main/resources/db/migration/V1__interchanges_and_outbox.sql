-- Every interchange the bridge answered, with the answer.
CREATE TABLE interchanges (
    id                  UUID        PRIMARY KEY,
    status              TEXT        NOT NULL CHECK (status IN ('ACCEPTED', 'REFUSED')),
    sender_id           TEXT        NOT NULL,
    sender_qualifier    TEXT        NOT NULL,
    recipient_id        TEXT        NOT NULL,
    recipient_qualifier TEXT        NOT NULL,
    control_reference   TEXT        NOT NULL,
    test                BOOLEAN     NOT NULL,
    content             BYTEA       NOT NULL, -- as received, UTF-8
    content_hash        TEXT        NOT NULL, -- SHA-256 without line breaks, to recognise a resend
    problems            TEXT        NOT NULL, -- JSON
    contrl              TEXT,                 -- the CONTRL that answered it; null if there was none
    received_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A sender uses a control reference once. Only accepted interchanges count: a refused one is
-- usually fixed and sent again under the same reference. A test run doesn't use up the reference
-- of the real interchange.
CREATE UNIQUE INDEX uq_interchanges_accepted
    ON interchanges (sender_id, sender_qualifier, control_reference, test)
    WHERE status = 'ACCEPTED';

-- The bridge's own control references, for the CONTRL messages it sends.
CREATE SEQUENCE contrl_reference;

-- Transactional outbox: documents for the warehouse, written in the same transaction as the
-- interchange they came in, then delivered by the relay.
CREATE TABLE outbox_deliveries (
    id              BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id      UUID        NOT NULL UNIQUE, -- the warehouse recognises a repeated delivery by it
    interchange_id  UUID        NOT NULL REFERENCES interchanges (id),
    document_number TEXT        NOT NULL,
    ordering_key    TEXT        NOT NULL, -- deliveries with the same key go out in order
    payload         TEXT        NOT NULL, -- JSON
    status          TEXT        NOT NULL DEFAULT 'PENDING'
                                CHECK (status IN ('PENDING', 'DELIVERED', 'PARKED')),
    attempts        INTEGER     NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    delivered_at    TIMESTAMPTZ
);
CREATE INDEX idx_outbox_deliveries_pending
    ON outbox_deliveries (ordering_key, id) WHERE status = 'PENDING';
CREATE INDEX idx_outbox_deliveries_interchange ON outbox_deliveries (interchange_id);
