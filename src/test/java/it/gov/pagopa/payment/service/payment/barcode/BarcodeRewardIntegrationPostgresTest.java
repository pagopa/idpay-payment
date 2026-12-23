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
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionRejectedException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.TRX_DELETE_NOT_ALLOWED;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;
import static org.awaitility.Awaitility.await;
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
    @Autowired @Qualifier("transactionRepository") private TransactionRepository payments;
    @Autowired private BarCodeCreationServiceImpl cancellationBarcodeCreation;
    @Autowired private BeneficiaryBudgetRepository budgets;
    @Autowired private BarcodeSpendAllocationRepository allocations;
    @Autowired private BarcodeAuthorizationTransaction authorization;
    @Autowired private BarcodeCancellationTransaction barcodeCancellation;
    @Autowired private BarcodeCaptureTransaction barcodeCapture;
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
        reset(cancellationBarcodeCreation);
        when(cancellationBarcodeCreation.recreateExtendedTransactionPostDelete(any())).thenAnswer(invocation -> {
            Transaction original = invocation.getArgument(0);
            return mapper.transactionBarCodeCreationRequestToTransaction(
                    new TransactionBarCodeCreationRequest(original.getInitiativeId(), original.getVoucherAmountCents()),
                    original.getChannel(), original.getUserId(), original.getInitiativeName(), Map.of(), true,
                    original.getTrxEndDate());
        });
        var budgetPolicy = new BarcodeBudgetPolicyService(policies);
        var initializer = new BeneficiaryBudgetInitializationServiceImpl(policies, budgets);
        var errorManager = new ErrorManager(null);
        beneficiaryBudgetInitializer = MockMvcBuilders.standaloneSetup(
                        new BeneficiaryBudgetInitializationControllerImpl(initializer))
                .setControllerAdvice(errorManager,
                        new ServiceExceptionHandler(errorManager, new ServiceExceptionConfig().serviceExceptionMapper()))
                .build();
        owned = commands(budgetPolicy);
    }

    @ParameterizedTest
    @EnumSource(PolicyCase.class)
    void issuanceAndPreviewDoNotSpendTheBeneficiaryBudget(PolicyCase scenario) throws Exception {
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
    }

    @ParameterizedTest
    @EnumSource(PolicyCase.class)
    void authorizationReservesBudgetAndInitializationIsIdempotent(PolicyCase scenario) throws Exception {
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        var preview = owned.auth.previewPayment(scenario.id(), barcode.getTrxCode(), scenario.product(), 200L);

        var result = authorize(owned, scenario, barcode);
        assertEquals(SyncTrxStatus.AUTHORIZED, result.getStatus());
        assertEquals(scenario.reward, result.getRewardCents());
        assertEquals(INITIAL_AMOUNT_CENTS - scenario.reward, result.getResidualBudgetCents());
        assertEquals(preview.getAdditionalProperties(), result.getAdditionalProperties());
        assertBudget(scenario, scenario.reward, 1, 1, 200);
        assertEquals(new Allocation(scenario.key(), scenario.reward, 200), allocation(barcode).orElseThrow());
        initializeBudget(scenario).andExpect(status().isNoContent());
        assertBudget(scenario, scenario.reward, 1, 1, 200);
        assertPayload(scenario, barcode, "AUTHORIZED", 1, 1, scenario.reward, scenario.reward, 1, 200, false);
    }

    @ParameterizedTest
    @EnumSource(PolicyCase.class)
    void cancellationReversesAnAuthorizedBarcode(PolicyCase scenario) throws Exception {
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        preview(scenario, barcode);
        authorize(owned, scenario, barcode);
        owned.cancel.cancelTransaction(scenario.id(), barcode.getId(), MERCHANT, ACQUIRER, POS);
        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 0, 0, 2, 0);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"), eventTypes(barcode));
        assertPayload(scenario, barcode, "CANCELLED", 2, 2, -scenario.reward, 0, 0, 0, true);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void countLimitRejectionCanRecoverAfterCancellation() throws Exception {
        var scenario = PolicyCase.COUNT_LIMIT;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        preview(scenario, barcode);
        authorize(owned, scenario, barcode);

        var second = issue(owned, scenario);
        assertEquals(INITIAL_AMOUNT_CENTS - scenario.reward, second.getVoucherAmountCents());
        assertThrows(TransactionRejectedException.class, () -> authorize(owned, scenario, second));
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(second));
        assertEquals("TRX_RULE_TRXCOUNT_FAIL", jdbc.queryForObject("SELECT payload->'rejectionReasons'->>0 FROM "
                + SCHEMA + "transaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_REJECTED'",
                String.class, second.getId()));
        assertTrue(allocation(second).isEmpty());
        assertBudget(scenario, scenario.reward, 1, 1, 200);

        owned.cancel.cancelTransaction(scenario.id(), barcode.getId(), MERCHANT, ACQUIRER, POS);
        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 0, 0, 2, 0);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"), eventTypes(barcode));
        assertPayload(scenario, barcode, "CANCELLED", 2, 2, -scenario.reward, 0, 0, 0, true);
        var next = issue(owned, scenario);
        assertEquals(INITIAL_AMOUNT_CENTS, next.getVoucherAmountCents());
        assertEquals(SyncTrxStatus.AUTHORIZED, authorize(owned, scenario, next).getStatus());
        assertBudget(scenario, scenario.reward, 1, 3, 200);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void captureKeepsTheRemainingBalanceWhenPurchasesAreUnlimited() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        authorize(owned, scenario, barcode);
        var allocation = allocation(barcode).orElseThrow();
        var extended = issueExtended(owned, scenario, scenario.user(), null);

        var captured = capture(scenario, barcode);

        assertEquals(SyncTrxStatus.CAPTURED, captured.getStatus());
        assertEquals(allocation, allocation(barcode).orElseThrow());
        assertBudget(scenario, 70, 1, 2, 200, 70, 0);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CAPTURED"), eventTypes(barcode));
        assertPayload(scenario, barcode, "CAPTURED", 2, 2, 70, 70, 1, 200, false);
        assertBalancePayload(scenario, barcode, 30, 70, 0);
        assertTrue(payments.existsById(extended.getId()));
        assertEquals(30, issue(owned, scenario, null).getVoucherAmountCents());

        assertThrows(OperationNotAllowedException.class, () -> capture(scenario, barcode));
        assertBudget(scenario, 70, 1, 2, 200, 70, 0);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void singleUseCaptureReleasesTheRemainingBalanceAndDeletesOnlyUnusedVouchersOfTheOtherType() throws Exception {
        var scenario = PolicyCase.COUNT_LIMIT;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        var sameType = issue(owned, scenario);
        var otherType = issueExtended(owned, scenario, scenario.user(), null);
        var otherUser = issueExtended(owned, scenario, ONBOARDED_USER, 50L);
        authorize(owned, scenario, barcode);

        capture(scenario, barcode);

        assertBudget(scenario, 50, 1, 2, 200, 50, 50);
        assertPayload(scenario, barcode, "CAPTURED", 2, 2, 50, 50, 1, 200, false);
        assertBalancePayload(scenario, barcode, 0, 50, 50);
        assertFalse(payments.existsById(otherType.getId()));
        assertTrue(payments.existsById(sameType.getId()));
        assertTrue(payments.existsById(otherUser.getId()));
        assertThrows(BudgetExhaustedException.class, () -> issue(owned, scenario));
        assertThrows(BudgetExhaustedException.class, () -> authorize(owned, scenario, sameType));
    }

    @Test
    void limitedPurchasesReleaseTheBalanceOnlyWhenTheLastOneIsCaptured() throws Exception {
        var scenario = PolicyCase.COUNT_LIMIT;
        publish(scenario);
        limitPurchases(scenario, 2);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var first = issue(owned, scenario, 20L);
        var second = issue(owned, scenario, 20L);
        authorize(owned, scenario, first);
        authorize(owned, scenario, second);

        capture(scenario, first);
        assertBudget(scenario, 40, 2, 3, 400, 20, 0);
        assertBalancePayload(scenario, first, 60, 20, 0);

        capture(scenario, second);
        assertBudget(scenario, 40, 2, 4, 400, 40, 60);
        assertBalancePayload(scenario, second, 0, 40, 60);
    }

    @Test
    void cancellingThePendingPurchaseKeepsTheBudgetOpenAfterACapture() throws Exception {
        var scenario = PolicyCase.COUNT_LIMIT;
        publish(scenario);
        limitPurchases(scenario, 2);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var first = issue(owned, scenario, 20L);
        var second = issue(owned, scenario, 20L);
        authorize(owned, scenario, first);
        authorize(owned, scenario, second);
        capture(scenario, first);

        cancel(owned, scenario, second);
        // The CDC connector forwards only barcode cancellations by matching this payload text.
        assertTrue(jdbc.queryForObject("SELECT payload::text FROM " + SCHEMA
                + "transaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_CANCELLED'",
                String.class, second.getId()).contains("\"channel\": \"BARCODE\""));

        assertBudget(scenario, 20, 1, 4, 200, 20, 0);
        var next = issue(owned, scenario);
        assertEquals(80, next.getVoucherAmountCents());
        assertEquals(SyncTrxStatus.AUTHORIZED, authorize(owned, scenario, next).getStatus());
    }

    @Test
    void captureFailsClosedWithoutPolicyOrAllocation() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        authorize(owned, scenario, barcode);

        when(policies.getPublishedPolicy(scenario.id())).thenThrow(new IllegalStateException("No published rule"));
        assertPolicyUnavailable(() -> capture(scenario, barcode));
        reset(policies);
        publish(scenario);
        jdbc.update("DELETE FROM " + SCHEMA + "barcode_spend_allocation");
        assertCode("PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING", () -> capture(scenario, barcode));

        assertEquals(SyncTrxStatus.AUTHORIZED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 70, 1, 1, 200);
    }

    @Test
    void captureWaitingForAConcurrentCancellationIsRejected() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        authorize(owned, scenario, barcode);

        assertRejectedAfterWaiting(() -> cancel(owned, scenario, barcode), () -> capture(scenario, barcode));

        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(barcode.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 0, 0, 2, 0);
    }

    @Test
    void concurrentCapturesUpdateTheBudgetOnce() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        authorize(owned, scenario, barcode);

        assertRejectedAfterWaiting(() -> capture(scenario, barcode), () -> capture(scenario, barcode));

        assertBudget(scenario, 70, 1, 2, 200, 70, 0);
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CAPTURED"), eventTypes(barcode));
    }

    @Test
    void singleUseCaptureKeepsAVoucherWhoseStatusChangesWhileItWaits() throws Exception {
        var scenario = PolicyCase.COUNT_LIMIT;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var barcode = issue(owned, scenario);
        var otherType = issueExtended(owned, scenario, scenario.user(), null);
        authorize(owned, scenario, barcode);

        var capture = startWhileHoldingLocks(
                () -> assertThrows(TransactionRejectedException.class, () -> authorize(owned, scenario, otherType)),
                () -> capture(scenario, barcode));

        assertEquals(SyncTrxStatus.CAPTURED, capture.get(5, TimeUnit.SECONDS).getStatus());
        assertEquals(SyncTrxStatus.REJECTED, payments.findById(otherType.getId()).orElseThrow().getStatus());
        assertBudget(scenario, 50, 1, 2, 200, 50, 50);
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
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () -> issue(owned, scenario));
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
    void extendedIssuanceStoresTheAvailablePaymentBudgetAsItsVoucherCap(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);

        var extended = issueExtended(owned, scenario, extendedUser, null);
        var stored = payments.findById(extended.getId()).orElseThrow();

        assertTrue(stored.getExtendedAuthorization());
        assertEquals(INITIAL_AMOUNT_CENTS, stored.getVoucherAmountCents());
        assertEquals(INITIAL_AMOUNT_CENTS, extended.getVoucherAmountCents());
        assertEquals(Duration.between(stored.getTrxDate(), stored.getTrxEndDate()).getSeconds(),
                extended.getTrxExpirationSeconds());
        assertBudget(scenario, 0, 0, 0, 0);
        assertTrue(allocation(extended).isEmpty());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void extendedPreviewUsesTheLiveBeneficiaryBalanceWithoutSpendingIt(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var standard = issue(owned, scenario, standardVoucherCap(scenario));
        var extended = issueExtended(owned, scenario, extendedUser, null);

        var initialPreview = owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L);
        assertEquals(SyncTrxStatus.REWARDED, initialPreview.getStatus());
        assertEquals(INITIAL_AMOUNT_CENTS, initialPreview.getRewardCents());
        assertBudget(scenario, 0, 0, 0, 0);
        assertUnmodifiedExtendedBarcode(extended);

        long standardReward = standardAuthorizationReward(scenario);
        assertEquals(standardReward, authorize(owned, scenario, standard).getRewardCents());
        assertBudget(scenario, standardReward, 1, 1, 200);
        var remainingPreview = owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L);
        assertEquals(SyncTrxStatus.REWARDED, remainingPreview.getStatus());
        assertEquals(INITIAL_AMOUNT_CENTS - standardReward, remainingPreview.getRewardCents());
        assertBudget(scenario, standardReward, 1, 1, 200);
        assertUnmodifiedExtendedBarcode(extended);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void standardAndExtendedAuthorizationsSpendFromOneBeneficiaryBudget(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var standard = issue(owned, scenario, standardVoucherCap(scenario));
        var extended = issueExtended(owned, scenario, extendedUser, null);

        long standardReward = standardAuthorizationReward(scenario);
        var standardResult = authorize(owned, scenario, standard);
        assertEquals(SyncTrxStatus.AUTHORIZED, standardResult.getStatus());
        assertEquals(standardReward, standardResult.getRewardCents());
        assertBudget(scenario, standardReward, 1, 1, 200);

        long remaining = INITIAL_AMOUNT_CENTS - standardReward;
        var extendedResult = authorize(owned, scenario, extended);
        assertEquals(SyncTrxStatus.AUTHORIZED, extendedResult.getStatus());
        assertEquals(remaining, extendedResult.getRewardCents());
        assertEquals(new Allocation(scenario.key(), standardReward, 200), allocation(standard).orElseThrow());
        assertEquals(new Allocation(scenario.key(), remaining, 200), allocation(extended).orElseThrow());
        assertEquals(INITIAL_AMOUNT_CENTS, payments.findById(extended.getId()).orElseThrow().getVoucherAmountCents());
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 2, 2, 400);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void exhaustedSharedBudgetRejectsAnotherExtendedAuthorization(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var standard = issue(owned, scenario, standardVoucherCap(scenario));
        var extended = issueExtended(owned, scenario, extendedUser, null);
        var exhausted = issueExtended(owned, scenario, extendedUser, null);
        assertEquals(INITIAL_AMOUNT_CENTS,
                payments.findById(exhausted.getId()).orElseThrow().getVoucherAmountCents());

        long standardReward = standardAuthorizationReward(scenario);
        assertEquals(standardReward, authorize(owned, scenario, standard).getRewardCents());
        long remaining = INITIAL_AMOUNT_CENTS - standardReward;
        assertEquals(remaining, authorize(owned, scenario, extended).getRewardCents());
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 2, 2, 400);

        var exhaustedPreview = owned.auth.previewPayment(scenario.id(), exhausted.getTrxCode(), Map.of(), 200L);
        assertEquals(SyncTrxStatus.REJECTED, exhaustedPreview.getStatus());
        assertEquals(0L, exhaustedPreview.getRewardCents());
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 2, 2, 400);
        assertThrows(BudgetExhaustedException.class, () -> authorize(owned, scenario, exhausted));
        assertTrue(allocation(exhausted).isEmpty());
        var rejected = payments.findById(exhausted.getId()).orElseThrow();
        assertEquals(SyncTrxStatus.REJECTED, rejected.getStatus());
        assertEquals(INITIAL_AMOUNT_CENTS, rejected.getVoucherAmountCents());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(exhausted));
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 2, 2, 400);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void extendedIssuanceFailsWhenTheBeneficiaryBudgetIsExhausted(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var extended = issueExtended(owned, scenario, extendedUser, null);
        assertEquals(INITIAL_AMOUNT_CENTS, authorize(owned, scenario, extended).getRewardCents());
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 1, 1, 200);

        long transactionsBeforeExhaustedIssuance = payments.count();
        assertThrows(BudgetExhaustedException.class, () -> issueExtended(owned, scenario, extendedUser, null));
        assertEquals(transactionsBeforeExhaustedIssuance, payments.count());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void extendedCancellationReversesItsAllocationAndReissuesOnlyOnce(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var extended = issueExtended(owned, scenario, extendedUser, null);
        assertEquals(INITIAL_AMOUNT_CENTS, extended.getVoucherAmountCents());
        assertEquals(INITIAL_AMOUNT_CENTS, authorize(owned, scenario, extended).getRewardCents());
        var original = payments.findById(extended.getId()).orElseThrow();
        var changedFamily = changeFamilyBeforeCancellation(scenario, extended);

        cancel(owned, scenario, extended);
        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(extended.getId()).orElseThrow().getStatus());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"), eventTypes(extended));
        assertBudget(scenario, 0, 0, 2, 0);
        var replacement = activeBarcode(scenario, extended);
        assertNotEquals(extended.getId(), replacement.getId());
        assertEquals(original.getTrxCode(), replacement.getTrxCode());
        assertEquals(original.getUserId(), replacement.getUserId());
        assertEquals(original.getTrxDate(), replacement.getTrxDate());
        assertEquals(original.getTrxEndDate(), replacement.getTrxEndDate());
        assertEquals(original.getVoucherAmountCents(), replacement.getVoucherAmountCents());
        assertTrue(replacement.getExtendedAuthorization());
        var retry = assertThrows(OperationNotAllowedException.class, () -> cancel(owned, scenario, extended));
        assertEquals(TRX_DELETE_NOT_ALLOWED, retry.getCode());
        assertEquals(2, payments.count());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"),
                eventTypes(extended));
        assertBudget(scenario, 0, 0, 2, 0);
        if (changedFamily != null) {
            assertEquals(new BeneficiaryBudget(changedFamily, INITIAL_AMOUNT_CENTS, 0, 0, 0, 0),
                    budgets.findByKey(changedFamily).orElseThrow());
        }
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @ParameterizedTest
    @EnumSource(value = PolicyCase.class, names = {"INDIVIDUAL_CAP", "HOUSEHOLD_FLAT"})
    void extendedCancellationRollsBackItsAllocationAndReplacementOnFailure(PolicyCase scenario) throws Exception {
        publish(scenario);
        String extendedUser = userForExtendedBarcode(scenario);
        initializeBudgetForExtendedBarcode(scenario, extendedUser);
        var extended = issueExtended(owned, scenario, extendedUser, null);
        assertEquals(INITIAL_AMOUNT_CENTS, authorize(owned, scenario, extended).getRewardCents());
        var changedFamily = changeFamilyBeforeCancellation(scenario, extended);

        var rollback = new IllegalStateException("rollback after replacement flush");
        var tx = new TransactionTemplate(transactionManager);
        assertSame(rollback, assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(ignored -> {
            cancel(owned, scenario, extended);
            entityManager.flush();
            assertNotEquals(extended.getId(), activeBarcode(scenario, extended).getId());
            throw rollback;
        })));

        assertEquals(SyncTrxStatus.AUTHORIZED, payments.findById(extended.getId()).orElseThrow().getStatus());
        assertEquals(1, payments.count());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED"), eventTypes(extended));
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 1, 1, 200);
        assertEquals(new Allocation(scenario.key(), INITIAL_AMOUNT_CENTS, 200), allocation(extended).orElseThrow());
        if (changedFamily != null) {
            assertEquals(new BeneficiaryBudget(changedFamily, INITIAL_AMOUNT_CENTS, 0, 0, 0, 0),
                    budgets.findByKey(changedFamily).orElseThrow());
        }
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void extendedAuthorizationUsesRemainingBalanceAfterWaitingForStandardSpend() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var extended = issueExtended(owned, scenario, scenario.user(), null);
        assertEquals(INITIAL_AMOUNT_CENTS, extended.getVoucherAmountCents());
        var standard = issue(owned, scenario);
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
                    await("extended authorization is blocked by standard authorization")
                            .pollInterval(Duration.ofMillis(20))
                            .atMost(Duration.ofSeconds(3))
                            .until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                                    "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid)));
                });
                return contender;
            });
            assertEquals(30L, waiting.get(5, TimeUnit.SECONDS).getRewardCents());
        }
        assertBudget(scenario, 100, 2, 2, 400);
        assertEquals(new Allocation(scenario.key(), 30, 200), allocation(extended).orElseThrow());
        assertEquals(INITIAL_AMOUNT_CENTS, payments.findById(extended.getId()).orElseThrow().getVoucherAmountCents());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void cancellingAPartiallyAuthorizedExtendedBarcodeReissuesItWithTheCurrentBudget() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        initializeBudget(scenario).andExpect(status().isNoContent());
        var extended = issueExtended(owned, scenario, scenario.user(), null);
        var standard = issue(owned, scenario);

        assertEquals(70L, authorize(owned, scenario, standard).getRewardCents());
        assertBudget(scenario, 70, 1, 1, 200);
        assertEquals(30L, authorize(owned, scenario, extended).getRewardCents());
        assertBudget(scenario, INITIAL_AMOUNT_CENTS, 2, 2, 400);

        cancel(owned, scenario, extended);

        assertEquals(SyncTrxStatus.CANCELLED, payments.findById(extended.getId()).orElseThrow().getStatus());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED"),
                eventTypes(extended));
        assertBudget(scenario, 70, 1, 3, 200);
        var replacement = activeBarcode(scenario, extended);
        assertNotEquals(extended.getId(), replacement.getId());
        assertEquals(INITIAL_AMOUNT_CENTS, replacement.getVoucherAmountCents());
        assertTrue(replacement.getExtendedAuthorization());

        var preview = owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L);
        assertEquals(SyncTrxStatus.REWARDED, preview.getStatus());
        assertEquals(30L, preview.getRewardCents());
        assertBudget(scenario, 70, 1, 3, 200);
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void extendedBarcodeWithoutCurrentPolicyFailsClosed() {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        var extended = issueExtended(owned, scenario, scenario.user(), 70L);
        when(policies.getPublishedPolicy(scenario.id())).thenThrow(new IllegalStateException("No published rule"));
        assertPolicyUnavailable(() ->
                owned.auth.previewPayment(scenario.id(), extended.getTrxCode(), Map.of(), 200L));
        assertPolicyUnavailable(() -> authorize(owned, scenario, extended));
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    @Test
    void extendedIssuancePreservesZeroCapButPaymentSpendingRejectsIt() throws Exception {
        var scenario = PolicyCase.INDIVIDUAL_CAP;
        publish(scenario);
        var extended = issueExtended(owned, scenario, scenario.user(), 0L);
        assertEquals(0L, extended.getVoucherAmountCents());
        initializeBudget(scenario).andExpect(status().isNoContent());
        String initiativeId = scenario.id();
        String trxCode = extended.getTrxCode();
        Map<String, String> additionalProperties = Map.of();
        var previewError = assertThrows(TransactionInvalidException.class,
                () -> owned.auth.previewPayment(initiativeId, trxCode, additionalProperties, 200L));
        assertEquals(AMOUNT_NOT_VALID, previewError.getCode());
        assertEquals(AMOUNT_NOT_VALID, assertThrows(TransactionInvalidException.class,
                () -> authorize(owned, scenario, extended)).getCode());
        assertBudget(scenario, 0, 0, 0, 0);
        assertTrue(allocation(extended).isEmpty());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(extended));
        assertEquals(SyncTrxStatus.CREATED, payments.findById(extended.getId()).orElseThrow().getStatus());
        verifyNoInteractions(calculator, scheduler, notifier);
    }

    private Transaction activeBarcode(PolicyCase scenario, TransactionBarCodeResponse barcode) {
        return payments.findByTrxCodeAndInitiativeIdAndStatusNot(barcode.getTrxCode(), scenario.id(), SyncTrxStatus.CANCELLED)
                .orElseThrow();
    }

    private void cancel(Commands commands, PolicyCase scenario, TransactionBarCodeResponse barcode) {
        commands.cancel.cancelTransaction(scenario.id(), barcode.getId(), MERCHANT, ACQUIRER, POS);
    }

    private TransactionBarCodeResponse capture(PolicyCase scenario, TransactionBarCodeResponse barcode) {
        return owned.capture.capturePayment(scenario.id(), barcode.getTrxCode(), MERCHANT, POS, ACQUIRER);
    }

    private void limitPurchases(PolicyCase scenario, long maxAuthorizations) {
        var policy = policies.getPublishedPolicy(scenario.id());
        when(policies.getPublishedPolicy(scenario.id())).thenReturn(new BarcodeRewardPolicy(policy.snapshotId(),
                policy.beneficiaryType(), policy.startDate(), policy.endDate(), BigDecimal.valueOf(50),
                policy.productCapsCents(), maxAuthorizations, policy.organizationId()));
    }

    private void assertRejectedAfterWaiting(Runnable winner, Callable<?> contender) throws Exception {
        var waiting = startWhileHoldingLocks(winner, contender);
        var failure = assertThrows(ExecutionException.class, () -> waiting.get(5, TimeUnit.SECONDS));
        assertInstanceOf(OperationNotAllowedException.class, failure.getCause());
    }

    /** Runs the holder in a transaction that commits only once the contender is blocked by its row locks. */
    private <T> Future<T> startWhileHoldingLocks(Runnable holder, Callable<T> contender) {
        try (var executor = Executors.newSingleThreadExecutor()) {
            return new TransactionTemplate(transactionManager).execute(ignored -> {
                holder.run();
                entityManager.flush();
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                var pending = executor.submit(contender);
                await("contender is blocked by the holder's row locks")
                        .pollInterval(Duration.ofMillis(20))
                        .atMost(Duration.ofSeconds(5))
                        .until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                                SELECT EXISTS (SELECT 1 FROM pg_locks
                                WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid)))
                                """, Boolean.class, holderPid)));
                return pending;
            });
        }
    }

    private void assertBalancePayload(PolicyCase scenario, TransactionBarCodeResponse barcode,
                                      long available, long captured, long released) {
        assertEquals(List.of(available, captured, released), jdbc.queryForObject("""
                SELECT payload#>'{rewards,%s,counters}' AS counters FROM %stransaction_outbox
                WHERE transaction_id = ? AND event_type = 'TRANSACTION_CAPTURED'
                """.formatted(scenario.id(), SCHEMA), (rs, row) -> {
            var counters = JSON.readTree(rs.getString("counters"));
            return List.of(counters.required("availableCents").asLong(), counters.required("capturedCents").asLong(),
                    counters.required("releasedCents").asLong());
        }, barcode.getId()));
    }

    private Commands commands(BarcodeBudgetPolicyService policyService) {
        var preAuth = new CommonPreAuthServiceImpl(5, payments, calculator, audit, wallet);
        var common = new CommonAuthServiceImpl(payments, calculator, audit, wallet, preAuth, scheduler) {};
        var inputs = new BarcodeBudgetService(policyService, budgets);
        var transactionService = new TransactionServiceImpl(payments, null, new TrxCodeGenUtil(8), null, notifier, null, null);
        var creation = new BarCodeCreationServiceImpl(rules, audit, mapper, transactionService, common, inputs, 5, 14400);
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
        return new Commands(creation, new BarCodeAuthPaymentServiceImpl(scan, merchant, common,
                decrypt, validation, inputs, authorization, audit),
                new CommonCancelServiceImpl(payments, calculator, notifier, null, audit, creation, merchant, barcodeCancellation),
                new BarCodeCaptureServiceImpl(payments, mapper, audit, merchant, inputs, barcodeCapture));
    }

    private void publish(PolicyCase scenario) {
        var today = LocalDate.now(ZoneId.of("Europe/Rome"));
        var rule = RewardRule.builder().id(scenario.id()).initiativeConfig(InitiativeConfig.builder()
                .initiativeId(scenario.id()).initiativeName("Fixture")
                .initiativeRewardType(InitiativeRewardType.DISCOUNT).beneficiaryType(scenario.type)
                .startDate(today.minusDays(1)).endDate(today.plusDays(1)).dynamicVoucherEnabled(true).build()).build();
        when(rules.findById(scenario.id())).thenReturn(Optional.of(rule));
        when(rules.findPublishedRule(scenario.id(), PUBLISHED_AT)).thenReturn(Optional.of(rule));
        when(policies.getPublishedPolicy(scenario.id())).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(scenario.id(), PUBLISHED_AT), scenario.type,
                LocalDate.MIN, LocalDate.MAX, BigDecimal.valueOf(scenario == PolicyCase.COUNT_LIMIT ? 25 : 50),
                scenario == PolicyCase.PRODUCT_CAP ? Map.of("TV", 30L, "OTHER", 70L) : null,
                scenario == PolicyCase.COUNT_LIMIT ? 1L : null, "org"));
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

    private void initializeBudgetForExtendedBarcode(PolicyCase scenario, String extendedUser) throws Exception {
        when(wallet.getWallet(scenario.id(), extendedUser)).thenReturn(
                WalletDTO.builder().familyId(scenario.family()).amountCents(0L).build());
        initializeBudget(scenario).andExpect(status().isNoContent());
    }

    private String userForExtendedBarcode(PolicyCase scenario) {
        return scenario.type == NF ? ONBOARDED_USER : scenario.user();
    }

    private Long standardVoucherCap(PolicyCase scenario) {
        return scenario == PolicyCase.HOUSEHOLD_FLAT ? 40L : scenario.selectedCapCents;
    }

    private long standardAuthorizationReward(PolicyCase scenario) {
        return scenario == PolicyCase.HOUSEHOLD_FLAT ? 40L : scenario.reward;
    }

    private TransactionBarCodeResponse issue(Commands commands, PolicyCase scenario) {
        return issue(commands, scenario, scenario.selectedCapCents);
    }

    private TransactionBarCodeResponse issue(Commands commands, PolicyCase scenario, Long cap) {
        return commands.creation.createTransaction(new TransactionBarCodeCreationRequest(scenario.id(), cap),
                TRX_CHANNEL_BARCODE, scenario.user());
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

    private void assertBudget(PolicyCase scenario, long spent, long count, long version, long totalAmount) {
        assertBudget(scenario, spent, count, version, totalAmount, 0, 0);
    }

    private void assertBudget(PolicyCase scenario, long spent, long count, long version, long totalAmount,
                              long captured, long released) {
        assertEquals(new BeneficiaryBudget(scenario.key(), INITIAL_AMOUNT_CENTS, spent, count, version, totalAmount,
                        captured, released),
                budgets.findByKey(scenario.key()).orElseThrow());
    }

    private void assertUnmodifiedExtendedBarcode(TransactionBarCodeResponse barcode) {
        var stored = payments.findById(barcode.getId()).orElseThrow();
        assertEquals(SyncTrxStatus.CREATED, stored.getStatus());
        assertNull(stored.getAmountCents());
        assertEquals(INITIAL_AMOUNT_CENTS, stored.getVoucherAmountCents());
        assertTrue(stored.getExtendedAuthorization());
        assertTrue(allocation(barcode).isEmpty());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(barcode));
    }

    private BeneficiaryBudgetKey changeFamilyBeforeCancellation(
            PolicyCase scenario, TransactionBarCodeResponse barcode) {
        if (scenario.type != NF) {
            return null;
        }
        var changedFamily = new BeneficiaryBudgetKey(scenario.id(), NF, "changed-family");
        budgets.initialize(changedFamily, INITIAL_AMOUNT_CENTS);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"familyId\" = ? WHERE id = ?",
                changedFamily.beneficiaryId(), barcode.getId());
        return changedFamily;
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
                            CommonCancelServiceImpl cancel, BarCodeCaptureServiceImpl capture) {}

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
            BarcodeAuthorizationTransaction.class, BarcodeCancellationTransaction.class, BarcodeCaptureTransaction.class})
    static class Config extends BarcodeAuthorizationPostgresTest.Config {
        @Bean
        @Override
        DataSource dataSource() {
            return migratedDataSource(POSTGRES);
        }
    }
}
