package it.gov.pagopa.payment.service.barcodepolicy;

/**
 * Raised when an initiative event or {@code reward_rule} document cannot be represented by the
 * Payment-owned barcode policy store. The projection treats it as a publish-time rejection
 * (alert + no policy document), never as a spend-time failure.
 */
public class BarcodePolicyNotRepresentedException extends RuntimeException {

    public BarcodePolicyNotRepresentedException(String reason) {
        super(reason);
    }

    public BarcodePolicyNotRepresentedException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
