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

    /**
     * Inserts a new budget or accepts the same initial amount without modifying the existing budget.
     *
     * @throws BeneficiaryBudgetAmountConflictException if an existing budget has a different initial amount
     */
    void initialize(BeneficiaryBudgetKey key, long initialAmountCents);
}
