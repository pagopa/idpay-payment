package it.gov.pagopa.payment.exception.custom;

import it.gov.pagopa.common.web.exception.ServiceException;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE;

public class BeneficiaryBudgetPolicyUnavailableException extends ServiceException {

    public BeneficiaryBudgetPolicyUnavailableException(Throwable cause) {
        super(PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE,
                "Published beneficiary budget policy is missing or unsupported", false, cause);
    }
}
