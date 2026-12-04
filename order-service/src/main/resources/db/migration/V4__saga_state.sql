UPDATE medication_order SET status = 'DELIVERED' WHERE status = 'COMPLETED';
UPDATE medication_order SET status = 'CANCELLED' WHERE status = 'REJECTED';

ALTER TABLE medication_order DROP CONSTRAINT medication_order_status_check;
ALTER TABLE medication_order ADD CONSTRAINT medication_order_status_check
    CHECK (status IN ('PLACED', 'VALIDATED', 'ASSIGNED', 'PICKED_UP', 'DELIVERED', 'CANCELLED', 'MANUAL_DELIVERY'));

ALTER TABLE medication_order
    ADD COLUMN robot_id               VARCHAR(64),
    ADD COLUMN mission_id             VARCHAR(64),
    ADD COLUMN eta_seconds            INTEGER CHECK (eta_seconds >= 0),
    ADD COLUMN delivered_to           VARCHAR(64),
    ADD COLUMN manual_delivery_reason VARCHAR(64);

CREATE TABLE processed_event (
    event_id     UUID        PRIMARY KEY,
    event_type   VARCHAR(64) NOT NULL,
    order_id     UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_processed_event_order ON processed_event (order_id);
