CREATE OR REPLACE FUNCTION "idpay-pagamenti".fn_transaction_revoked_immutable()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION
        'Cannot update status for a REVOKED transaction (id=%)',
        OLD.id
        USING ERRCODE = 'IDX01';
END;
$$;

DROP TRIGGER IF EXISTS trg_transaction_revoked_immutable ON "idpay-pagamenti".transaction;
CREATE TRIGGER trg_transaction_revoked_immutable
    BEFORE UPDATE OF status
    ON "idpay-pagamenti".transaction
    FOR EACH ROW
    WHEN (OLD.status = 'REVOKED' AND NEW.status IS DISTINCT FROM OLD.status)
    EXECUTE FUNCTION "idpay-pagamenti".fn_transaction_revoked_immutable();
