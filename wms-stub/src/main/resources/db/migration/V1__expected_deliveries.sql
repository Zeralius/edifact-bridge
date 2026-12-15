-- What the suppliers announced. A delivery is identified by its supplier and the supplier's number.
CREATE TABLE expected_deliveries (
    id                 UUID        PRIMARY KEY,
    supplier_id        TEXT        NOT NULL,
    supplier_name      TEXT        NOT NULL,
    number             TEXT        NOT NULL,
    status             TEXT        NOT NULL CHECK (status IN ('EXPECTED', 'CANCELLED')),
    despatch_date      TEXT        NOT NULL, -- ISO 8601, a date or a date with time, as announced
    estimated_delivery TEXT        NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (supplier_id, number)
);

-- The packing hierarchy: the shipment, its pallets, the cartons on a pallet.
CREATE TABLE packing_levels (
    delivery_id UUID NOT NULL REFERENCES expected_deliveries (id) ON DELETE CASCADE,
    level_id    TEXT NOT NULL,
    parent_id   TEXT NOT NULL -- empty for the top level
);
CREATE INDEX idx_packing_levels_delivery ON packing_levels (delivery_id);

-- The labels goods receipt will scan.
CREATE TABLE handling_units (
    delivery_id  UUID NOT NULL REFERENCES expected_deliveries (id) ON DELETE CASCADE,
    level_id     TEXT NOT NULL,
    sscc         TEXT NOT NULL,
    package_type TEXT NOT NULL
);
CREATE INDEX idx_handling_units_delivery ON handling_units (delivery_id);
CREATE INDEX idx_handling_units_sscc ON handling_units (sscc);

CREATE TABLE delivery_lines (
    delivery_id  UUID    NOT NULL REFERENCES expected_deliveries (id) ON DELETE CASCADE,
    level_id     TEXT    NOT NULL,
    line_number  INTEGER NOT NULL,
    gtin         TEXT    NOT NULL,
    description  TEXT    NOT NULL,
    quantity     NUMERIC NOT NULL,
    unit         TEXT    NOT NULL,
    batch_number TEXT    NOT NULL,
    best_before  TEXT    NOT NULL,
    order_number TEXT    NOT NULL
);
CREATE INDEX idx_delivery_lines_delivery ON delivery_lines (delivery_id);

-- Inbox: the ids of messages already processed, so a repeated delivery changes nothing.
CREATE TABLE processed_messages (
    message_id   UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
