package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.connector.event.trx.TransactionNotifierService;
import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.connector.rest.reward.RewardCalculatorConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.PointOfSaleTypeEnum;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.exception.custom.TransactionRejectedException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.CountRange;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepositoryImpl;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.Identity;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.Preparation;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.RewardExpectation;
import it.gov.pagopa.payment.service.payment.barcode.expired.BarCodeAuthorizationExpiredService;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationResolver;
import it.gov.pagopa.payment.service.payment.barcode.validation.NoOpBarCodeAdditionalPropertiesValidationStrategy;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.service.payment.common.CommonCancelServiceImpl;
import it.gov.pagopa.payment.utils.AuditUtilities;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = StandardBarcodeAuthorizationPostgresTest.Config.class)
class StandardBarcodeAuthorizationPostgresTest {

    private static final String SCHEMA = "\"idpay-pagamenti\".";
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", NF, "family");
    private static final BarcodeRewardPolicy.SnapshotId SNAPSHOT = new BarcodeRewardPolicy.SnapshotId("initiative", Instant.EPOCH);
    private static final Map<String, String> PROPERTIES = Map.of("productType", "TV", "productName", "Screen");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private BeneficiaryBudgetRepository budgets;
    @Autowired private BarcodeSpendAllocationRepository allocationRepository;
    @Autowired private StandardBarcodeAuthorizationTransaction authorization;
    @Autowired private StandardBarcodeVoidTransaction barcodeVoid;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void populateBudget() {
        jdbc.update("DELETE FROM " + SCHEMA + "transaction_outbox");
        jdbc.update("DELETE FROM " + SCHEMA + "transaction");
        jdbc.update("DELETE FROM " + SCHEMA + "beneficiary_budget");
        budgets.initialize(KEY, 100);
    }

