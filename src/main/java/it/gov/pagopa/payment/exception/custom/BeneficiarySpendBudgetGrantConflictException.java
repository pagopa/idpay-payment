package it.gov.pagopa.payment.exception.custom;

public class BeneficiarySpendBudgetGrantConflictException extends RuntimeException {

    public BeneficiarySpendBudgetGrantConflictException() {
        super("Beneficiary spend budget already exists with a different grant");
    }
}
