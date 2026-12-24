package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BarcodePolicyDocument;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyStore;
import org.springframework.core.convert.ConversionException;
import org.springframework.data.mapping.MappingException;

/**
 * Read path of the barcode reward policy after the cutover: a plain typed read of the
 * Payment-owned {@code payment_barcode_policy} collection, projected from the portal
 * {@code idpay-rule-update} events. No shared-document whitelist decoding and no dependency on
 * the reward calculator's rule model.
 *
 * <p>Error semantics are unchanged from the pre-cutover reader: a missing policy fails with
 * {@link IllegalStateException} ("missing"), which callers map to
 * {@code 503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE}; a document that cannot be represented
 * as a policy fails with the same exception type ("Unsupported ..."). The snapshot identity keeps
 * the {@code (initiativeId, updateDate)} behavior, with {@code updateDate} taken from the stored
 * {@code sourceUpdateDate}.</p>
 */
public class BarcodeRewardPolicyRepositoryImpl implements BarcodeRewardPolicyRepository {

    private final BarcodePolicyStore store;

    public BarcodeRewardPolicyRepositoryImpl(BarcodePolicyStore store) {
        this.store = store;
    }

    @Override
    public BarcodeRewardPolicy getPublishedPolicy(String initiativeId) {
        if (initiativeId == null || initiativeId.isBlank()) {
            throw new IllegalArgumentException("initiativeId is required");
        }
        BarcodePolicyDocument document = store.findById(initiativeId)
                .orElseThrow(() -> new IllegalStateException("Published barcode reward policy is missing"));
        try {
            return document.toPolicy();
        } catch (IllegalArgumentException | ConversionException | MappingException e) {
            throw new IllegalStateException("Unsupported published barcode reward policy: " + e.getMessage(), e);
        }
    }
}
