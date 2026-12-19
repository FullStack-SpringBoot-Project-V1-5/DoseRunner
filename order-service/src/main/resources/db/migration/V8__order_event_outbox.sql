CREATE TABLE order_event_outbox (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id    UUID        NOT NULL UNIQUE,
    event_type  VARCHAR(64) NOT NULL,
    order_id    UUID        NOT NULL REFERENCES medication_order (id) DEFERRABLE INITIALLY DEFERRED,
    trace_id    TEXT,
    payload     BYTEA       NOT NULL CHECK (octet_length(payload) > 0),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    attempts    INTEGER     NOT NULL DEFAULT 0,
    last_error  TEXT,
    sent_at     TIMESTAMPTZ
);

CREATE INDEX idx_order_event_outbox_pending ON order_event_outbox (order_id, id) WHERE sent_at IS NULL;
