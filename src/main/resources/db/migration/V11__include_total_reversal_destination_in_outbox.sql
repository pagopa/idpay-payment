-- Explicit v2 total reversals supply transaction-local event metadata. Legacy
-- status transitions continue to emit exactly the same generic outbox payload.
CREATE OR REPLACE FUNCTION "idpay-pagamenti".fn_transaction_outbox()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    outbox_event_id BIGINT;
    outbox_event_type VARCHAR(64);
    outbox_occurred_at TIMESTAMPTZ;
    outbox_payload JSONB;
    reversal_metadata JSONB;
BEGIN
    outbox_event_id := nextval(
        pg_get_serial_sequence('"idpay-pagamenti".transaction_outbox', 'id')
    );
    outbox_event_type := 'TRANSACTION_' || NEW.status;
    outbox_occurred_at := clock_timestamp();
    outbox_payload := jsonb_strip_nulls(to_jsonb(NEW)) || jsonb_build_object(
        'eventId', outbox_event_id::TEXT,
        'schemaVersion', 1,
        'eventType', outbox_event_type,
        'occurredAt', to_char(
            outbox_occurred_at AT TIME ZONE 'UTC',
            'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'
        ),
        'transactionRevision', NEW."transactionRevision"
    );

    IF NEW.status = 'REFUNDED' THEN
        reversal_metadata := NULLIF(current_setting('idpay.reversal_metadata', true), '')::jsonb;
        IF reversal_metadata ->> 'transactionId' = NEW.id
           AND (reversal_metadata ->> 'transactionRevision')::bigint = NEW."transactionRevision" THEN
            outbox_payload := outbox_payload || jsonb_build_object(
                'reversalId', outbox_event_id::TEXT,
                'reversalAmountCents', reversal_metadata -> 'reversalAmountCents',
                'reversalDestination', reversal_metadata ->> 'reversalDestination'
            );
        END IF;
    END IF;

    INSERT INTO "idpay-pagamenti".transaction_outbox (
        id, transaction_id, user_id, event_type, payload, created_at,
        transaction_revision, schema_version, occurred_at
    )
    OVERRIDING SYSTEM VALUE
    VALUES (
        outbox_event_id, NEW.id, NEW."userId", outbox_event_type, outbox_payload,
        outbox_occurred_at, NEW."transactionRevision", 1, outbox_occurred_at
    )
    ON CONFLICT (transaction_id, transaction_revision) DO NOTHING;

    RETURN NEW;
END;
$$;
