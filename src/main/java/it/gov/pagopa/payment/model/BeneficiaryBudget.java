package it.gov.pagopa.payment.model;

public record BeneficiaryBudget(
        BeneficiaryBudgetKey key,
        long initialAmountCents,
        long allocatedSpendCents,
        long transactionCount,
        long budgetVersion) {
}
