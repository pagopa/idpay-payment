package it.gov.pagopa.payment.controller;

import it.gov.pagopa.payment.configuration.AppConfigurationProperties;
import it.gov.pagopa.payment.configuration.PaymentErrorManagerConfig;
import it.gov.pagopa.payment.configuration.ServiceExceptionConfig;
import it.gov.pagopa.payment.controller.payment.BeneficiaryBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.budget.BeneficiaryBudgetInitializationServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = BeneficiaryBudgetInitializationControllerImpl.class,
        excludeAutoConfiguration = {UserDetailsServiceAutoConfiguration.class, SecurityAutoConfiguration.class})
@AutoConfigureMockMvc(addFilters = false)
@Import({AppConfigurationProperties.class, BeneficiaryBudgetInitializationServiceImpl.class,
        PaymentErrorManagerConfig.class, ServiceExceptionConfig.class})
class BeneficiaryBudgetInitializationControllerTest {

    static final String ENDPOINT = "/idpay/internal/payment/beneficiary-budgets";
    private static final Instant PUBLISHED = Instant.parse("2026-11-30T09:00:00Z");

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private BarcodeRewardPolicyRepository policies;
    @MockitoBean
    private BeneficiaryBudgetRepository budgets;

    @Test
    void initializesAndReplaysHouseholdInitialAmountAcrossFamilyMembers() throws Exception {
        publishedPolicy(BeneficiaryType.NF, PUBLISHED);

        mockMvc.perform(request(body("payment-demo", "user-a", "\"family\"", "4201")))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        mockMvc.perform(request(body("payment-demo", "user-b", "\"family\"", "4201")))
                .andExpect(status().isNoContent());

        var order = inOrder(policies, budgets);
        var key = new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.NF, "family");
        for (int attempt = 0; attempt < 2; attempt++) {
            order.verify(policies).getPublishedPolicy("payment-demo");
            order.verify(budgets).initialize(key, 4201);
        }
        order.verifyNoMoreInteractions();
    }

    @Test
    void resolvesIndividualAndPreservesZeroInitialAmount() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED);

        mockMvc.perform(request(body("payment-demo", "user", "null", "0")))
                .andExpect(status().isNoContent());

        verify(budgets).initialize(new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user"), 0);
    }

    @Test
    void forwardsOneShotEnrollmentTimestampFromInternalApi() throws Exception {
        OffsetDateTime attempt = OffsetDateTime.parse("2026-12-01T10:00:00Z");
        when(policies.getPublishedPolicy("payment-demo")).thenReturn(new BarcodeRewardPolicy(
                new SnapshotId("payment-demo", PUBLISHED), BeneficiaryType.PF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.TEN, null, 1L));
        mockMvc.perform(request("""
                {"initiativeId":"payment-demo","userId":"user","beneficiaryBudgetCents":42,
                 "onboardingAttemptAt":"2026-12-01T10:00:00Z"}
                """)).andExpect(status().isNoContent());
        verify(budgets).initialize(new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user"), 42, attempt);
    }

    @Test
    void returnsExplicitConflictForDifferentInitialAmount() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED);
        var key = new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user");
        doThrow(new BeneficiaryBudgetAmountConflictException()).when(budgets).initialize(key, 43);

        mockMvc.perform(request(body("payment-demo", "user", "null", "43")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT"));
    }

    @Test
    void initializesUsingTheCurrentPublishedPolicyWithoutInitiativeConfiguration() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED.plusMillis(1));
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isNoContent());
        verify(budgets).initialize(new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user"), 42);
    }

    @Test
    void rejectsUnavailablePolicyWithoutWritingTheBudget() throws Exception {
        when(policies.getPublishedPolicy("payment-demo")).thenThrow(new IllegalStateException("Missing policy"));
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE"));
        verifyNoInteractions(budgets);
    }

    @Test
    void rejectsHouseholdInitializationWithoutFamilyRatherThanFallingBackToUser() throws Exception {
        publishedPolicy(BeneficiaryType.NF, PUBLISHED);
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_INVALID_REQUEST"));
        verifyNoInteractions(budgets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "null", "42.9", "\"42\"", "9223372036854775808"})
    void rejectsInvalidInitialAmountWithoutPolicyLookup(String initialAmountCents) throws Exception {
        mockMvc.perform(request(body("payment-demo", "user", "null", initialAmountCents)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_INVALID_REQUEST"));
        verifyNoInteractions(policies, budgets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{", "{\"initiativeId\":\"payment-demo\",\"userId\":\"user\"}"})
    void rejectsMissingFieldsAndMalformedBody(String body) throws Exception {
        mockMvc.perform(request(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_INVALID_REQUEST"));
        verifyNoInteractions(policies, budgets);
    }

    private void publishedPolicy(BeneficiaryType type, Instant revision) {
        when(policies.getPublishedPolicy("payment-demo")).thenReturn(
                new BarcodeRewardPolicy(new SnapshotId("payment-demo", revision), type, LocalDate.MIN, LocalDate.MAX,
                        BigDecimal.TEN, null, null));
    }

    private static MockHttpServletRequestBuilder request(String body) {
        return post(ENDPOINT).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String body(String initiativeId, String userId, String familyId, String initialAmountCents) {
        return """
                {"initiativeId":"%s","userId":"%s","familyId":%s,"beneficiaryBudgetCents":%s}
                """.formatted(initiativeId, userId, familyId, initialAmountCents);
    }
}
