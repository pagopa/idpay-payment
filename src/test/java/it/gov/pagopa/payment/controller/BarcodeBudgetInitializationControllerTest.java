package it.gov.pagopa.payment.controller;

import it.gov.pagopa.payment.configuration.AppConfigurationProperties;
import it.gov.pagopa.payment.configuration.PaymentErrorManagerConfig;
import it.gov.pagopa.payment.controller.payment.BarcodeBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetInitializationServiceImpl;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetPolicyService;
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

import static it.gov.pagopa.payment.controller.payment.BarcodeBudgetInitializationController.WALLET_TOKEN_HEADER;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = BarcodeBudgetInitializationControllerImpl.class,
        excludeAutoConfiguration = {UserDetailsServiceAutoConfiguration.class, SecurityAutoConfiguration.class},
        properties = {
        "app.bar-code.budget-ownership.enabled=true",
        "app.bar-code.budget-ownership.initiatives.payment-demo.owner=PAYMENT",
        "app.bar-code.budget-ownership.initiatives.payment-demo.policy-update-date=2026-11-30T09:00:00Z",
        "app.bar-code.budget-ownership.initiatives.payment-demo.voucher-mode=PER_BARCODE",
        "app.bar-code.budget-ownership.initiatives.calculator-demo.owner=CALCULATOR",
        "app.bar-code.budget-initialization.wallet-token=" + BarcodeBudgetInitializationControllerTest.TEST_TOKEN
})
@AutoConfigureMockMvc(addFilters = false)
@Import({AppConfigurationProperties.class, BarcodeBudgetInitializationServiceImpl.class, BarcodeBudgetPolicyService.class,
        PaymentErrorManagerConfig.class})
class BarcodeBudgetInitializationControllerTest {

    static final String TEST_TOKEN = "mockmvc-fixture-token-not-a-production-credential";
    static final String ENDPOINT = "/idpay/internal/payment/bar-code/budgets/initialize";
    private static final Instant PUBLISHED = Instant.parse("2026-11-30T09:00:00Z");

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private BarcodeRewardPolicyRepository policies;
    @MockitoBean
    private BeneficiaryBudgetRepository budgets;

    @Test
    void initializesAndReplaysOriginalHouseholdGrantAcrossFamilyMembers() throws Exception {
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
    void resolvesIndividualAndPreservesZeroGrant() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED);

        mockMvc.perform(request(body("payment-demo", "user", "null", "0")))
                .andExpect(status().isNoContent());

        verify(budgets).initialize(new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user"), 0);
    }

    @Test
    void returnsExplicitConflictForDifferentGrant() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED);
        var key = new BeneficiaryBudgetKey("payment-demo", BeneficiaryType.PF, "user");
        doThrow(new BeneficiaryBudgetAmountConflictException()).when(budgets).initialize(key, 43);

        mockMvc.perform(request(body("payment-demo", "user", "null", "43")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_GRANT_CONFLICT"));
    }

    @Test
    void rejectsMissingOrInvalidCredentialBeforeRepositoryAccess() throws Exception {
        var body = body("payment-demo", "user", "null", "42");
        mockMvc.perform(post(ENDPOINT).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_CALLER_FORBIDDEN"));
        mockMvc.perform(post(ENDPOINT).header(WALLET_TOKEN_HEADER, "impostor")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_CALLER_FORBIDDEN"));

        verifyNoInteractions(policies, budgets);
    }

    @Test
    void rejectsCalculatorAndUnknownInitiativesWithoutLookingUpPolicy() throws Exception {
        mockMvc.perform(request(body("calculator-demo", "user", "null", "42")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_NOT_OWNED"));
        mockMvc.perform(request(body("unknown-demo", "user", "null", "42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_OWNER_UNKNOWN"));

        verifyNoInteractions(policies, budgets);
    }

    @Test
    void rejectsDriftedOrUnavailablePolicy() throws Exception {
        publishedPolicy(BeneficiaryType.PF, PUBLISHED.plusMillis(1));
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE"));

        when(policies.getPublishedPolicy("payment-demo")).thenThrow(new IllegalStateException("Missing policy"));
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE"));
        verifyNoInteractions(budgets);
    }

    @Test
    void rejectsHouseholdGrantWithoutFamilyRatherThanFallingBackToUser() throws Exception {
        publishedPolicy(BeneficiaryType.NF, PUBLISHED);
        mockMvc.perform(request(body("payment-demo", "user", "null", "42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_INVALID_REQUEST"));
        verifyNoInteractions(budgets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "null", "42.9", "\"42\"", "9223372036854775808"})
    void rejectsInvalidGrantWithoutPolicyLookup(String grant) throws Exception {
        mockMvc.perform(request(body("payment-demo", "user", "null", grant)))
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
                new BarcodeRewardPolicy(new SnapshotId("payment-demo", revision), type, BigDecimal.TEN, null, null));
    }

    private static MockHttpServletRequestBuilder request(String body) {
        return post(ENDPOINT).header(WALLET_TOKEN_HEADER, TEST_TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String body(String initiativeId, String userId, String familyId, String grant) {
        return """
                {"initiativeId":"%s","userId":"%s","familyId":%s,"beneficiaryBudgetCents":%s}
                """.formatted(initiativeId, userId, familyId, grant);
    }
}
