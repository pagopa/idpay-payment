package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.enums.BarcodeRetrieveMode;

public interface RetrieveActiveBarcode {
    TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId);

    TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, BarcodeRetrieveMode mode);

}
