package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;

import java.util.Optional;

public interface BeneficiaryBudgetRepository {

    /** Reads without locking; an absent budget is returned as empty. */
    Optional<BeneficiaryBudget> findByKey(BeneficiaryBudgetKey key);

    /** Locks an existing budget until the caller's write transaction ends. */
    Optional<BeneficiaryBudget> findByKeyForUpdate(BeneficiaryBudgetKey key);

    /** Adds a successful authorization's reward spend and transaction amount, incrementing its count once. */
    BeneficiaryBudget applyAuthorization(BeneficiaryBudget locked, long spendCents,
                                         long transactionAmountCents);

    /** Reverses one recorded authorization and advances the locked budget's version. */
    BeneficiaryBudget releaseAllocation(BeneficiaryBudget locked, long spendCents,
                                        long transactionAmountCents);

    /** Records captured spend and the unspent cents returned to the initiative, advancing the budget's version. */
    BeneficiaryBudget applyCapture(BeneficiaryBudget locked, long capturedCents, long releasedCents);

    /**
     * Inserts a new budget or accepts the same initial amount without modifying the existing budget.
     * Runs in a READ COMMITTED write transaction; any existing caller transaction must use
     * that isolation level so the conflict lookup can see a concurrently committed budget.
     *
     * @throws BeneficiaryBudgetAmountConflictException if an existing budget has a different initial amount
     */
    void initialize(BeneficiaryBudgetKey key, long initialAmountCents);
}
