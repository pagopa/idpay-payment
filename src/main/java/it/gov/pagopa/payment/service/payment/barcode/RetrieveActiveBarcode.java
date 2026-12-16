package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;

public interface RetrieveActiveBarcode {
    TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, it.gov.pagopa.payment.enums.BarcodeRetrieveMode mode);

    default TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId) {
        return findNotAuthorized(userId, initiativeId, it.gov.pagopa.payment.enums.BarcodeRetrieveMode.OLDEST);
    }

}
