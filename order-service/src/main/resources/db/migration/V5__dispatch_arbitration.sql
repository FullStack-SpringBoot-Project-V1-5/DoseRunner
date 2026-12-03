ALTER TABLE processed_event ADD COLUMN payload_fingerprint BYTEA
    CHECK (payload_fingerprint IS NULL OR octet_length(payload_fingerprint) = 32);

CREATE TABLE dispatch_race (
    order_id               UUID        PRIMARY KEY REFERENCES medication_order (id),
    outcome                VARCHAR(16) NOT NULL CHECK (outcome IN ('ACCEPTED', 'TIMED_OUT')),
    cause_event_id         UUID        NOT NULL UNIQUE,
    mission_id             VARCHAR(64),
    robot_id               VARCHAR(64),
    assignment_fingerprint BYTEA,
    decision_event_id      UUID        NOT NULL UNIQUE,
    decided_at             TIMESTAMPTZ NOT NULL,
    CHECK ((outcome = 'ACCEPTED' AND mission_id IS NOT NULL AND robot_id IS NOT NULL
               AND octet_length(assignment_fingerprint) = 32)
        OR (outcome = 'TIMED_OUT' AND mission_id IS NULL AND robot_id IS NULL AND assignment_fingerprint IS NULL))
);

CREATE TABLE dispatch_decision_outbox (
    event_id           UUID        PRIMARY KEY,
    order_id           UUID        NOT NULL REFERENCES medication_order (id),
    causation_event_id UUID        NOT NULL UNIQUE,
    outcome            VARCHAR(16) NOT NULL CHECK (outcome IN ('ACCEPTED', 'TIMED_OUT', 'REJECTED')),
    trace_id           TEXT        NOT NULL CHECK (length(trace_id) > 0),
    payload            BYTEA       NOT NULL CHECK (octet_length(payload) > 0),
    created_at         TIMESTAMPTZ NOT NULL,
    sent_at            TIMESTAMPTZ
);

CREATE INDEX idx_dispatch_decision_pending ON dispatch_decision_outbox (created_at, event_id)
    WHERE sent_at IS NULL;
CREATE INDEX idx_dispatch_decision_order ON dispatch_decision_outbox (order_id);
