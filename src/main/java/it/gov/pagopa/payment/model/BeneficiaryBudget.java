package it.gov.pagopa.payment.model;

public record BeneficiaryBudget(
        BeneficiaryBudgetKey key,
        long initialAmountCents,
        long allocatedSpendCents,
        long transactionCount,
        long budgetVersion,
        long totalAmountCents,
        long capturedSpendCents,
        long releasedCents) {

    public BeneficiaryBudget(BeneficiaryBudgetKey key, long initialAmountCents, long allocatedSpendCents,
                             long transactionCount, long budgetVersion) {
        this(key, initialAmountCents, allocatedSpendCents, transactionCount, budgetVersion, 0);
    }

    public BeneficiaryBudget(BeneficiaryBudgetKey key, long initialAmountCents, long allocatedSpendCents,
                             long transactionCount, long budgetVersion, long totalAmountCents) {
        this(key, initialAmountCents, allocatedSpendCents, transactionCount, budgetVersion, totalAmountCents, 0, 0);
    }

    /** Budget the beneficiary can still spend. */
    public long availableCents() {
        return initialAmountCents - allocatedSpendCents - releasedCents;
    }
}
