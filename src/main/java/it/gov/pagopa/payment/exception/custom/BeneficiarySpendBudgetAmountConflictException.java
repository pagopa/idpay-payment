package it.gov.pagopa.payment.exception.custom;

public class BeneficiarySpendBudgetAmountConflictException extends RuntimeException {

    public BeneficiarySpendBudgetAmountConflictException() {
        super("Beneficiary spend budget already exists with a different initial amount");
    }
}
