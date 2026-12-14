package it.gov.pagopa.payment.configuration;

import it.gov.pagopa.payment.controller.payment.BarcodeBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetInitializationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BarcodeBudgetInitializationConfigurationTest {

    @Test
    void enabledEndpointDoesNotRequireSeparateCredential() {
        new ApplicationContextRunner().withUserConfiguration(BarcodeBudgetInitializationControllerImpl.class)
                .withBean(BarcodeBudgetInitializationService.class, () -> mock(BarcodeBudgetInitializationService.class))
                .withPropertyValues("app.bar-code.budget-ownership.enabled=true")
                .run(result -> assertThat(result).hasNotFailed()
                        .hasSingleBean(BarcodeBudgetInitializationControllerImpl.class));
    }
}
