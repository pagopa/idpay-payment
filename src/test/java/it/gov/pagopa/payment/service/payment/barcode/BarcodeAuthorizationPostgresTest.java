package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.connector.event.trx.TransactionNotifierService;
import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.connector.rest.reward.RewardCalculatorConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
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
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepositoryImpl;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.ExpectedTransaction;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.Preparation;
import it.gov.pagopa.payment.repository.TransactionRepository;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = BarcodeAuthorizationPostgresTest.Config.class)
class BarcodeAuthorizationPostgresTest {

    private static final String SCHEMA = "\"idpay-pagamenti\".";
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", NF, "family");
    private static final BarcodeRewardPolicy.SnapshotId SNAPSHOT = new BarcodeRewardPolicy.SnapshotId("initiative", Instant.EPOCH);
    private static final Map<String, String> PROPERTIES = Map.of("productType", "TV", "productName", "Screen");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private BeneficiaryBudgetRepository budgets;
    @Autowired private BarcodeAuthorizationTransaction authorization;
    @Autowired private BarcodeCancellationTransaction barcodeCancellation;
    @Autowired private BarCodeCreationServiceImpl barCodeCreationService;
    @Autowired private TransactionRepository transactionRepositoryForCancellation;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void populateBudget() {
        reset(barCodeCreationService, transactionRepositoryForCancellation);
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
                    await("competing authorization is blocked by the budget row lock")
                            .pollInterval(Duration.ofMillis(20))
                            .atMost(Duration.ofSeconds(3))
                            .until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                                    "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid)));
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
        var productPolicy = new BarcodeRewardPolicy(SNAPSHOT, NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.valueOf(100), Map.of("TV", 60L), null, "org");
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
    void inactivePolicyRejectsAuthorizationWithoutChangingBudget() {
        var payment = insertPayment("inactive-policy", 80, 0);
        var inactivePolicy = new BarcodeRewardPolicy(SNAPSHOT, NF, LocalDate.of(2000, 1, 1), LocalDate.of(2000, 12, 31),
                BigDecimal.valueOf(100), null, null, "org");
        var service = endpoint(payment, inactivePolicy);

        assertThrows(TransactionRejectedException.class, () -> authorize(service, payment));

        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(0, allocations(payment.id()));
        assertEquals(List.of("TRANSACTION_CREATED", "TRANSACTION_REJECTED"), eventTypes(payment.id()));
        assertEquals("REJECTED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, payment.id()));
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
    void identifiedBarcodeUsesTheLiveRewardInsteadOfAnOldCalculatorQuote() {
        var payment = insertPayment("identified", 80, 0);
        authorization.authorize(insertPayment("spent", 35, 0), perBarcode());

        jdbc.update("UPDATE " + SCHEMA
                + "transaction SET status = 'IDENTIFIED', \"rewardCents\" = 80, \"counterVersion\" = 1 WHERE id = ?", payment.id());
        var authorized = authorize(endpoint(payment, policy(null)), payment);

        assertEquals(SyncTrxStatus.AUTHORIZED, authorized.getStatus());
        assertEquals(65L, authorized.getRewardCents());
        assertEquals(new BeneficiaryBudget(KEY, 100, 100, 2, 2, 400), budget());
    }

    @Test
    void onlySuccessfulAuthorizationsCountTowardTheMaximum() {
        var policy = policy(1L);
        var first = insertPayment("first", 30, 0);
        assertEquals(SyncTrxStatus.AUTHORIZED, authorize(endpoint(first, policy), first).getStatus());
        var attempt = insertPayment("count-rejected", 100, 0);
        var service = endpoint(attempt, policy);

        assertThrows(TransactionRejectedException.class, () -> authorize(service, attempt));
        assertEquals("TRX_RULE_TRXCOUNT_FAIL", rejectionReason(attempt.id()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 1, 1, 200), budget());
        assertEquals(0, allocations(attempt.id()));
    }

    @Test
    void roundedZeroRewardRejectsWithoutConsumingAnAuthorization() {
        authorization.authorize(insertPayment("first", 30, 0), perBarcode());
        var attempt = insertPayment("zero-reward", 80, 0);
        var zeroPolicy = new BarcodeRewardPolicy(SNAPSHOT, NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.ZERO, null, null, "org");
        var response = authorization.authorize(attempt, preparation(zeroPolicy));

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

        var preparation = perBarcode();
        assertThrows(TransactionNotFoundOrExpiredException.class, () -> authorization.authorize(expired, preparation));
        assertThrows(TransactionNotFoundOrExpiredException.class, () -> authorization.authorize(changed, preparation));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 0, 0), budget());
        assertEquals(List.of("TRANSACTION_CREATED"), eventTypes(changed.id()));
    }

    @Test
    void refreshesPreviouslyLoadedPaymentBeforeHandlingAnAuthorizedRetry() {
        var payment = insertPayment("retried", 80, 0);
        var independent = transaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var preparation = perBarcode();
        transaction().executeWithoutResult(outer -> {
            var cached = entityManager.find(Transaction.class, payment.id());
            assertEquals(SyncTrxStatus.CREATED, cached.getStatus());
            independent.executeWithoutResult(winner -> authorization.authorize(payment, preparation));
            assertEquals(SyncTrxStatus.CREATED, cached.getStatus());
            assertThrows(TransactionAlreadyAuthorizedException.class, () -> authorization.authorize(payment, preparation));
            outer.setRollbackOnly();
        });

        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(2, eventTypes(payment.id()).size());
    }

    @Test
    void rollsBackJdbcAllocationAndJpaPaymentAndOutboxTogether() {
        var payment = insertPayment("rolled-back", 80, 4);
        var injectedFailure = new IllegalStateException("injected after flush");
        var template = transaction();
        assertSame(injectedFailure, assertThrows(IllegalStateException.class,
                () -> template.executeWithoutResult(outer -> {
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
    void cancellationReleasesOnlyRecordedAllocationAndRetryKeepsTheExistingError() {
        authorization.authorize(insertPayment("other", 70, 0), perBarcode());
        var payment = insertPayment("cancelled", 80, 4);
        authorization.authorize(payment, perBarcode());
        var newKey = new BeneficiaryBudgetKey("initiative", NF, "new-family");
        budgets.initialize(newKey, 100);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"familyId\" = 'new-family' WHERE id = ?", payment.id());
        var endpoint = cancelEndpoint(payment);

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
    void extendedBarcodeCancellationReversesPaymentBudgetAndReissuesTheSameBarcode() {
        var created = insertPayment("extended-cancellation", 80, 4);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"extendedAuthorization\" = TRUE WHERE id = ?", created.id());
        var payment = new ExpectedTransaction(created.id(), created.initiativeId(), created.trxCode(), created.userId(),
                created.channel(), true, created.voucherCap());
        var original = entityManager.find(Transaction.class, payment.id());
        var originalTrxDate = original.getTrxDate();
        var originalEndDate = original.getTrxEndDate();
        var replacement = Transaction.builder().id("extended-cancellation-reset").extendedAuthorization(true)
                .trxEndDate(originalEndDate).build();
        when(barCodeCreationService.recreateExtendedTransactionPostDelete(any(Transaction.class))).thenReturn(replacement);
        var calculator = mock(RewardCalculatorConnector.class);

        authorization.authorize(payment, perBarcode());
        cancel(cancelEndpoint(payment, calculator), payment);

        var originalTransaction = org.mockito.ArgumentCaptor.forClass(Transaction.class);
        verify(barCodeCreationService).recreateExtendedTransactionPostDelete(originalTransaction.capture());
        assertEquals(payment.id(), originalTransaction.getValue().getId());
        assertEquals(originalEndDate, originalTransaction.getValue().getTrxEndDate());
        assertEquals(payment.trxCode(), replacement.getTrxCode());
        assertEquals(originalTrxDate, replacement.getTrxDate());
        assertEquals(originalEndDate, replacement.getTrxEndDate());
        verify(transactionRepositoryForCancellation).save(replacement);
        verifyNoInteractions(calculator);
        assertEquals("CANCELLED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, payment.id()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0), budget());
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CANCELLED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    @Test
    void expiredExtendedBarcodeCancellationStillReversesTheBudgetWithoutReissue() {
        var created = insertPayment("expired-extended-cancellation", 80, 4);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"extendedAuthorization\" = TRUE WHERE id = ?", created.id());
        var payment = new ExpectedTransaction(created.id(), created.initiativeId(), created.trxCode(), created.userId(),
                created.channel(), true, created.voucherCap());
        authorization.authorize(payment, perBarcode());
        jdbc.update("UPDATE " + SCHEMA + "transaction SET \"trxEndDate\" = now() - interval '1 second' WHERE id = ?",
                payment.id());

        var calculator = mock(RewardCalculatorConnector.class);
        cancel(cancelEndpoint(payment, calculator), payment);

        assertEquals("CANCELLED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, payment.id()));
        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0), budget());
        assertEquals(1, allocations(payment.id()));
        verifyNoInteractions(calculator, barCodeCreationService, transactionRepositoryForCancellation);
    }

    @Test
    void releasingAZeroRewardAuthorizationStillDecrementsTheCountOnce() {
        var reversed = transaction().execute(status -> {
            var locked = budgets.findByKeyForUpdate(KEY).orElseThrow();
            var authorized = budgets.applyAuthorization(locked, 0, 200);
            assertEquals(1, authorized.transactionCount());
            return budgets.releaseAllocation(authorized, 0, 200);
        });

        assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0), reversed);
        assertEquals(reversed, budget());
    }

    @Test
    void nonAuthorizedBarcodesCannotBeCancelledWithoutChangingSpend() {
        var captured = insertPayment("captured", 30, 0);
        authorization.authorize(captured, perBarcode());
        jdbc.update("UPDATE " + SCHEMA + "transaction SET status = 'CAPTURED' WHERE id = ?", captured.id());
        var rejected = insertPayment("rejected", 100, 0);
        var rejectedEndpoint = endpoint(rejected, policy(1L));
        assertThrows(TransactionRejectedException.class,
                () -> authorize(rejectedEndpoint, rejected));
        var created = insertPayment("created-unallocated", 80, 0);
        var identified = insertPayment("identified-unallocated", 80, 0);
        var invoiced = insertPayment("invoiced-unallocated", 80, 0);
        jdbc.update("UPDATE " + SCHEMA + "transaction SET status = 'IDENTIFIED' WHERE id = ?", identified.id());
        jdbc.update("UPDATE " + SCHEMA + "transaction SET status = 'INVOICED' WHERE id = ?", invoiced.id());
        var createdEndpoint = cancelEndpoint(created);
        var identifiedEndpoint = cancelEndpoint(identified);
        var invoicedEndpoint = cancelEndpoint(invoiced);
        var capturedEndpoint = cancelEndpoint(captured);
        var rejectedCancellationEndpoint = cancelEndpoint(rejected);

        assertThrows(OperationNotAllowedException.class, () -> cancel(createdEndpoint, created));
        assertThrows(OperationNotAllowedException.class, () -> cancel(identifiedEndpoint, identified));
        assertThrows(OperationNotAllowedException.class, () -> cancel(invoicedEndpoint, invoiced));
        assertThrows(OperationNotAllowedException.class, () -> cancel(capturedEndpoint, captured));
        assertThrows(OperationNotAllowedException.class, () -> cancel(rejectedCancellationEndpoint, rejected));

        assertEquals(new BeneficiaryBudget(KEY, 100, 30, 1, 1, 200), budget());
        assertEquals("CREATED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, created.id()));
        assertEquals("IDENTIFIED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, identified.id()));
        assertEquals("INVOICED", jdbc.queryForObject(
                "SELECT status FROM " + SCHEMA + "transaction WHERE id = ?", String.class, invoiced.id()));
        assertEquals(0, allocations(rejected.id()));
        assertFalse(eventTypes(created.id()).contains("TRANSACTION_CANCELLED"));
        assertFalse(eventTypes(identified.id()).contains("TRANSACTION_CANCELLED"));
        assertFalse(eventTypes(invoiced.id()).contains("TRANSACTION_CANCELLED"));
        assertFalse(eventTypes(captured.id()).contains("TRANSACTION_CANCELLED"));
        assertFalse(eventTypes(rejected.id()).contains("TRANSACTION_CANCELLED"));
    }

    @Test
    void cancellationRechecksAStaleUnusedPaymentAndRollsBackWithTheOutbox() {
        var payment = insertPayment("stale", 80, 4);
        var independent = transaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var failure = new IllegalStateException("injected after cancellation flush");

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> cancelAndFailAfterFlush(payment, independent, failure)));

        assertEquals(SyncTrxStatus.AUTHORIZED, entityManager.find(Transaction.class, payment.id()).getStatus());
        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
        assertEquals(1, allocations(payment.id()));
    }

    private void cancelAndFailAfterFlush(ExpectedTransaction payment, TransactionTemplate independent,
                                         IllegalStateException failure) {
        transaction().executeWithoutResult(outer -> {
            var stale = entityManager.find(Transaction.class, payment.id());
            independent.executeWithoutResult(winner -> authorization.authorize(payment, perBarcode()));
            assertEquals(SyncTrxStatus.CREATED, stale.getStatus());
            barcodeCancellation.cancelPayment(payment.id(), payment.trxCode(),
                    locked -> assertEquals(SyncTrxStatus.AUTHORIZED, locked.getStatus()));
            entityManager.flush();
            assertEquals(new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0), budget());
            assertTrue(eventTypes(payment.id()).contains("TRANSACTION_CANCELLED"));
            throw failure;
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unmarkedAuthorizedBarcodeFailsClosedWithoutCalculatorFallback(boolean extended) {
        var created = insertPayment("unmarked", 80, 0);
        if (extended) {
            jdbc.update("UPDATE " + SCHEMA + "transaction SET \"extendedAuthorization\" = TRUE WHERE id = ?", created.id());
        }
        ExpectedTransaction payment = extended
                ? new ExpectedTransaction(created.id(), created.initiativeId(), created.trxCode(), created.userId(),
                        created.channel(), true, created.voucherCap())
                : created;
        authorization.authorize(payment, perBarcode());
        jdbc.update("DELETE FROM " + SCHEMA + "barcode_spend_allocation WHERE transaction_id = ?", payment.id());

        var calculator = mock(RewardCalculatorConnector.class);
        var cancellationEndpoint = cancelEndpoint(payment, calculator);
        var error = assertThrows(ClientExceptionWithBody.class, () -> cancel(cancellationEndpoint, payment));
        assertEquals("PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING", error.getCode());
        verifyNoInteractions(calculator);
        assertEquals(new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200), budget());
        assertEquals(List.of("TRANSACTION_AUTHORIZED", "TRANSACTION_CREATED"), eventTypes(payment.id()));
    }

    private CommonCancelServiceImpl cancelEndpoint(ExpectedTransaction payment) {
        return cancelEndpoint(payment, mock(RewardCalculatorConnector.class, invocation -> {
            throw new AssertionError("Unexpected Calculator call: " + invocation.getMethod().getName());
        }));
    }

    private CommonCancelServiceImpl cancelEndpoint(ExpectedTransaction payment, RewardCalculatorConnector calculator) {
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
                mock(BarCodeCreationServiceImpl.class, noExternalEffects), merchant, barcodeCancellation);
    }

    private void cancel(CommonCancelServiceImpl endpoint, ExpectedTransaction payment) {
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
                        "channel":"BARCODE","businessName":"Store","pointOfSaleType":"ONLINE",
                        "productType":"TV","familyId":"family","rewardCents":20,
                        "counterVersion":2,"extendedAuthorization":false,"additionalProperties":{"productType":"TV","productName":"Screen"},
                        "rejectionReasons":[],"initiativeRejectionReasons":{},
                        "rewards":{"initiative":{"initiativeId":"initiative","organizationId":"org",
                          "providedRewardCents":200,"accruedRewardCents":20,"capped":true,"dailyCapped":false,
                          "weeklyCapped":false,"monthlyCapped":false,"yearlyCapped":false,"refund":false,
                          "completeRefund":false,"counters":{"initiativeBudgetCents":100,"totalRewardCents":100,
                            "totalAmountCents":400,"trxNumber":2,"exhaustedBudget":true,"version":2,
                            "availableCents":0,"capturedCents":0,"releasedCents":0}}}
                    }'::jsonb
                    AND jsonb_exists_all(payload, ARRAY['eventId', 'occurredAt', 'trxDate', 'trxChargeDate', 'trxEndDate', 'updateDate'])
                    AND (payload->>'occurredAt')::timestamptz = occurred_at
                    AND payload->>'occurredAt' LIKE '%%Z'
                FROM %stransaction_outbox WHERE transaction_id = ? AND event_type = 'TRANSACTION_AUTHORIZED'
                """.formatted(SCHEMA), Boolean.class, id));
    }

    private BarCodeAuthPaymentServiceImpl endpoint(ExpectedTransaction payment, BarcodeRewardPolicy policy) {
        return endpoint(payment, policy, mock(CommonAuthServiceImpl.class));
    }

    private BarCodeAuthPaymentServiceImpl endpoint(ExpectedTransaction payment, BarcodeRewardPolicy policy,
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
        var inputs = new BarcodeBudgetService(new BarcodeBudgetPolicyService(policyRepository), budgets);
        var validation = new BarCodeAdditionalPropertiesValidationResolver(
                List.of(new NoOpBarCodeAdditionalPropertiesValidationStrategy()), new BarCodeAdditionalPropertiesValidationProperties());
        return new BarCodeAuthPaymentServiceImpl(scan, merchant, commonAuth, null, validation, inputs, authorization, audit);
    }

    private AuthPaymentDTO authorize(BarCodeAuthPaymentServiceImpl service, ExpectedTransaction attempt) {
        return service.authPayment("initiative", attempt.trxCode(), AuthBarCodePaymentDTO.builder()
                .amountCents(200L).additionalProperties(PROPERTIES).build(), "merchant", "pos", "acquirer");
    }

    private ExpectedTransaction insertPayment(String id, long cap, long revision) {
        jdbc.update("""
                INSERT INTO %stransaction (id, "trxCode", "initiativeId", "userId", "operationType", status, "trxDate",
                    "trxEndDate", "amountCents", "voucherAmountCents", "extendedAuthorization", channel, "transactionRevision")
                VALUES (?, ?, 'initiative', 'user', '00', 'CREATED', now(), now() + interval '10 minutes', 0, ?, false, 'BARCODE', ?)
                """.formatted(SCHEMA), id, id, cap, revision);
        return new ExpectedTransaction(id, "initiative", id, "user", "BARCODE", false, cap);
    }

    private static BarcodeRewardPolicy policy(Long maxAuthorizations) {
        return new BarcodeRewardPolicy(SNAPSHOT, NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.valueOf(100), null, maxAuthorizations, "org");
    }

    private static Preparation perBarcode() {
        return preparation(policy(null));
    }

    private static Preparation preparation(BarcodeRewardPolicy policy) {
        var pos = PointOfSaleDTO.builder().type(PointOfSaleTypeEnum.ONLINE).businessName("Store").build();
        return new Preparation(policy, KEY, 200L, null, "merchant", "pos", null, pos, "family", PROPERTIES);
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
            BarcodeAuthorizationTransaction.class, BarcodeCancellationTransaction.class})
    static class Config {
        @Bean
        BarCodeCreationServiceImpl barCodeCreationService() {
            return mock(BarCodeCreationServiceImpl.class);
        }

        @Bean
        TransactionRepository transactionRepositoryForCancellation() {
            return mock(TransactionRepository.class);
        }

        @Bean
        DataSource dataSource() {
            return migratedDataSource(POSTGRES);
        }

        static DataSource migratedDataSource(PostgreSQLContainer postgres) {
            var ds = new PGSimpleDataSource();
            ds.setURL(postgres.getJdbcUrl());
            ds.setUser(postgres.getUsername());
            ds.setPassword(postgres.getPassword());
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
