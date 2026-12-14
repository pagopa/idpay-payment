package it.gov.pagopa.payment.configuration;

import it.gov.pagopa.payment.controller.payment.BeneficiaryBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.service.payment.budget.BeneficiaryBudgetInitializationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BeneficiaryBudgetInitializationConfigurationTest {

    @Test
    void enabledEndpointDoesNotRequireSeparateCredential() {
        new ApplicationContextRunner().withUserConfiguration(BeneficiaryBudgetInitializationControllerImpl.class)
                .withBean(BeneficiaryBudgetInitializationService.class, () -> mock(BeneficiaryBudgetInitializationService.class))
                .withPropertyValues("app.beneficiary-budget.initialization.enabled=true")
                .run(result -> assertThat(result).hasNotFailed()
                        .hasSingleBean(BeneficiaryBudgetInitializationControllerImpl.class));
    }
}
