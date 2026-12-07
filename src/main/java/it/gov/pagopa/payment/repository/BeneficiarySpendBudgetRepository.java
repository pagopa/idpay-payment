package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.exception.custom.BeneficiarySpendBudgetGrantConflictException;
import it.gov.pagopa.payment.model.BeneficiarySpendBudget;
import it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey;

import java.util.Optional;

public interface BeneficiarySpendBudgetRepository {

    /** Reads without locking; an absent budget is returned as empty. */
    Optional<BeneficiarySpendBudget> findByKey(BeneficiarySpendBudgetKey key);

    /** Locks an existing budget until the caller's write transaction ends. */
    Optional<BeneficiarySpendBudget> findByKeyForUpdate(BeneficiarySpendBudgetKey key);

    /**
     * Inserts a new budget or accepts the same grant without modifying the existing budget.
     *
     * @throws BeneficiarySpendBudgetGrantConflictException if an existing budget has a different grant
     */
    void initialize(BeneficiarySpendBudgetKey key, long grantCents);
}
