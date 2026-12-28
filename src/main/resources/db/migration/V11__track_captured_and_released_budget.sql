-- released_cents is the unspent budget returned to the initiative once no further purchase is possible.
-- It is kept apart from allocated_spend_cents, which would otherwise report it as spent.
ALTER TABLE "idpay-pagamenti".beneficiary_budget
    ADD COLUMN captured_spend_cents BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN released_cents BIGINT NOT NULL DEFAULT 0 CHECK (released_cents >= 0),
    ADD CHECK (captured_spend_cents BETWEEN 0 AND allocated_spend_cents),
    ADD CHECK (allocated_spend_cents + released_cents <= initial_amount_cents);
