ALTER TABLE dispatch_race ADD COLUMN assignment_semantic_fingerprint BYTEA
    CHECK (assignment_semantic_fingerprint IS NULL OR octet_length(assignment_semantic_fingerprint) = 32);

ALTER TABLE dispatch_race ADD CONSTRAINT dispatch_race_semantic_fingerprint_only_when_accepted
    CHECK (outcome = 'ACCEPTED' OR assignment_semantic_fingerprint IS NULL);
