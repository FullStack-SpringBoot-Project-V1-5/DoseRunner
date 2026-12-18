CREATE TABLE dispatch_timeout_outbox (
    order_id     UUID PRIMARY KEY REFERENCES medication_order (id),
    event_id     UUID NOT NULL UNIQUE,
    validated_at TIMESTAMPTZ NOT NULL,
    deadline     TIMESTAMPTZ NOT NULL CHECK (deadline > validated_at),
    trace_id     TEXT NOT NULL CHECK (length(trace_id) > 0),
    payload      BYTEA NOT NULL CHECK (octet_length(payload) > 0),
    sent_at      TIMESTAMPTZ
);

CREATE INDEX idx_dispatch_timeout_pending ON dispatch_timeout_outbox (deadline, order_id)
    WHERE sent_at IS NULL;
