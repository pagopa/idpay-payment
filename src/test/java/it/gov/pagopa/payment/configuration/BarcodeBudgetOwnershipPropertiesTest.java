package it.gov.pagopa.payment.configuration;

import it.gov.pagopa.payment.controller.payment.BarcodeBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetInitializationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BarcodeBudgetOwnershipPropertiesTest {

    private static final String OWNERSHIP = "app.bar-code.budget-ownership.";
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(AppConfigurationProperties.class);

    @Test
    void rejectsAnEnabledManifestWithNoClassifications() {
        context.withPropertyValues(OWNERSHIP + "enabled=true").run(result ->
                assertThat(result).getFailure()
                        .hasRootCauseMessage("Enabled barcode budget ownership requires initiative classifications"));
    }

    @Test
    void rejectsPaymentOwnershipWithoutPublishedRevision() {
        context.withPropertyValues(OWNERSHIP + "enabled=true", OWNERSHIP + "initiatives.example.owner=PAYMENT")
                .run(result -> assertThat(result).getFailure()
                        .hasRootCauseMessage("Payment ownership requires a published policy update date"));
    }

    @Test
    void enabledEndpointRequiresDedicatedCredential() {
        context.withUserConfiguration(BarcodeBudgetInitializationControllerImpl.class)
                .withBean(BarcodeBudgetInitializationService.class, () -> mock(BarcodeBudgetInitializationService.class))
                .withPropertyValues(OWNERSHIP + "enabled=true",
                        OWNERSHIP + "initiatives.example.owner=PAYMENT",
                        OWNERSHIP + "initiatives.example.policy-update-date=2026-11-30T09:00:00Z")
                .run(result -> assertThat(result).getFailure()
                        .hasRootCauseMessage("Barcode budget initialization requires a dedicated Wallet token"));
    }
}
