ALTER TABLE medication_order ADD COLUMN idempotency_key VARCHAR(100)
    CHECK (idempotency_key IS NULL OR length(btrim(idempotency_key)) BETWEEN 1 AND 100);

CREATE UNIQUE INDEX medication_order_nurse_idempotency_key
    ON medication_order (nurse_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
