ALTER TABLE dispatch_timeout_outbox
    ADD COLUMN attempt SMALLINT NOT NULL DEFAULT 0 CHECK (attempt BETWEEN 0 AND 2);
ALTER TABLE dispatch_timeout_outbox DROP CONSTRAINT dispatch_timeout_outbox_pkey;
ALTER TABLE dispatch_timeout_outbox ADD PRIMARY KEY (order_id, attempt);

ALTER TABLE dispatch_race
    ADD COLUMN attempt             SMALLINT NOT NULL DEFAULT 0 CHECK (attempt BETWEEN 0 AND 2),
    ADD COLUMN aborted_by_event_id UUID UNIQUE,
    ADD COLUMN aborted_at          TIMESTAMPTZ;
ALTER TABLE dispatch_race DROP CONSTRAINT dispatch_race_pkey;
ALTER TABLE dispatch_race ADD PRIMARY KEY (order_id, attempt);
ALTER TABLE dispatch_race ADD CONSTRAINT dispatch_race_abort_only_of_an_acceptance
    CHECK ((aborted_by_event_id IS NULL) = (aborted_at IS NULL)
        AND (aborted_by_event_id IS NULL OR outcome = 'ACCEPTED'));
CREATE UNIQUE INDEX dispatch_race_mission_accepted_once ON dispatch_race (order_id, mission_id)
    WHERE mission_id IS NOT NULL;
