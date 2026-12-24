package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleStore;
import org.springframework.core.convert.ConversionException;
import org.springframework.data.mapping.MappingException;
import org.springframework.stereotype.Repository;

/**
 * Read path of the barcode reward policy: a plain typed read of the Payment-owned
 * {@code payment_initiative_rule} collection, projected from the portal {@code idpay-rule-update}
 * events. No shared-document whitelist decoding and no dependency on the reward calculator's rule
 * model.
 *
 * <p>Error semantics: a missing policy fails with {@link IllegalStateException} ("missing"), which
 * callers map to {@code 503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE}; a document that cannot
 * be represented as a policy fails with the same exception type ("Unsupported ..."). The snapshot
 * identity keeps the {@code (initiativeId, updateDate)} behavior, with {@code updateDate} taken
 * from the stored {@code sourceUpdateDate}.</p>
 */
@Repository
public class BarcodeRewardPolicyRepositoryImpl implements BarcodeRewardPolicyRepository {

    private final InitiativeRuleStore store;

    public BarcodeRewardPolicyRepositoryImpl(InitiativeRuleStore store) {
        this.store = store;
    }

    @Override
    public BarcodeRewardPolicy getPublishedPolicy(String initiativeId) {
        if (initiativeId == null || initiativeId.isBlank()) {
            throw new IllegalArgumentException("initiativeId is required");
        }
        InitiativeRuleDocument document = store.findById(initiativeId)
                .orElseThrow(() -> new IllegalStateException("Published barcode reward policy is missing"));
        try {
            return document.toPolicy();
        } catch (IllegalArgumentException | ConversionException | MappingException e) {
            throw new IllegalStateException("Unsupported published barcode reward policy: " + e.getMessage(), e);
        }
    }
}
