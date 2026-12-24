package it.gov.pagopa.payment.service.initiativerule;

/**
 * Raised when an initiative event or {@code reward_rule} document cannot be represented by the
 * Payment-owned initiative rule store. The projection treats it as a publish-time rejection
 * (alert + no document projected), never as a spend-time failure.
 */
public class InitiativeRuleNotRepresentedException extends RuntimeException {

    public InitiativeRuleNotRepresentedException(String reason) {
        super(reason);
    }

    public InitiativeRuleNotRepresentedException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
