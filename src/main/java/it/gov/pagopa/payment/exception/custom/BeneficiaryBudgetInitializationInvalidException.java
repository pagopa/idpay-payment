package it.gov.pagopa.payment.exception.custom;

import it.gov.pagopa.common.web.exception.ServiceException;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;

public class BeneficiaryBudgetInitializationInvalidException extends ServiceException {

    public BeneficiaryBudgetInitializationInvalidException(String message, Throwable cause) {
        super(PAYMENT_INVALID_REQUEST, message, false, cause);
    }
}
