package it.gov.pagopa.payment.model;

public record BeneficiarySpendBudget(
        BeneficiarySpendBudgetKey key,
        long grantCents,
        long allocatedSpendCents,
        long trxNumber,
        long budgetVersion) {
}
