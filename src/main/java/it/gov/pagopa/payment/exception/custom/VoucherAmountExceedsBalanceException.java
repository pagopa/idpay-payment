package it.gov.pagopa.payment.exception.custom;

import it.gov.pagopa.common.web.exception.ServiceException;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;

public class VoucherAmountExceedsBalanceException extends ServiceException {

    public VoucherAmountExceedsBalanceException(String initiativeId) {
        super(ExceptionCode.VOUCHER_AMOUNT_EXCEEDS_BALANCE,
                "The requested voucher amount exceeds the available Wallet balance for initiative [%s]".formatted(initiativeId),
                false, null);
    }
}
