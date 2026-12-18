ALTER TABLE dispatch_order_outcome DROP CONSTRAINT dispatch_order_outcome_pkey;
ALTER TABLE dispatch_order_outcome ADD PRIMARY KEY (decision_id);
ALTER TABLE dispatch_order_outcome ADD COLUMN ordinal bigserial;
DROP INDEX dispatch_initial_publication;
ALTER TABLE dispatch_validation ADD COLUMN payload bytea;
CREATE TABLE dispatch_recovery (
    order_id uuid PRIMARY KEY,
    aborted_mission uuid NOT NULL REFERENCES missions(id) ON DELETE CASCADE,
    pending boolean NOT NULL DEFAULT true,
    trace_id text NOT NULL
);
CREATE TABLE dispatch_proposal_history (
    event_id uuid PRIMARY KEY,
    mission_id uuid NOT NULL REFERENCES missions(id) ON DELETE CASCADE,
    payload bytea NOT NULL
);
INSERT INTO dispatch_proposal_history SELECT assignment_event_id, mission_id, assigned
    FROM dispatch_outbox WHERE flow_version = 2;
