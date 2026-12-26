package it.gov.pagopa.payment.service.initiativerule;

/**
 * Normalizes a published {@code trxCount} upper bound into {@code maxAuthorizations}, preserving
 * the semantics the policy reader has always enforced: an inclusive bound is the maximum itself,
 * an exclusive bound is one less, and a bound that would make the maximum negative is rejected.
 * The lower bound ({@code from}) does not affect the maximum and is not projected.
 */
final class TrxCountNormalizer {

    private TrxCountNormalizer() {
    }

    /**
     * @param to         published upper bound; required
     * @param toIncluded whether the upper bound is inclusive; required
     * @return the maximum number of authorizations
     * @throws InitiativeRuleNotRepresentedException when the bound is missing or cannot produce a nonnegative maximum
     */
    static Long maxAuthorizations(Long to, Boolean toIncluded) {
        if (to == null) {
            throw new InitiativeRuleNotRepresentedException("Barcode trxCount must define an upper bound");
        }
        if (toIncluded == null) {
            throw new InitiativeRuleNotRepresentedException("Barcode trxCount must define toIncluded");
        }
        if (to < (toIncluded ? 0 : 1)) {
            throw new InitiativeRuleNotRepresentedException("Barcode trxCount must define a nonnegative maximum");
        }
        return toIncluded ? to : to - 1;
    }
}
