CREATE TABLE "idpay-pagamenti".beneficiary_spend_budget (
    initiative_id VARCHAR(64) NOT NULL,
    beneficiary_type VARCHAR(16) NOT NULL,
    beneficiary_id VARCHAR(64) NOT NULL,
    initial_amount_cents BIGINT NOT NULL CHECK (initial_amount_cents >= 0),
    allocated_spend_cents BIGINT NOT NULL DEFAULT 0,
    trx_number BIGINT NOT NULL DEFAULT 0 CHECK (trx_number >= 0),
    budget_version BIGINT NOT NULL DEFAULT 0 CHECK (budget_version >= 0),
    PRIMARY KEY (initiative_id, beneficiary_type, beneficiary_id),
    CHECK (beneficiary_type IN ('PF', 'NF')),
    CHECK (allocated_spend_cents BETWEEN 0 AND initial_amount_cents)
);
