package it.gov.pagopa.payment.model;

public record BeneficiaryBudget(
        BeneficiaryBudgetKey key,
        long initialAmountCents,
        long allocatedSpendCents,
        long transactionCount,
        long budgetVersion,
        long totalAmountCents) {

    public BeneficiaryBudget(BeneficiaryBudgetKey key, long initialAmountCents, long allocatedSpendCents,
                             long transactionCount, long budgetVersion) {
        this(key, initialAmountCents, allocatedSpendCents, transactionCount, budgetVersion, 0);
    }
}
