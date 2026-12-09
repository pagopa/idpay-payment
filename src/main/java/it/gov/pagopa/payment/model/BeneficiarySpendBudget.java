package it.gov.pagopa.payment.model;

public record BeneficiarySpendBudget(
        BeneficiarySpendBudgetKey key,
        long initialAmountCents,
        long allocatedSpendCents,
        long trxNumber,
        long budgetVersion) {
}
