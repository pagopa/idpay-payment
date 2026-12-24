package it.gov.pagopa.payment.configuration;

import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepositoryImpl;
import it.gov.pagopa.payment.repository.RewardRuleBarcodePolicyRepository;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.convert.MongoConverter;

/**
 * Selects the barcode reward policy read path through {@code app.barcode-policy.read-source}:
 *
 * <ul>
 *   <li>{@code reward-rule} (default) — the pre-cutover reader of the shared {@code reward_rule}
 *       document, kept as the rollback source;</li>
 *   <li>{@code payment-policy} — the cutover reader of the Payment-owned
 *       {@code payment_barcode_policy} collection.</li>
 * </ul>
 *
 * <p>Deployment ordering: the projection consumer and the backfill must be live and verified
 * before flipping the flag to {@code payment-policy}; see
 * {@code docs/barcode-policy-projection.md}. The legacy reader is removed after the cutover is
 * stable.</p>
 */
@Configuration
public class BarcodePolicyReadSourceConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "app.barcode-policy", name = "read-source", havingValue = "payment-policy")
    public BarcodeRewardPolicyRepository paymentBarcodePolicyRepository(BarcodePolicyStore store) {
        return new BarcodeRewardPolicyRepositoryImpl(store);
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.barcode-policy", name = "read-source", havingValue = "reward-rule",
            matchIfMissing = true)
    public BarcodeRewardPolicyRepository rewardRuleBarcodePolicyRepository(MongoOperations mongoOperations,
                                                                           MongoConverter mongoConverter) {
        return new RewardRuleBarcodePolicyRepository(mongoOperations, mongoConverter);
    }
}
