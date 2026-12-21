-- The bridge's own control references for the messages it writes to carriers. A sequence never gives
-- a number twice, not after a restart and not when a transaction is rolled back. It may leave gaps.
CREATE SEQUENCE iftmin_reference;

-- Instructions for transport (IFTMIN), one per shipment. They stay here until the carrier fetches
-- them.
CREATE TABLE carrier_messages (
    control_reference TEXT        PRIMARY KEY,
    shipment_number   TEXT        NOT NULL UNIQUE, -- one message, however often it is reported
    shipment          TEXT        NOT NULL,        -- JSON, to tell a repeat from other content
    carrier_gln       TEXT        NOT NULL,
    content           BYTEA       NOT NULL,        -- the interchange as it goes out, ISO 8859-1
    created_at        TIMESTAMPTZ NOT NULL,
    confirmed_at      TIMESTAMPTZ                  -- when the carrier said it has the message
);
CREATE INDEX idx_carrier_messages_waiting
    ON carrier_messages (carrier_gln, created_at) WHERE confirmed_at IS NULL;