    @Test
    void competingVouchersUseTheSameLiveBudgetAndAuthorizedRetryDoesNotWrite() throws Exception {
        var first = insertPayment("first", 80, 4);
        var second = insertPayment("second", 80, 7);
        var preparation = perBarcode();
        var waitingBackend = new CompletableFuture<Integer>();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transaction().execute(outer -> {
                var winner = authorization.authorize(first, preparation);
                assertEquals(80L, winner.getRewardCents());
                var contender = executor.submit(() -> transaction().execute(other -> {
                    jdbc.execute("SET LOCAL lock_timeout = '15s'");
                    waitingBackend.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return authorization.authorize(second, preparation);
                }));
                assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
                    int pid = waitingBackend.get(5, TimeUnit.SECONDS);
                    while (!Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid))) {
                        Thread.sleep(20);
                    }
                });
                return contender;
            });
            var result = waiting.get(5, TimeUnit.SECONDS);
            assertEquals(20L, result.getRewardCents());
            assertEquals(2L, result.getCounterVersion());
            assertEquals(400L, result.getCounters().getTotalAmountCents());
            assertTrue(result.getCounters().isExhaustedBudget());
        }

        assertThrows(TransactionAlreadyAuthorizedException.class, () -> authorization.authorize(first, preparation));
        assertEquals(new BeneficiaryBudget(KEY, 100, 100, 2, 2, 400), budget());
        assertEquals(List.of(20L, 80L), jdbc.queryForList("SELECT allocated_cents FROM " + SCHEMA
                + "barcode_spend_allocation ORDER BY allocated_cents", Long.class));
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(second.id()));
        assertEquals(2, eventTypes(first.id()).size());
        assertAuthorizedPayload(second.id());
    }

    @Test
    void exhaustionCommitsRejectionBeforeReturningPublicError() {
        authorization.authorize(insertPayment("spent", 100, 0), perBarcode());
        var attempt = insertPayment("exhausted", 80, 0);
        var service = endpoint(attempt, policy(null));

        assertThrows(BudgetExhaustedException.class, () -> authorize(service, attempt));
        assertEquals(new BeneficiaryBudget(KEY, 100, 100, 1, 1, 200), budget());
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(attempt.id()));
        assertEquals(0, allocations(attempt.id()));
        assertEquals("BUDGET_EXHAUSTED", rejectionReason(attempt.id()));
    }

    @Test
    void ownedEndpointAppliesPublishedProductCapWithPublicAmountAndEnrichment() {
        var payment = insertPayment("owned", 80, 1);
        var productPolicy = new BarcodeRewardPolicy(SNAPSHOT, NF, BigDecimal.valueOf(100), Map.of("TV", 60L), null, "org");
        var service = endpoint(payment, productPolicy);

        var result = authorize(service, payment);

        assertEquals(SyncTrxStatus.AUTHORIZED, result.getStatus());
        assertEquals(60L, result.getRewardCents());
        assertEquals(40L, result.getResidualBudgetCents());
        assertEquals(140L, result.getResidualAmountCents());
        assertEquals(200L, result.getAmountCents());
        assertTrue(result.getSplitPayment());
        assertEquals(PROPERTIES, result.getAdditionalProperties());
        assertEquals(Map.of("beneficiary_id", "family", "allocated_cents", 60L),
                jdbc.queryForMap("SELECT beneficiary_id, allocated_cents FROM " + SCHEMA
                        + "barcode_spend_allocation WHERE transaction_id = ?", payment.id()));
    }

    @Test
    void extendedBarcodeAuthorizationUsesPaymentWithoutCalculatorFallback() {
        var payment = insertPayment("missing-policy", 80, 0);
        jdbc.update("UPDATE " + SCHEMA
                + "transaction SET \"extendedAuthorization\" = TRUE WHERE id = ?", payment.id());
        var commonAuth = mock(CommonAuthServiceImpl.class);
        var service = endpoint(payment, null, commonAuth);

        assertEquals(PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE,
                assertThrows(BeneficiaryBudgetPolicyUnavailableException.class, () -> authorize(service, payment)).getCode());
        verify(commonAuth, never()).invokeRuleEngine(any(Transaction.class));
        verify(commonAuth, never()).checkTrxStatusToInvokePreAuth(any(Transaction.class));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(0, allocations(payment.id()));
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    @Test
    void staleExpectedRewardRejectsOnlyWhenRecomputedRewardChangesOrIsAbsent() {
        var first = insertPayment("unchanged", 40, 0);
        var second = insertPayment("changed", 80, 0);
        var third = insertPayment("absent", 80, 0);
        authorization.authorize(insertPayment("spent", 25, 0), perBarcode());

        jdbc.update("UPDATE " + SCHEMA
                + "transaction SET status = 'IDENTIFIED', \"rewardCents\" = 40, \"counterVersion\" = 1 WHERE id = ?", first.id());
        var unchanged = authorize(endpoint(first, policy(null)), first);
        assertEquals(SyncTrxStatus.AUTHORIZED, unchanged.getStatus());
        assertEquals(40L, unchanged.getRewardCents());
        for (var attempt : List.of(second, third)) {
            var rejected = authorization.authorize(attempt, withExpectation(1L, 80L, null));
            assertEquals(SyncTrxStatus.REJECTED, rejected.getStatus());
            assertEquals(List.of(ExceptionCode.PAYMENT_CANNOT_GUARANTEE_REWARD), rejected.getRejectionReasons());
            assertEquals(0, allocations(attempt.id()));
            if (attempt == second) {
                authorization.authorize(insertPayment("remaining", 35, 0), perBarcode());
            }
        }
        assertEquals(new BeneficiaryBudget(KEY, 100, 100, 3, 3, 600), budget());
    }

    @Test
    void countRejectionWithoutExpectationDoesNotPersistTheHypotheticalCount() {
        authorization.authorize(insertPayment("first", 30, 0), perBarcode());
        var attempt = insertPayment("count-rejected", 100, 0);
        var service = endpoint(attempt, policy(new CountRange(null, true, 1L, true)));

        assertThrows(TransactionRejectedException.class, () -> authorize(service, attempt));
        assertEquals("TRX_RULE_TRXCOUNT_FAIL", rejectionReason(attempt.id()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 1, 1, 200), budget());
        assertEquals(0, allocations(attempt.id()));
    }

    @Test
    void matchingZeroRewardReevaluationCanRecordOnlyTheCount() {
        authorization.authorize(insertPayment("first", 30, 0), perBarcode());
        var attempt = insertPayment("count-rejected", 100, 0);
        var response = authorization.authorize(attempt, withExpectation(1L, 0L, new CountRange(null, true, 1L, true)));

        assertEquals(SyncTrxStatus.REJECTED, response.getStatus());
        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 2, 2, 200), budget());
        assertEquals(Map.of("allocated_cents", 0L, "count_delta", 1, "amount_delta_cents", 0L),
                jdbc.queryForMap("SELECT allocated_cents, count_delta::integer AS count_delta, amount_delta_cents FROM "
                        + SCHEMA + "barcode_spend_allocation WHERE transaction_id = ?", attempt.id()));
    }

    @Test
    void expectedZeroRewardIsNotAMismatchAndDoesNotSpend() {
        authorization.authorize(insertPayment("first", 30, 0), perBarcode());
        var attempt = insertPayment("zero-reward", 80, 0);
        var zeroPolicy = new BarcodeRewardPolicy(SNAPSHOT, NF, BigDecimal.ZERO, null, null, "org");
        var prepared = new Preparation(enriched(), zeroPolicy, KEY, new RewardExpectation(1L, 0L));

        var response = authorization.authorize(attempt, prepared);

        assertEquals(SyncTrxStatus.REJECTED, response.getStatus());
        assertTrue(response.getRejectionReasons().isEmpty());
        assertEquals(0, allocations(attempt.id()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 1, 1, 200), budget());
    }

    @Test
    void readsCurrentExpiryAndVoucherCapBeforeWriting() {
        var expired = insertPayment("expired", 80, 0);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"trxEndDate\" = now() - interval '1 second' WHERE id = ?", expired.id());
        var changed = insertPayment("changed", 80, 0);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"voucherAmountCents\" = 40 WHERE id = ?", changed.id());

        assertThrows(TransactionNotFoundOrExpiredException.class, () -> authorization.authorize(expired, perBarcode()));
        assertThrows(TransactionNotFoundOrExpiredException.class, () -> authorization.authorize(changed, perBarcode()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(changed.id()));
    }

    @Test
    void refreshesPreviouslyLoadedPaymentBeforeHandlingAnAuthorizedRetry() {
        var payment = insertPayment("retried", 80, 0);
        var independent = transaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction().executeWithoutResult(outer -> {
            var cached = entityManager.find(Transaction.class, payment.id());
            assertEquals(SyncTrxStatus.CREATED, cached.getStatus());
            independent.executeWithoutResult(winner -> authorization.authorize(payment, perBarcode()));
            assertEquals(SyncTrxStatus.CREATED, cached.getStatus());
            assertThrows(TransactionAlreadyAuthorizedException.class, () -> authorization.authorize(payment, perBarcode()));
            outer.setRollbackOnly();
        });

        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(2, eventTypes(payment.id()).size());
    }

    @Test
    void rollsBackJdbcAllocationAndJpaPaymentAndOutboxTogether() {
        var payment = insertPayment("rolled-back", 80, 4);
        var injectedFailure = new IllegalStateException("injected after flush");
        assertSame(injectedFailure, assertThrows(IllegalStateException.class, () -> transaction().executeWithoutResult(outer -> {
            authorization.authorize(payment, perBarcode());
            entityManager.flush();
            assertEquals(1, allocations(payment.id()));
            assertEquals(80, budget().allocatedSpendCents());
            assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
            throw injectedFailure;
        })));

        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(0, allocations(payment.id()));
        assertEquals(Map.of("status", "CREATED", "transactionRevision", 4L),
                jdbc.queryForMap("SELECT status, \"transactionRevision\" FROM " + SCHEMA + "transaction WHERE id = ?", payment.id()));
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    @Test
    void voidReleasesOnlyRecordedAllocationAndRetryKeepsTheExistingError() {
        authorization.authorize(insertPayment("other", 70, 0), perBarcode());
        var payment = insertPayment("voided", 80, 4);
        authorization.authorize(payment, perBarcode());
        var newKey = new BeneficiaryBudgetKey("initiative", NF, "new-family");
        budgets.initialize(newKey, 100);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"familyId\" = 'new-family' WHERE id = ?", payment.id());
        var endpoint = cancelEndpoint(payment); // Current config is disabled.

        cancel(endpoint, payment);

        assertEquals(new BeneficiaryBudget(KEY, 100, 70, 1, 3, 200), budget());
        assertEquals(new BeneficiaryBudget(newKey, 100, 0, 0, 0, 0), budgets.findByKey(newKey).orElseThrow());
        assertEquals(1, allocations(payment.id()));
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
        assertTrue(jdbc.queryForObject("""
                SELECT payload->>'status' = 'CANCELLED'
                    AND payload->>'eventType' = 'TRANSACTION_CANCELLED'
                    AND payload->>'schemaVersion' = '1'
                    AND payload->>'transactionRevision' = '6' AND transaction_revision = 6
                    AND payload->>'rewardCents' = '-30' AND payload->>'counterVersion' = '3'
                    AND payload#>>'{rewards,initiative,counters,totalRewardCents}' = '70'
                FROM %stransaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_CANCELLED'
                """.formatted(SCHEMA), Boolean.class, payment.id()));

        var retry = assertThrows(OperationNotAllowedException.class, () -> cancel(endpoint, payment));
        assertEquals(ExceptionCode.TRX_DELETE_NOT_ALLOWED, retry.getCode());
        assertEquals(new BeneficiaryBudget(KEY, 100, 70, 1, 3, 200), budget());
        assertEquals(3, eventTypes(payment.id()).size());
    }

    @Test
    void unusedCancellationAndNonvoidableAllocationsDoNotChangeSpend() {
        var captured = insertPayment("captured", 30, 0);
        authorization.authorize(captured, perBarcode());
        jdbc.update("UPDATE " + SCHEMA + "transaction SET status = 'CAPTURED' WHERE id = ?", captured.id());
        var rejected = insertPayment("rejected", 100, 0);
        authorization.authorize(rejected, withExpectation(1L, 0L, new CountRange(null, true, 1L, true)));
        var unused = insertPayment("unused", 80, 0);

        cancel(cancelEndpoint(unused), unused);
        assertThrows(OperationNotAllowedException.class, () -> cancel(cancelEndpoint(captured), captured));
        assertThrows(OperationNotAllowedException.class, () -> cancel(cancelEndpoint(rejected), rejected));

        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 2, 2, 200), budget());
        assertEquals(1, allocations(rejected.id()));
        assertEquals(List.of("TRANSACTION_CANCELLED", "TRANSACTION_CREATED"), eventTypes(unused.id()));
        assertFalse(eventTypes(captured.id()).contains("TRANSACTION_CANCELLED"));
        assertFalse(eventTypes(rejected.id()).contains("TRANSACTION_CANCELLED"));
    }

    @Test
    void voidRechecksAStaleUnusedPaymentAndRollsBackWithTheOutbox() {
        var payment = insertPayment("stale", 80, 4);
        var independent = transaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var failure = new IllegalStateException("injected after void flush");

        assertSame(failure, assertThrows(IllegalStateException.class, () -> transaction().executeWithoutResult(outer -> {
            var stale = entityManager.find(Transaction.class, payment.id());
            independent.executeWithoutResult(winner -> authorization.authorize(payment, perBarcode()));
            assertEquals(SyncTrxStatus.CREATED, stale.getStatus());
            barcodeVoid.voidPayment(payment.id(), payment.trxCode(),
                    locked -> assertEquals(SyncTrxStatus.AUTHORIZED, locked.getStatus()));
            entityManager.flush();
            assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0), budget());
            assertTrue(eventTypes(payment.id()).contains("TRANSACTION_CANCELLED"));
            throw failure;
        })));

        assertEquals(SyncTrxStatus.AUTHORIZED, entityManager.find(Transaction.class, payment.id()).getStatus());
        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
        assertEquals(1, allocations(payment.id()));
    }

    @Test
    void enabledMigrationRejectsUnmarkedAuthorizedStandardBarcode() {
        var payment = insertPayment("unmarked", 80, 0);
        authorization.authorize(payment, perBarcode());
        jdbc.update("DELETE FROM " + SCHEMA + "barcode_spend_allocation WHERE transaction_id = ?", payment.id());

        var policyService = new BarcodeBudgetPolicyService(mock(BarcodeRewardPolicyRepository.class), true);
        var enabledVoid = new StandardBarcodeVoidTransaction(authorization, allocationRepository, budgets, policyService);
        var error = assertThrows(ClientExceptionWithBody.class, () -> transaction().executeWithoutResult(
                outer -> enabledVoid.voidPayment(payment.id(), payment.trxCode(), locked -> {})));
        assertEquals("PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING", error.getCode());
        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    @Test
    void disabledMigrationLeavesUnmarkedLegacyAuthorizationWithCalculator() {
        var payment = insertPayment("legacy-authorized", 80, 0);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET status = 'AUTHORIZED' WHERE id = ?", payment.id());
        var calculator = mock(RewardCalculatorConnector.class);

        cancel(cancelEndpoint(payment, calculator), payment);

        verify(calculator).cancelTransaction(argThat(trx -> payment.id().equals(trx.getId())));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    private CommonCancelServiceImpl cancelEndpoint(Identity payment) {
        return cancelEndpoint(payment, mock(RewardCalculatorConnector.class, invocation -> {
            throw new AssertionError("Unexpected Calculator call: " + invocation.getMethod().getName());
        }));
    }

    private CommonCancelServiceImpl cancelEndpoint(Identity payment, RewardCalculatorConnector calculator) {
        var repository = mock(TransactionRepository.class);
        var merchant = mock(MerchantConnector.class);
        when(repository.findById(payment.id())).thenAnswer(invocation ->
                Optional.of(entityManager.find(Transaction.class, payment.id())));
        when(merchant.getPointOfSale(any(), any(), eq("initiative"))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        });
        var noExternalEffects = withSettings().defaultAnswer(invocation -> {
            throw new AssertionError("Unexpected side effect: " + invocation.getMethod().getName());
        });
        return new CommonCancelServiceImpl(repository, calculator,
                mock(TransactionNotifierService.class, noExternalEffects), null, mock(AuditUtilities.class),
                mock(BarCodeCreationServiceImpl.class, noExternalEffects), merchant, barcodeVoid);
    }

    private void cancel(CommonCancelServiceImpl endpoint, Identity payment) {
        var current = entityManager.find(Transaction.class, payment.id());
        endpoint.cancelTransaction("initiative", payment.id(), current.getMerchantId(), current.getAcquirerId(), current.getPointOfSaleId());
    }

    private void assertAuthorizedPayload(String id) {
        assertEquals(Boolean.TRUE, jdbc.queryForObject("""
                SELECT payload - ARRAY['eventId', 'occurredAt', 'trxDate', 'trxChargeDate', 'trxEndDate', 'updateDate']
                    = '{
                        "schemaVersion":1,"eventType":"TRANSACTION_AUTHORIZED","transactionRevision":8,
                        "id":"second","trxCode":"second","operationType":"00","status":"AUTHORIZED",
                        "userId":"user","initiativeId":"initiative","merchantId":"merchant","pointOfSaleId":"pos",
                        "amountCents":200,"effectiveAmountCents":200,"voucherAmountCents":80,"amountCurrency":"EUR",
                        "channel":"BARCODE","businessName":"Store","familyId":"family","rewardCents":20,
                        "counterVersion":2,"extendedAuthorization":false,"additionalProperties":{"productType":"TV","productName":"Screen"},
                        "rejectionReasons":[],"initiativeRejectionReasons":{},
                        "rewards":{"initiative":{"initiativeId":"initiative","organizationId":"org",
                          "providedRewardCents":200,"accruedRewardCents":20,"capped":true,"dailyCapped":false,
                          "weeklyCapped":false,"monthlyCapped":false,"yearlyCapped":false,"refund":false,
                          "completeRefund":false,"counters":{"initiativeBudgetCents":100,"totalRewardCents":100,
                            "totalAmountCents":400,"trxNumber":2,"exhaustedBudget":true,"version":2}}}
                    }'::jsonb
                    AND jsonb_exists_all(payload, ARRAY['eventId', 'occurredAt', 'trxDate', 'trxChargeDate', 'trxEndDate', 'updateDate'])
                    AND (payload->>'occurredAt')::timestamptz = occurred_at
                    AND payload->>'occurredAt' LIKE '%%Z'
                FROM %stransaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_AUTHORIZED'
                """.formatted(SCHEMA), Boolean.class, id));
    }

    private BarCodeAuthPaymentServiceImpl endpoint(Identity payment, BarcodeRewardPolicy policy) {
        return endpoint(payment, policy, mock(CommonAuthServiceImpl.class));
    }

    private BarCodeAuthPaymentServiceImpl endpoint(Identity payment, BarcodeRewardPolicy policy,
                                                    CommonAuthServiceImpl commonAuth) {
        var scan = mock(BarCodeAuthorizationExpiredService.class);
        var merchant = mock(MerchantConnector.class);
        var policyRepository = mock(BarcodeRewardPolicyRepository.class);
        var audit = mock(AuditUtilities.class);
        when(scan.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(payment.trxCode(), "initiative"))
                .thenReturn(entityManager.find(Transaction.class, payment.id()));
        when(merchant.getPointOfSale("merchant", "pos", "initiative")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return PointOfSaleDTO.builder().type(PointOfSaleTypeEnum.values()[0]).businessName("Store").build();
        });
        when(commonAuth.checkWalletStatusAndReturn("initiative", "user")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return WalletDTO.builder().familyId("family").build();
        });
        when(policyRepository.getPublishedPolicy("initiative")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            if (policy == null) {
                throw new IllegalStateException("No published policy");
            }
            return policy;
        });
        var inputs = new StandardBarcodeBudgetService(new BarcodeBudgetPolicyService(policyRepository), budgets, commonAuth);
        var validation = new BarCodeAdditionalPropertiesValidationResolver(
                List.of(new NoOpBarCodeAdditionalPropertiesValidationStrategy()), new BarCodeAdditionalPropertiesValidationProperties());
        return new BarCodeAuthPaymentServiceImpl(scan, merchant, null, commonAuth, null, validation, inputs, authorization, audit);
    }

    private AuthPaymentDTO authorize(BarCodeAuthPaymentServiceImpl service, Identity attempt) {
        return service.authPayment("initiative", attempt.trxCode(), AuthBarCodePaymentDTO.builder()
                .amountCents(200L).additionalProperties(PROPERTIES).build(), "merchant", "pos", "acquirer");
    }

    private Identity insertPayment(String id, long cap, long revision) {
        jdbc.update("""
                INSERT INTO %stransaction (id, "trxCode", "initiativeId", "userId", "operationType", status, "trxDate",
                    "trxEndDate", "amountCents", "voucherAmountCents", "extendedAuthorization", channel, "transactionRevision")
                VALUES (?, ?, 'initiative', 'user', '00', 'CREATED', now(), now() + interval '10 minutes', 0, ?, false, 'BARCODE', ?)
                """.formatted(SCHEMA), id, id, cap, revision);
        return new Identity(id, "initiative", id, "user", "BARCODE", false, cap);
    }

    private static BarcodeRewardPolicy policy(CountRange range) {
        return new BarcodeRewardPolicy(SNAPSHOT, NF, BigDecimal.valueOf(100), null, range, "org");
    }

    private static Preparation perBarcode() {
        return new Preparation(enriched(), policy(null), KEY, null);
    }

    private static Preparation withExpectation(long nextVersion, long reward, CountRange range) {
        return new Preparation(enriched(), policy(range), KEY, new RewardExpectation(nextVersion, reward));
    }

    private static Transaction enriched() {
        return Transaction.builder().amountCents(200L).effectiveAmountCents(200L).amountCurrency("EUR").merchantId("merchant")
                .pointOfSaleId("pos").businessName("Store").familyId("family").productType("TV").additionalProperties(PROPERTIES).build();
    }

    private BeneficiaryBudget budget() {
        return budgets.findByKey(KEY).orElseThrow();
    }

    private List<String> eventTypes(String id) {
        return jdbc.queryForList("SELECT event_type FROM " + SCHEMA + "transaction_outbox WHERE transaction_id = ? ORDER BY event_type",
                String.class, id);
    }

    private int allocations(String id) {
        return jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + "barcode_spend_allocation WHERE transaction_id = ?", Integer.class, id);
    }

    private String rejectionReason(String id) {
        return jdbc.queryForObject("SELECT payload->'rejectionReasons'->>0 FROM " + SCHEMA
                + "transaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_REJECTED'", String.class, id);
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({BeneficiaryBudgetRepositoryImpl.class, BarcodeSpendAllocationRepository.class,
            StandardBarcodeAuthorizationTransaction.class, StandardBarcodeVoidTransaction.class})
    static class Config {
        @Bean
        BarcodeBudgetPolicyService policyService() {
            return new BarcodeBudgetPolicyService(mock(BarcodeRewardPolicyRepository.class), false);
        }

        @Bean
        DataSource dataSource() {
            var ds = new PGSimpleDataSource();
            ds.setURL(POSTGRES.getJdbcUrl());
            ds.setUser(POSTGRES.getUsername());
            ds.setPassword(POSTGRES.getPassword());
            Flyway.configure().dataSource(ds).load().migrate();
            return ds;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(Transaction.class.getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.default_schema", "idpay-pagamenti"));
            return factory;
        }

        @Bean
        EntityManager entityManager(EntityManagerFactory emf) {
            return SharedEntityManagerCreator.createSharedEntityManager(emf);
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource ds) {
            return new JdbcTemplate(ds);
        }

        @Bean
        JdbcClient jdbcClient(JdbcTemplate jdbc) {
            return JdbcClient.create(jdbc);
        }
    }
}
