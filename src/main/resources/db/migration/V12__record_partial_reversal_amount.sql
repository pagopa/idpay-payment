ALTER TABLE "idpay-pagamenti".transaction
    ADD COLUMN "partialReversalAmountCents" BIGINT
    CHECK ("partialReversalAmountCents" > 0);

CREATE FUNCTION "idpay-pagamenti".fn_keep_partial_reversal_amount()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD."partialReversalAmountCents" IS NOT NULL
       AND NEW."partialReversalAmountCents" IS DISTINCT FROM OLD."partialReversalAmountCents" THEN
        RAISE EXCEPTION 'Partial reversal amount cannot be changed once recorded';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_keep_partial_reversal_amount
BEFORE UPDATE ON "idpay-pagamenti".transaction
FOR EACH ROW EXECUTE FUNCTION "idpay-pagamenti".fn_keep_partial_reversal_amount();
