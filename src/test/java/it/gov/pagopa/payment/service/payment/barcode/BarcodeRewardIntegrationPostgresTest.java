package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.common.web.exception.ErrorManager;
import it.gov.pagopa.common.web.exception.ServiceExceptionHandler;
import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.configuration.ServiceExceptionConfig;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.connector.event.trx.TransactionNotifierService;
import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.connector.rest.register.dto.ProductDTO;
import it.gov.pagopa.payment.connector.rest.reward.RewardCalculatorConnector;
import it.gov.pagopa.payment.connector.rest.wallet.WalletConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.controller.payment.BeneficiaryBudgetInitializationControllerImpl;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.DecryptCfDTO;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.InitiativeRewardType;
import it.gov.pagopa.payment.enums.PointOfSaleTypeEnum;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionRejectedException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.CountRange;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository.Allocation;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepositoryImpl;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.service.messagescheduler.AuthorizationTimeoutSchedulerServiceImpl;
import it.gov.pagopa.payment.service.payment.PaymentCheckService;
import it.gov.pagopa.payment.service.payment.TransactionServiceImpl;
import it.gov.pagopa.payment.service.payment.budget.BeneficiaryBudgetInitializationServiceImpl;
import it.gov.pagopa.payment.service.payment.barcode.expired.BarCodeAuthorizationExpiredServiceImpl;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationResolver;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationType;
import it.gov.pagopa.payment.service.payment.barcode.validation.NoOpBarCodeAdditionalPropertiesValidationStrategy;
import it.gov.pagopa.payment.service.payment.barcode.validation.ProductGtinBarCodeAdditionalPropertiesValidationStrategy;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.service.payment.common.CommonCancelServiceImpl;
import it.gov.pagopa.payment.service.payment.common.CommonPreAuthServiceImpl;
import it.gov.pagopa.payment.utils.AuditUtilities;
import it.gov.pagopa.payment.utils.TrxCodeGenUtil;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_CANNOT_GUARANTEE_REWARD;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = BarcodeRewardIntegrationPostgresTest.Config.class)
class BarcodeRewardIntegrationPostgresTest {
    private static final String SCHEMA = "\"idpay-pagamenti\".";
    private static final String ONBOARDED_USER = "onboarded-user";
    private static final long INITIAL_AMOUNT_CENTS = 100L;
    private static final String MEMBER = "paying-member";
    private static final String FAMILY = "family";
    private static final String MERCHANT = "merchant";
    private static final String POS = "pos";
    private static final String ACQUIRER = "acquirer";
    private static final String GTIN = "1234567890123";
    private static final Instant PUBLISHED_AT = Instant.parse("2026-11-30T09:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionRepository payments;
    @Autowired private BeneficiaryBudgetRepository budgets;
    @Autowired private BarcodeSpendAllocationRepository allocations;
    @Autowired private StandardBarcodeAuthorizationTransaction authorization;
    @Autowired private StandardBarcodeVoidTransaction barcodeVoid;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManager entityManager;

    private final BarcodeRewardPolicyRepository policies = mock(BarcodeRewardPolicyRepository.class);
    private final RewardRuleRepository rules = mock(RewardRuleRepository.class);
    private final RewardCalculatorConnector calculator = mock(RewardCalculatorConnector.class);
    private final WalletConnector wallet = mock(WalletConnector.class);
    private final MerchantConnector merchant = mock(MerchantConnector.class);
    private final AuditUtilities audit = mock(AuditUtilities.class);
    private final TransactionNotifierService notifier = mock(TransactionNotifierService.class);
    private final AuthorizationTimeoutSchedulerServiceImpl scheduler = mock(AuthorizationTimeoutSchedulerServiceImpl.class);
    private final TransactionMapper mapper = new TransactionMapper(5, 5, "", "");
    private MockMvc beneficiaryBudgetInitializer;
    private Commands owned;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM " + SCHEMA + "transaction_outbox");
        jdbc.update("DELETE FROM " + SCHEMA + "transaction");
        jdbc.update("DELETE FROM " + SCHEMA + "beneficiary_budget");
        var cutoverPolicy = new BarcodeBudgetPolicyService(policies, true);
        var initializer = new BeneficiaryBudgetInitializationServiceImpl(policies, budgets);
        var errorManager = new ErrorManager(null);
        beneficiaryBudgetInitializer = MockMvcBuilders.standaloneSetup(
                        new BeneficiaryBudgetInitializationControllerImpl(initializer))
                .setControllerAdvice(errorManager,
                        new ServiceExceptionHandler(errorManager, new ServiceExceptionConfig().serviceExceptionMapper()))
                .build();
        owned = commands(cutoverPolicy);
    }

