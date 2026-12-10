package it.gov.pagopa.payment.exception.custom;

public class BeneficiaryBudgetAmountConflictException extends RuntimeException {

    public BeneficiaryBudgetAmountConflictException() {
        super("Beneficiary budget already exists with a different initial amount");
    }
}
