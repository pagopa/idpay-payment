package it.gov.pagopa.payment.exception.custom;

import it.gov.pagopa.common.web.exception.ServiceException;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT;

public class BeneficiaryBudgetAmountConflictException extends ServiceException {
    public BeneficiaryBudgetAmountConflictException() {
        super(PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT,
                "Beneficiary budget already exists with a different initial amount");
    }
}