    @ParameterizedTest
    @EnumSource(PolicyCase.class)
    void walletContractToPreCaptureVoid(PolicyCase scenario) throws Exception {
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        assertBudget(scenario, 0, 0, 0, 0);
        var barcode = issue(owned, scenario);
        assertEquals(scenario.initialVoucherCapCents(), barcode.getVoucherAmountCents());
        assertEquals(INITIAL_AMOUNT_CENTS, barcode.getResidualBudgetCents());
        var preview = owned.auth.previewPayment(scenario.id(), barcode.getTrxCode(), scenario.product(), 200L);
        assertEquals(SyncTrxStatus.REWARDED, preview.getStatus());
        assertEquals(scenario.reward, preview.getRewardCents());
        if (scenario == PolicyCase.PRODUCT_CAP) {
            assertEquals(Map.of("productGtin", GTIN, "productType", "TV", "productName", "Screen"),
                    preview.getAdditionalProperties());
        }
        assertBudget(scenario, 0, 0, 0, 0);
        assertTrue(allocation(barcode).isEmpty());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(barcode));

        var result = authorize(owned, scenario, barcode);
        assertEquals(SyncTrxStatus.AUTHORIZED, result.getStatus());
        assertEquals(scenario.reward, result.getRewardCents());
        assertEquals(INITIAL_AMOUNT_CENTS - scenario.reward, result.getResidualBudgetCents());
        assertEquals(preview.getAdditionalProperties(), result.getAdditionalProperties());
        assertBudget(scenario, scenario.reward, 1, 1, 200);
        assertEquals(new Allocation(scenario.key(), scenario.reward, 1, 200), allocation(barcode).orElseThrow());
        initializeBudget(scenario).andExpect(status().isNoContent());
        assertBudget(scenario, scenario.reward, 1, 1, 200);
        assertPayload(scenario, barcode, "AUTHORIZED", 1, 1, scenario.reward, scenario.reward, 1, 200, false);

