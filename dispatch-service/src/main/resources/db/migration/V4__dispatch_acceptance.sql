CREATE TABLE dispatch_order_outcome (
    order_id uuid PRIMARY KEY,
    outcome varchar(16) NOT NULL CHECK (outcome IN ('ACCEPTED', 'TIMED_OUT', 'REJECTED')),
    decision_id uuid NOT NULL UNIQUE,
    cause_id uuid NOT NULL,
    reason text,
    mission_id uuid,
    robot_id varchar(64),
    UNIQUE (order_id, mission_id, robot_id, decision_id, outcome),
    CHECK ((outcome = 'TIMED_OUT' AND mission_id IS NULL AND robot_id IS NULL)
        OR (outcome <> 'TIMED_OUT' AND mission_id IS NOT NULL AND robot_id IS NOT NULL))
);

CREATE TABLE dispatch_validation (
    order_id uuid PRIMARY KEY,
    payload_hash varchar(64) NOT NULL
);

ALTER TABLE dispatch_outbox
    ADD COLUMN flow_version integer NOT NULL DEFAULT 1 CHECK (flow_version IN (1, 2)),
    ADD COLUMN assignment_event_id uuid,
    ADD COLUMN assigned_sent_at timestamptz,
    ADD COLUMN command_state varchar(24) NOT NULL DEFAULT 'LEGACY_RECONCILE'
        CHECK (command_state IN ('LEGACY_RECONCILE', 'WAITING', 'READY', 'SUPPRESSED')),
    ADD COLUMN decision_id uuid,
    ADD COLUMN decision_outcome varchar(16),
    ADD CONSTRAINT dispatch_ready_requires_acceptance CHECK
        (command_state <> 'READY' OR (flow_version = 2 AND decision_id IS NOT NULL
            AND decision_outcome IS NOT NULL AND decision_outcome = 'ACCEPTED')),
    ADD CONSTRAINT dispatch_gated_assignment CHECK (flow_version <> 2 OR assignment_event_id IS NOT NULL),
    ADD CONSTRAINT dispatch_decision_binding FOREIGN KEY
        (order_id, mission_id, robot_id, decision_id, decision_outcome)
        REFERENCES dispatch_order_outcome(order_id, mission_id, robot_id, decision_id, outcome);

UPDATE dispatch_outbox SET assigned_sent_at = sent_at;
CREATE UNIQUE INDEX dispatch_initial_publication ON dispatch_outbox(order_id) WHERE flow_version = 2;
CREATE INDEX dispatch_assignment_pending ON dispatch_outbox(id)
    WHERE flow_version = 2 AND assigned_sent_at IS NULL AND command_state <> 'SUPPRESSED';
