package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.enums.BarcodeRetrieveMode;

public interface RetrieveActiveBarcode {
    TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, BarcodeRetrieveMode mode);

    default TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId) {
        return findNotAuthorized(userId, initiativeId, BarcodeRetrieveMode.OLDEST);
    }

}