        if (scenario == PolicyCase.COUNT_LIMIT) {
            var second = issue(owned, scenario);
            assertEquals(INITIAL_AMOUNT_CENTS - scenario.reward, second.getVoucherAmountCents());
            assertThrows(TransactionRejectedException.class, () -> authorize(owned, scenario, second));
            assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(second));
            assertEquals("TRX_RULE_TRXCOUNT_FAIL", jdbc.queryForObject("SELECT payload->'rejectionReasons'->>0 FROM "
                    + SCHEMA + "transaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_REJECTED'",
                    String.class, second.getId()));
            assertTrue(allocation(second).isEmpty());
            assertBudget(scenario, scenario.reward, 1, 1, 200);
        }

        owned.cancel.cancelTransaction(scenario.id(), barcode.getId(), MERCHANT, ACQUIRER, POS);
        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 0, 0, 2, 0);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"), eventTypes(barcode));
        assertPayload(scenario, barcode, "CANCELLED", 2, 2, -scenario.reward, 0, 0, 0, true);
        if (scenario == PolicyCase.COUNT_LIMIT) {
            var next = issue(owned, scenario);
            assertEquals(INITIAL_AMOUNT_CENTS, next.getVoucherAmountCents());
            assertEquals(SyncTrxStatus.AUTHORIZED, authorize(owned, scenario, next).getStatus());
            assertBudget(scenario, scenario.reward, 1, 3, 200);
        }
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void captureKeepsTheOriginalAllocationAndExposesTheReservedAmountMismatch() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        authorize(owned, scenario, barcode);
        var allocation = allocation(barcode).orElseThrow();

        var captured = new BarCodeCaptureServiceImpl(payments, mapper, audit, merchant)
                .capturePayment(scenario.id(), barcode.getTrxCode(), MERCHANT, POS, ACQUIRER);

        assertEquals(SyncTrxStatus.CAPTURED, captured.getStatus());
        assertEquals(allocation, allocation(barcode).orElseThrow());
        assertBudget(scenario, 70, 1, 1, 200);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CAPTURED"), eventTypes(barcode));
        assertPayload(scenario, barcode, "CAPTURED", 2, 1, 70, 70, 1, 200, false);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void ownedPathsFailClosedForUninitializedBudgetOrMissingPolicy() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () -> issue(owned, scenario));
        assertEquals(0L, payments.count());
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);

        jdbc.update("DELETE FROM " + SCHEMA + "beneficiary_budget");
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () -> preview(scenario, barcode));
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () -> authorize(owned, scenario, barcode));

        when(policies.getPublishedPolicy(scenario.id())).thenThrow(new IllegalStateException("No published rule"));
        initializeBudget(scenario).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE"));
        assertPolicyUnavailable(() -> issue(owned, scenario));
        assertPolicyUnavailable(() -> preview(scenario, barcode));
        assertPolicyUnavailable(() -> authorize(owned, scenario, barcode));
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(barcode));
        assertEquals(SyncTrxStatus.CREATED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertTrue(allocation(barcode).isEmpty());
        assertTrue(budgets.findByKey(scenario.key()).isEmpty());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void extendedPreviewAndVoidShareTheStandardBeneficiaryBudget(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = scenario.type == NF ? ONBOARDED_USER : scenario.user();
        when(wallet.getWallet(scenario.id(), extendedUser)).thenReturn(
                WalletDTO.builder().familyId(scenario.family()).amountCents(0L).build());
        var extended = issueExtended(owned, scenario, extendedUser, 50L);
        var before = payments.findById(extended.getId()).orElseThrow();
        assertTrue(before.getExtendedAuthorization());
        assertEquals(50L, extended.getVoucherAmountCents());
        assertEquals(Duration.between(before.getTrxDate(), before.getTrxEndDate()).getSeconds(),
                extended.getTrxExpirationSeconds());
        assertTrue(budgets.findByKey(scenario.key()).isEmpty());
        initializeBudget(scenario).andExpect(status().isNoContent());
        var standard = issue(owned, scenario);
        assertEquals(50L, owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L).getRewardCents());
        assertBudget(scenario, 0, 0, 0, 0);
        var afterPreview = payments.findById(extended.getId()).orElseThrow();
        assertEquals(SyncTrxStatus.CREATED, afterPreview.getStatus());
        assertNull(afterPreview.getAmountCents());
        assertTrue(allocation(extended).isEmpty());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));

        assertEquals(scenario.reward, authorize(owned, scenario, standard).getRewardCents());
        if (scenario == PolicyCase.HOUSEHOLD_FLAT) {
            // Both household members resolve to the same budget; after spending it, void standard to free it.
            assertEquals(SyncTrxStatus.REJECTED,
                    owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L).getStatus());
            cancel(owned, scenario, standard);
        }
        long standardSpend = scenario == PolicyCase.HOUSEHOLD_FLAT ? 0 : scenario.reward;
        long extendedSpend = Math.min(50, 100 - standardSpend);
        long version = scenario == PolicyCase.HOUSEHOLD_FLAT ? 3 : 2;
        assertEquals(extendedSpend, authorize(owned, scenario, extended).getRewardCents());
        assertEquals(new Allocation(scenario.key(), extendedSpend, 1, 200), allocation(extended).orElseThrow());
        assertThrows(TransactionAlreadyAuthorizedException.class, () -> authorize(owned, scenario, extended));
        assertBudget(scenario, standardSpend + extendedSpend, standardSpend == 0 ? 1 : 2, version,
                standardSpend == 0 ? 200 : 400);

        // The persisted allocation, not the flag or current Wallet membership, decides how this row is voided.
        var changedFamily = new BeneficiaryBudgetKey(scenario.id(), NF, "changed-family");
        if (scenario.type == NF) {
            budgets.initialize(changedFamily, 100);
            jdbc.update("UPDATE " + SCHEMA + "transaction SET \"familyId\" = ? WHERE id = ?",
                    changedFamily.beneficiaryId(), extended.getId());
        }
        var disabled = new BarcodeBudgetPolicyService(policies, false);
        var disabledVoid = new StandardBarcodeVoidTransaction(authorization, allocations, budgets, disabled, entityManager);
        var rollback = new IllegalStateException("rollback after reset");
        var tx = new TransactionTemplate(transactionManager);
        assertSame(rollback, assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(ignored -> {
            cancel(commands(disabled, disabledVoid), scenario, extended);
            entityManager.flush();
            assertNotEquals(extended.getId(), activeBarcode(scenario, extended).getId());
            throw rollback;
        })));
        assertEquals(extended.getId(), activeBarcode(scenario, extended).getId());
        assertBudget(scenario, standardSpend + extendedSpend, standardSpend == 0 ? 1 : 2, version,
                standardSpend == 0 ? 200 : 400);

        var disabledCommands = commands(disabled, disabledVoid);
        assertThrows(TransactionAlreadyAuthorizedException.class, () -> authorize(disabledCommands, scenario, extended));
        assertEquals(0L, disabledCommands.auth.previewPayment(
                scenario.id(), extended.getTrxCode(), Map.of(), 200L).getRewardCents());
        tx.executeWithoutResult(ignored -> cancel(disabledCommands, scenario, extended));
        tx.executeWithoutResult(ignored -> cancel(disabledCommands, scenario, extended));

        assertBudget(scenario, standardSpend, standardSpend == 0 ? 0 : 1, version + 1, standardSpend == 0 ? 0 : 200);
        if (scenario.type == NF) {
            assertEquals(new BeneficiaryBudget(changedFamily, 100, 0, 0, 0, 0),
                    budgets.findByKey(changedFamily).orElseThrow());
        }
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"), eventTypes(extended));
        var replacement = activeBarcode(scenario, extended);
        assertNotEquals(extended.getId(), replacement.getId());
        assertEquals(SyncTrxStatus.CREATED, replacement.getStatus());
        assertEquals(before.getUserId(), replacement.getUserId());
        assertEquals(before.getTrxDate(), replacement.getTrxDate());
        assertEquals(before.getTrxEndDate(), replacement.getTrxEndDate());
        assertEquals(before.getVoucherAmountCents(), replacement.getVoucherAmountCents());
        assertTrue(replacement.getExtendedAuthorization());
        assertEquals(3, payments.count()); // Exactly one replacement, even on a repeat void.
        assertEquals(extendedSpend, authorize(owned, scenario, extended).getRewardCents());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void caplessExtendedAuthorizationUsesRemainingBudgetAfterWaitingForStandardSpend() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var extended = issueExtended(owned, scenario, scenario.user(), null);
        var standard = issue(owned, scenario);
        assertEquals(100L, owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L).getRewardCents());
        assertBudget(scenario, 0, 0, 0, 0);
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        var backend = new CompletableFuture<Integer>();
        var tx = new TransactionTemplate(transactionManager);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = tx.execute(ignored -> {
                assertEquals(70L, authorize(owned, scenario, standard).getRewardCents());
                var contender = executor.submit(() -> tx.execute(other -> {
                    jdbc.execute("SET LOCAL lock_timeout = '15s'");
                    backend.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return authorize(owned, scenario, extended);
                }));
                assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
                    int pid = backend.get(5, TimeUnit.SECONDS);
                    while (!Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid))) {
                        Thread.sleep(20);
                    }
                });
                return contender;
            });
            assertEquals(30L, waiting.get(5, TimeUnit.SECONDS).getRewardCents());
        }
        assertBudget(scenario, 100, 2, 2, 400);
        assertEquals(new Allocation(scenario.key(), 30, 1, 200), allocation(extended).orElseThrow());
        assertNull(payments.findById(extended.getId()).orElseThrow().getVoucherAmountCents());
        cancel(owned, scenario, extended);
        assertNull(activeBarcode(scenario, extended).getVoucherAmountCents());
        assertBudget(scenario, 70, 1, 3, 200);
        assertEquals(30L, owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L).getRewardCents());
        assertBudget(scenario, 70, 1, 3, 200);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void enabledExtendedWithoutCurrentPolicyCannotPreviewOrAuthorize() {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        var extended = issueExtended(owned, scenario, scenario.user(), 70L);
        when(policies.getPublishedPolicy(scenario.id())).thenThrow(new IllegalStateException("No published rule"));
        assertCode("PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE", () ->
                owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L));
        assertCode("PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE", () -> authorize(owned, scenario, extended));
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void extendedAuthorizationRejectsAStoredExpectationChangedByStandardSpend() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var extended = issueExtended(owned, scenario, scenario.user(), 50L);
        jdbc.update("UPDATE " + SCHEMA
                + "transaction SET status = 'IDENTIFIED', \"rewardCents\" = 50, \"counterVersion\" = 1 WHERE id = ?",
                extended.getId());
        assertEquals(70L, authorize(owned, scenario, issue(owned, scenario)).getRewardCents());

        assertEquals(SyncTrxStatus.REJECTED, authorize(owned, scenario, extended).getStatus());
        assertEquals(List.of(PAYMENT_CANNOT_GUARANTEE_REWARD),
                payments.findById(extended.getId()).orElseThrow().getRejectionReasons());
        assertTrue(allocation(extended).isEmpty());
        assertBudget(scenario, 70, 1, 1, 200);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void explicitlyZeroExtendedCapDoesNotAuthorizeOrWrite() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        var extended = issueExtended(owned, scenario, scenario.user(), 0L);
        assertEquals(0L, extended.getVoucherAmountCents());
        initializeBudget(scenario).andExpect(status().isNoContent());
        assertEquals(AMOUNT_NOT_VALID, assertThrows(TransactionInvalidException.class,
                () -> owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L)).getCode());
        assertEquals(AMOUNT_NOT_VALID, assertThrows(TransactionInvalidException.class,
                () -> authorize(owned, scenario, extended)).getCode());
        assertBudget(scenario, 0, 0, 0, 0);
        assertTrue(allocation(extended).isEmpty());
        assertEquals(0L, payments.findById(extended.getId()).orElseThrow().getVoucherAmountCents());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void caplessExtendedSpendOnExhaustedBudgetDoesNotAllocate() throws Exception {
        var scenario = PolicyCase.HOUSEHOLD_FLAT;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var extended = issueExtended(owned, scenario, scenario.user(), null);
        assertEquals(100L, authorize(owned, scenario, issue(owned, scenario)).getRewardCents());

        var preview = owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L);
        assertEquals(SyncTrxStatus.REJECTED, preview.getStatus());
        assertEquals(0L, preview.getRewardCents());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        assertThrows(BudgetExhaustedException.class, () -> authorize(owned, scenario, extended));
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(extended));
        assertBudget(scenario, 100, 1, 1, 200);
        assertTrue(allocation(extended).isEmpty());
        assertNull(payments.findById(extended.getId()).orElseThrow().getVoucherAmountCents());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void legacySpendStillUsesCalculator(boolean extended) {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        var config = new BarcodeBudgetPolicyService(policies, false);
        var legacy = commands(config);
        var barcode = extended ? issueExtended(legacy, scenario, scenario.user(), 0L) : issue(legacy, scenario);
        when(calculator.previewTransaction(any())).thenAnswer(call -> calculatorReward(scenario));
        when(calculator.authorizePayment(any())).thenAnswer(call -> calculatorReward(scenario));

        assertEquals(33L, legacy.auth.previewPayment(scenario.id(), barcode.getTrxCode(), Map.of(), 200L).getRewardCents());
        assertEquals(SyncTrxStatus.AUTHORIZED, authorize(legacy, scenario, barcode).getStatus());
        verify(calculator, times(2)).previewTransaction(argThat(trx -> extended == trx.getExtendedAuthorization()));
        verify(calculator).authorizePayment(argThat(trx -> extended == trx.getExtendedAuthorization()));
        verifyNoInteractions(policies);
        assertTrue(budgets.findByKey(scenario.key()).isEmpty());
        assertTrue(allocation(barcode).isEmpty());
        assertTrue(eventTypes(barcode).contains("TRANSACTION_AUTHORIZATION_REQUESTED"));
        assertEquals(SyncTrxStatus.AUTHORIZED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        if (extended) {
            assertCode("PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING", () -> cancel(owned, scenario, barcode));
            var legacyVoid = new StandardBarcodeVoidTransaction(authorization, allocations, budgets, config, entityManager);
            when(calculator.cancelTransaction(any())).thenReturn(calculatorReward(scenario));
            when(notifier.notify(any(), anyString())).thenReturn(true);
            new TransactionTemplate(transactionManager).executeWithoutResult(ignored ->
                    cancel(commands(config, legacyVoid), scenario, barcode));
            verify(calculator).cancelTransaction(argThat(trx -> trx.getId().equals(barcode.getId())));
            assertNotEquals(barcode.getId(), activeBarcode(scenario, barcode).getId());
            assertTrue(allocation(barcode).isEmpty());
        }
    }

    private Transaction activeBarcode(PolicyCase scenario, TransactionBarCodeResponse barcode) {
        return payments.findByTrxCodeAndInitiativeIdAndStatusNot(barcode.getTrxCode(), scenario.id(), SyncTrxStatus.CANCELLED)
                .orElseThrow();
    }

    private void cancel(Commands commands, PolicyCase scenario, TransactionBarCodeResponse barcode) {
        commands.cancel.cancelTransaction(scenario.id(), barcode.getId(), MERCHANT, ACQUIRER, POS);
    }

    private Commands commands(BarcodeBudgetPolicyService policyService) {
        return commands(policyService, barcodeVoid);
    }

    private Commands commands(BarcodeBudgetPolicyService policyService, StandardBarcodeVoidTransaction voidTransaction) {
        var preAuth = new CommonPreAuthServiceImpl(5, payments, calculator, audit, wallet);
        var common = new CommonAuthServiceImpl(payments, calculator, audit, wallet, preAuth, scheduler) {};
        var inputs = new StandardBarcodeBudgetService(policyService, budgets, common);
        var transactionService = new TransactionServiceImpl(payments, null, new TrxCodeGenUtil(8), null, notifier, null, null);
        var creation = new BarCodeCreationServiceImpl(rules, audit, mapper, wallet, transactionService, inputs, 5, 14400);
        var decrypt = mock(DecryptRestConnector.class);
        when(decrypt.getPiiByToken(anyString())).thenReturn(new DecryptCfDTO("test-pii"));
        var products = mock(PaymentCheckService.class);
        when(products.validateProduct(GTIN, PolicyCase.PRODUCT_CAP.id())).thenReturn(
                ProductDTO.builder().gtinCode(GTIN).categoryCode("TV").productName("Screen").build());
        var validationConfig = new BarCodeAdditionalPropertiesValidationProperties();
        validationConfig.setInitiatives(Map.of(PolicyCase.PRODUCT_CAP.id(), BarCodeAdditionalPropertiesValidationType.PRODUCT_GTIN));
        var validation = new BarCodeAdditionalPropertiesValidationResolver(List.of(
                new NoOpBarCodeAdditionalPropertiesValidationStrategy(), new ProductGtinBarCodeAdditionalPropertiesValidationStrategy(products)),
                validationConfig);
        var scan = new BarCodeAuthorizationExpiredServiceImpl(payments, 5, calculator, audit);
        return new Commands(creation, new BarCodeAuthPaymentServiceImpl(scan, merchant, payments, common,
                decrypt, validation, inputs, authorization, audit),
                new CommonCancelServiceImpl(payments, calculator, notifier, null, audit, creation, merchant, voidTransaction));
    }

    private void publish(PolicyCase scenario) {
        var today = LocalDate.now(ZoneId.of("Europe/Rome"));
        var rule = RewardRule.builder().id(scenario.id()).initiativeConfig(InitiativeConfig.builder()
                .initiativeName("Fixture").initiativeRewardType(InitiativeRewardType.DISCOUNT)
                .startDate(today.minusDays(1)).endDate(today.plusDays(1)).dynamicVoucherEnabled(true).build()).build();
        when(rules.findById(scenario.id())).thenReturn(Optional.of(rule));
        when(rules.findPublishedRule(scenario.id(), PUBLISHED_AT)).thenReturn(Optional.of(rule));
        when(policies.getPublishedPolicy(scenario.id())).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(scenario.id(), PUBLISHED_AT), scenario.type,
                BigDecimal.valueOf(scenario == PolicyCase.COUNT_LIMIT ? 25 : 50),
                scenario == PolicyCase.PRODUCT_CAP ? Map.of("TV", 30L, "OTHER", 70L) : null,
                scenario == PolicyCase.COUNT_LIMIT ? new CountRange(null, false, 1L, true) : null, "org"));
        when(wallet.getWallet(scenario.id(), scenario.user())).thenReturn(
                WalletDTO.builder().familyId(scenario.family()).amountCents(900L).initialAmountCents(900L).build());
        when(merchant.getPointOfSale(MERCHANT, POS, scenario.id())).thenReturn(
                PointOfSaleDTO.builder().type(PointOfSaleTypeEnum.PHYSICAL).businessName("Store").build());
    }

    private ResultActions initializeBudget(PolicyCase scenario) throws Exception {
        String family = scenario.family() == null ? "null" : "\"%s\"".formatted(scenario.family());
        return beneficiaryBudgetInitializer.perform(post("/idpay/internal/payment/beneficiary-budgets")
                .contentType(APPLICATION_JSON).content("""
                        {"initiativeId":"%s","userId":"%s","familyId":%s,"beneficiaryBudgetCents":%d}
                        """.formatted(scenario.id(), ONBOARDED_USER, family, INITIAL_AMOUNT_CENTS)));
    }

    private TransactionBarCodeResponse issue(Commands commands, PolicyCase scenario) {
        return commands.creation.createTransaction(new TransactionBarCodeCreationRequest(scenario.id(),
                scenario.selectedCapCents), TRX_CHANNEL_BARCODE, scenario.user());
    }

    private TransactionBarCodeResponse issueExtended(Commands commands, PolicyCase scenario, String user, Long cap) {
        return commands.creation.createExtendedTransaction(new TransactionBarCodeCreationRequest(scenario.id(), cap),
                TRX_CHANNEL_BARCODE, user);
    }

    private void preview(PolicyCase scenario, TransactionBarCodeResponse barcode) {
        owned.auth.previewPayment(scenario.id(), barcode.getTrxCode(), scenario.product(), 200L);
    }

    private AuthPaymentDTO authorize(Commands commands, PolicyCase scenario, TransactionBarCodeResponse barcode) {
        return commands.auth.authPayment(scenario.id(), barcode.getTrxCode(), AuthBarCodePaymentDTO.builder()
                .amountCents(200L).additionalProperties(scenario.product()).build(), MERCHANT, POS, ACQUIRER);
    }

    private static AuthPaymentDTO calculatorReward(PolicyCase scenario) {
        var counters = RewardCounters.builder().version(1L).initiativeBudgetCents(900L)
                .totalRewardCents(33L).trxNumber(1L).totalAmountCents(200L).build();
        var reward = new Reward(scenario.id(), "org", 33L);
        reward.setCounters(counters);
        return AuthPaymentDTO.builder().initiativeId(scenario.id()).status(SyncTrxStatus.REWARDED).rewardCents(33L)
                .rejectionReasons(List.of()).counters(counters).rewards(Map.of(scenario.id(), reward)).build();
    }

    private void assertBudget(PolicyCase scenario, long spent, long count, long version, long totalAmount) {
        assertEquals(new BeneficiaryBudget(scenario.key(), INITIAL_AMOUNT_CENTS, spent, count, version, totalAmount),
                budgets.findByKey(scenario.key()).orElseThrow());
    }

    private List<String> eventTypes(TransactionBarCodeResponse barcode) {
        return jdbc.queryForList("SELECT event_type FROM " + SCHEMA
                + "transaction_outbox WHERE transaction_id = ? ORDER BY transaction_revision", String.class, barcode.getId());
    }

    private Optional<Allocation> allocation(TransactionBarCodeResponse barcode) {
        return new TransactionTemplate(transactionManager).execute(tx -> allocations.findByTransactionId(barcode.getId()));
    }

    private void assertPayload(PolicyCase scenario, TransactionBarCodeResponse barcode, String status,
                               long trxRevision, long counterVersion, long reward, long total, long count,
                               long totalAmount, boolean refund) {
        String eventType = "TRANSACTION_" + status;
        JsonNode payload = jdbc.queryForObject("""
                SELECT id, user_id, transaction_revision, schema_version, occurred_at, payload::text
                  FROM %stransaction_outbox WHERE transaction_id = ? AND event_type = ?
                """.formatted(SCHEMA), (rs, row) -> {
            var value = JSON.readTree(rs.getString("payload"));
            assertEquals(scenario.user(), rs.getString("user_id"));
            assertEquals(trxRevision, rs.getLong("transaction_revision"));
            assertEquals(1, rs.getInt("schema_version"));
            assertEquals(JSON.getNodeFactory().stringNode(rs.getString("id")), value.required("eventId"));
            assertEquals(rs.getTimestamp("occurred_at").toInstant(), Instant.parse(value.required("occurredAt").asString()));
            return value;
        }, barcode.getId(), eventType);
        assertEquals(eventType, payload.required("eventType").asString());
        assertEquals(status, payload.required("status").asString());
        assertEquals(JSON.getNodeFactory().numberNode(1), payload.required("schemaVersion"));
        assertEquals(trxRevision, payload.required("transactionRevision").asLong());
        assertEquals(counterVersion, payload.required("counterVersion").asLong());
        assertEquals(barcode.getId(), payload.required("id").asString());
        assertEquals(barcode.getTrxCode(), payload.required("trxCode").asString());
        assertEquals(scenario.user(), payload.required("userId").asString());
        assertEquals(scenario.id(), payload.required("initiativeId").asString());
        assertEquals(scenario.family(), payload.path("familyId").asString(null));
        assertEquals(scenario.initialVoucherCapCents(), payload.required("voucherAmountCents").asLong());
        assertEquals(200, payload.required("amountCents").asLong());
        assertEquals(reward, payload.required("rewardCents").asLong());
        assertEquals(TRX_CHANNEL_BARCODE, payload.required("channel").asString());
        assertFalse(payload.required("extendedAuthorization").asBoolean());
        if (scenario == PolicyCase.PRODUCT_CAP) {
            assertEquals("TV", payload.required("additionalProperties").required("productType").asString());
        }
        var nestedReward = payload.required("rewards").required(scenario.id());
        assertEquals(reward, nestedReward.required("accruedRewardCents").asLong());
        assertEquals(refund, nestedReward.required("refund").asBoolean());
        var counters = nestedReward.required("counters");
        assertEquals(counterVersion, counters.required("version").asLong());
        assertEquals(INITIAL_AMOUNT_CENTS, counters.required("initiativeBudgetCents").asLong());
        assertEquals(total, counters.required("totalRewardCents").asLong());
        assertEquals(count, counters.required("trxNumber").asLong());
        assertEquals(totalAmount, counters.required("totalAmountCents").asLong());
    }

    private static void assertCode(String code, Executable command) {
        assertEquals(code, assertThrows(ClientExceptionWithBody.class, command).getCode());
    }

    private static void assertPolicyUnavailable(Executable command) {
        var exception = assertThrows(BeneficiaryBudgetPolicyUnavailableException.class, command);
        assertEquals("PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE", exception.getCode());
    }

    private record Commands(BarCodeCreationServiceImpl creation, BarCodeAuthPaymentServiceImpl auth,
                            CommonCancelServiceImpl cancel) {}

    private enum PolicyCase {
        INDIVIDUAL_CAP(PF, 70L, 70),
        HOUSEHOLD_FLAT(NF, null, 100),
        PRODUCT_CAP(NF, null, 30),
        COUNT_LIMIT(NF, null, 50);

        final BeneficiaryType type;
        final Long selectedCapCents;
        final long reward;

        PolicyCase(BeneficiaryType type, Long selectedCapCents, long reward) {
            this.type = type;
            this.selectedCapCents = selectedCapCents;
            this.reward = reward;
        }

        String id() { return name(); }
        long initialVoucherCapCents() { return selectedCapCents == null ? INITIAL_AMOUNT_CENTS : selectedCapCents; }
        String user() { return type == NF ? MEMBER : ONBOARDED_USER; }
        String family() { return type == NF ? FAMILY : null; }
        BeneficiaryBudgetKey key() {
            return new BeneficiaryBudgetKey(id(), type, type == NF ? FAMILY : ONBOARDED_USER);
        }
        Map<String, String> product() { return this == PRODUCT_CAP ? Map.of("productGtin", GTIN) : Map.of(); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = TransactionRepository.class)
    @Import({BeneficiaryBudgetRepositoryImpl.class, BarcodeSpendAllocationRepository.class,
            StandardBarcodeAuthorizationTransaction.class, StandardBarcodeVoidTransaction.class})
    static class Config extends StandardBarcodeAuthorizationPostgresTest.Config {
        @Bean
        @Override
        BarcodeBudgetPolicyService policyService() {
            return new BarcodeBudgetPolicyService(mock(BarcodeRewardPolicyRepository.class), true);
        }

        @Bean
        @Override
        DataSource dataSource() {
            return migratedDataSource(POSTGRES);
        }
    }
}
