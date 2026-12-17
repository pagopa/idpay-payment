package it.gov.pagopa.payment.enums;

import java.util.Arrays;
import java.util.Optional;

/**
 * Defines the selection criteria for retrieving a barcode transaction.
 */
public enum BarcodeRetrieveMode {
    OLDEST,
    LATEST;

    public static Optional<BarcodeRetrieveMode> fromValue(String value) {
        return Arrays.stream(values())
                .filter(mode -> mode.name().equals(value))
                .findFirst();
    }
}

