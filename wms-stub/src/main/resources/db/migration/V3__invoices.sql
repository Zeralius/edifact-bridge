-- Invoices for deliveries this warehouse knows. An invoice is identified by its supplier and the
-- supplier's number.
CREATE TABLE invoices (
    supplier_id  TEXT        NOT NULL,
    number       TEXT        NOT NULL,
    invoice_date TEXT        NOT NULL, -- ISO 8601
    due_date     TEXT        NOT NULL, -- empty if the supplier didn't say
    currency     TEXT        NOT NULL,
    total        NUMERIC     NOT NULL,
    received_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (supplier_id, number)
);

-- The deliveries an invoice is about, by number: a replaced delivery gets a new id, and the invoice
-- is still about it.
CREATE TABLE invoice_deliveries (
    supplier_id     TEXT NOT NULL,
    invoice_number  TEXT NOT NULL,
    delivery_number TEXT NOT NULL,
    PRIMARY KEY (supplier_id, invoice_number, delivery_number),
    FOREIGN KEY (supplier_id, invoice_number) REFERENCES invoices (supplier_id, number)
);
