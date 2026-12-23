package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.entity.Transaction;

public interface ReversalTransactionRepository {

    /**
     * Persists the partial reversal and its event in the same PostgreSQL transaction.
     * The caller must supply the authoritative updated beneficiary counters and
     * coordinate operation-level idempotency before invoking this method.
     */
    Transaction updatePartialReversalAndCreateEvent(PartialReversalCommand command);

    Transaction updateTotalReversalAndCreateEvent(TotalReversalCommand command);
}
