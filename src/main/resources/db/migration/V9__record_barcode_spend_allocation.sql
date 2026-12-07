ALTER TABLE "idpay-pagamenti".beneficiary_budget
    ADD COLUMN total_amount_cents BIGINT NOT NULL DEFAULT 0 CHECK (total_amount_cents >= 0);

-- Keep internal allocation details out of the transaction row serialized by the outbox trigger.
CREATE TABLE "idpay-pagamenti".barcode_spend_allocation (
    transaction_id VARCHAR(64) PRIMARY KEY REFERENCES "idpay-pagamenti".transaction(id) ON DELETE CASCADE,
    initiative_id VARCHAR(64) NOT NULL,
    beneficiary_type VARCHAR(16) NOT NULL,
    beneficiary_id VARCHAR(64) NOT NULL,
    allocated_cents BIGINT NOT NULL CHECK (allocated_cents >= 0),
    count_delta SMALLINT NOT NULL CHECK (count_delta IN (0, 1)),
    amount_delta_cents BIGINT NOT NULL CHECK (amount_delta_cents >= 0),
    FOREIGN KEY (initiative_id, beneficiary_type, beneficiary_id)
        REFERENCES "idpay-pagamenti".beneficiary_budget (initiative_id, beneficiary_type, beneficiary_id)
);
