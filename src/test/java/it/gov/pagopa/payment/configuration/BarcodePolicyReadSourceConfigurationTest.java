package it.gov.pagopa.payment.configuration;

import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepositoryImpl;
import it.gov.pagopa.payment.repository.RewardRuleBarcodePolicyRepository;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.convert.MongoConverter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The read-path cutover is a configuration flip: the default keeps the pre-cutover reader of the
 * shared {@code reward_rule} document, and {@code app.barcode-policy.read-source=payment-policy}
 * switches to the Payment-owned {@code payment_barcode_policy} collection. Exactly one repository
 * is active at a time.
 */
class BarcodePolicyReadSourceConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(BarcodePolicyReadSourceConfiguration.class)
            .withBean(BarcodePolicyStore.class, () -> mock(BarcodePolicyStore.class))
            .withBean(MongoOperations.class, () -> mock(MongoOperations.class))
            .withBean(MongoConverter.class, () -> mock(MongoConverter.class));

    @Test
    void keepsTheSharedDocumentReaderByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(BarcodeRewardPolicyRepository.class);
            assertThat(context.getBean(BarcodeRewardPolicyRepository.class))
                    .isInstanceOf(RewardRuleBarcodePolicyRepository.class);
        });
    }

    @Test
    void switchesToThePaymentOwnedCollectionWhenTheFlagIsFlipped() {
        runner.withPropertyValues("app.barcode-policy.read-source=payment-policy").run(context -> {
            assertThat(context).hasSingleBean(BarcodeRewardPolicyRepository.class);
            assertThat(context.getBean(BarcodeRewardPolicyRepository.class))
                    .isInstanceOf(BarcodeRewardPolicyRepositoryImpl.class);
        });
    }

    @Test
    void providesNoReaderForAnUnknownReadSourceValueSoStartupFailsFast() {
        // A typo in the cutover flag must not silently pick a read path: with no matching bean the
        // application context fails at injection time instead of enforcing an unintended source.
        runner.withPropertyValues("app.barcode-policy.read-source=unknown").run(context ->
                assertThat(context).doesNotHaveBean(BarcodeRewardPolicyRepository.class));
    }
}
