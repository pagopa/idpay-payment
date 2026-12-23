package it.gov.pagopa.payment.repository;

import it.gov.pagopa.common.config.JsonConfig;
import it.gov.pagopa.payment.connector.event.trx.RewardTransactionMapper;
import it.gov.pagopa.payment.connector.event.trx.ReversalEventPayloadMapper;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import it.gov.pagopa.payment.model.InvoiceData;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = InvoiceTransactionRepositoryImplTest.TestConfig.class)
class InvoiceTransactionRepositoryImplTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @jakarta.annotation.Resource
    private InvoiceTransactionRepository invoiceTransactionRepository;
    @jakarta.annotation.Resource
    private ReversalTransactionRepository reversalTransactionRepository;

    @jakarta.annotation.Resource
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.update("DELETE FROM \"idpay-pagamenti\".transaction_outbox");
        jdbcTemplate.update("DELETE FROM \"idpay-pagamenti\".transaction");
    }

    @Test
    void shouldPersistPartialAndSubsequentTotalWithoutCreditNote() {
        insertTransaction("trx-reversal", SyncTrxStatus.CAPTURED, 0, "user-1");
        jdbcTemplate.update("UPDATE \"idpay-pagamenti\".transaction SET \"rewardCents\" = 100 WHERE id = 'trx-reversal'");
        Reward partialReward = new Reward("initiative-1", "organization", 60L);
        partialReward.setCounters(RewardCounters.builder().version(1L).totalRewardCents(60L).build());
        PartialReversalCommand partial = new PartialReversalCommand("trx-reversal", "initiative-1", "merchant-1",
                SyncTrxStatus.CAPTURED, 0L, 100L, 40L, null, partialReward, LocalDateTime.now());

        Transaction updated = reversalTransactionRepository.updatePartialReversalAndCreateEvent(partial);
        assertEquals(40L, updated.getPartialReversalAmountCents());
        assertEquals(60L, updated.getRewardCents());
        assertNull(updated.getCreditNoteData());
        assertEquals(1, eventCount("trx-reversal", 1L, "TRANSACTION_PARTIAL_REVERSAL"));
        assertThrows(TransactionConflictException.class, () -> reversalTransactionRepository.updatePartialReversalAndCreateEvent(partial));

        Reward totalReward = new Reward("initiative-1", "organization", 0L);
        totalReward.setCounters(RewardCounters.builder().version(2L).totalRewardCents(0L).build());
        Transaction refunded = reversalTransactionRepository.updateTotalReversalAndCreateEvent(new TotalReversalCommand(
                "trx-reversal", "initiative-1", "merchant-1", SyncTrxStatus.CAPTURED, 1L, 60L,
                ReversalDestination.CITIZEN, null, totalReward, LocalDateTime.now()));
        assertEquals(SyncTrxStatus.REFUNDED, refunded.getStatus());
        assertEquals(40L, refunded.getPartialReversalAmountCents());
        assertEquals(0L, refunded.getRewardCents());
        assertEquals(1, eventCount("trx-reversal", 2L, "TRANSACTION_REFUNDED"));
    }

    @Test
    void shouldCreateTypedInitialAndReplacementEvents() {
        insertTransaction("trx-invoice", SyncTrxStatus.CAPTURED, 0, "user-1");

        Transaction invoiced = invoiceTransactionRepository.updateInvoiceAndCreateEvent(command(
                "trx-invoice", SyncTrxStatus.CAPTURED, 0,
                TransactionEventType.TRANSACTION_INVOICED, "invoice-1.pdf"));
        Transaction replaced = invoiceTransactionRepository.updateInvoiceAndCreateEvent(command(
                "trx-invoice", SyncTrxStatus.INVOICED, 1,
                TransactionEventType.TRANSACTION_INVOICE_REPLACED, "invoice-2.pdf"));

        assertEquals(1L, invoiced.getTransactionRevision());
        assertEquals(2L, replaced.getTransactionRevision());
        assertEquals(1, eventCount("trx-invoice", 1, "TRANSACTION_INVOICED"));
        assertEquals(1, eventCount("trx-invoice", 2, "TRANSACTION_INVOICE_REPLACED"));
        assertEquals("00", jdbcTemplate.queryForObject("""
                SELECT payload ->> 'operationType'
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = 'trx-invoice'
                  AND transaction_revision = 2
                """, String.class));
        assertEquals("invoice-2.pdf", jdbcTemplate.queryForObject("""
                SELECT payload -> 'invoiceData' ->> 'filename'
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = 'trx-invoice'
                  AND transaction_revision = 2
                """, String.class));
        assertEventTimestampsAligned("trx-invoice", 1);
        assertEventTimestampsAligned("trx-invoice", 2);
    }

    @Test
    void shouldReplaceRewardedTransactionAsInvoiced() {
        insertTransaction("trx-rewarded", SyncTrxStatus.REWARDED, 8, "user-1");

        Transaction updated = invoiceTransactionRepository.updateInvoiceAndCreateEvent(command(
                "trx-rewarded", SyncTrxStatus.REWARDED, 8,
                TransactionEventType.TRANSACTION_INVOICE_REPLACED, "invoice-9.pdf"));

        assertEquals(SyncTrxStatus.INVOICED, updated.getStatus());
        assertEquals(9L, updated.getTransactionRevision());
        assertEquals(1, eventCount("trx-rewarded", 9, "TRANSACTION_INVOICE_REPLACED"));
    }

    @Test
    void shouldUpdateStatusOnlyAndCreateTypedEvent() {
        insertTransaction("trx-status-sync", SyncTrxStatus.REWARDED, 0, "user-1");

        Transaction updated = invoiceTransactionRepository.updateStatusAndCreateEvent(
                "trx-status-sync",
                SyncTrxStatus.INVOICED,
                TransactionEventType.TRANSACTION_INVOICE_REPLACED,
                LocalDateTime.now());

        assertNotNull(updated);
        assertEquals(SyncTrxStatus.INVOICED, updated.getStatus());
        assertEquals(1L, updated.getTransactionRevision());
        assertEquals(1, eventCount("trx-status-sync", 1, "TRANSACTION_INVOICE_REPLACED"));
        // Status-only path must not touch the invoice payload of the transaction.
        assertEquals("old.pdf", jdbcTemplate.queryForObject("""
                SELECT "invoiceData" ->> 'filename'
                FROM "idpay-pagamenti".transaction
                WHERE id = 'trx-status-sync'
                """, String.class));
        assertEventTimestampsAligned("trx-status-sync", 1);
    }

    @Test
    void shouldReturnNullAndEmitNoEventWhenIdMissing() {
        Transaction updated = invoiceTransactionRepository.updateStatusAndCreateEvent(
                "trx-unknown",
                SyncTrxStatus.INVOICED,
                TransactionEventType.TRANSACTION_INVOICE_REPLACED,
                LocalDateTime.now());

        assertNull(updated);
        assertEquals(0, jdbcTemplate.queryForObject("""
                SELECT count(*)
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = 'trx-unknown'
                """, Integer.class));
    }

    @Test
    void shouldRejectStaleAndConcurrentRevisions() throws Exception {
        insertTransaction("trx-concurrent", SyncTrxStatus.INVOICED, 5, "user-1");
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> executeReplacement(start, "invoice-a.pdf"));
            Future<Boolean> second = executor.submit(() -> executeReplacement(start, "invoice-b.pdf"));
            start.countDown();

            assertEquals(List.of(false, true), List.of(first.get(), second.get()).stream().sorted().toList());
        }

        assertEquals(1, eventCount("trx-concurrent", 6, "TRANSACTION_INVOICE_REPLACED"));
        assertEquals(6L, jdbcTemplate.queryForObject("""
                SELECT "transactionRevision"
                FROM "idpay-pagamenti".transaction
                WHERE id = 'trx-concurrent'
                """, Long.class));
    }

    @Test
    void shouldRollbackTransactionUpdateWhenOutboxInsertFails() {
        insertTransaction("trx-rollback", SyncTrxStatus.INVOICED, 2, "user-1");
        jdbcTemplate.update("""
                UPDATE "idpay-pagamenti".transaction
                SET "userId" = NULL
                WHERE id = 'trx-rollback'
                """);
        jdbcTemplate.update("""
                DELETE FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = 'trx-rollback'
                """);

        InvoiceTransactionCommand command = command(
                "trx-rollback", SyncTrxStatus.INVOICED, 2,
                TransactionEventType.TRANSACTION_INVOICE_REPLACED, "invoice-3.pdf");

        assertThrows(ConstraintViolationException.class, () ->
                invoiceTransactionRepository.updateInvoiceAndCreateEvent(command));

        assertEquals(2L, jdbcTemplate.queryForObject("""
                SELECT "transactionRevision"
                FROM "idpay-pagamenti".transaction
                WHERE id = 'trx-rollback'
                """, Long.class));
        assertEquals(0, eventCount("trx-rollback", 3, "TRANSACTION_INVOICE_REPLACED"));
    }

    private boolean executeReplacement(CountDownLatch start, String filename) throws InterruptedException {
        start.await();
        try {
            invoiceTransactionRepository.updateInvoiceAndCreateEvent(command(
                    "trx-concurrent", SyncTrxStatus.INVOICED, 5,
                    TransactionEventType.TRANSACTION_INVOICE_REPLACED, filename));
            return true;
        } catch (TransactionConflictException _) {
            return false;
        }
    }

    private InvoiceTransactionCommand command(
            String transactionId,
            SyncTrxStatus expectedStatus,
            long expectedRevision,
            TransactionEventType eventType,
            String filename) {
        return new InvoiceTransactionCommand(
                transactionId,
                "initiative-1",
                "merchant-1",
                expectedStatus,
                expectedRevision,
                InvoiceData.builder().filename(filename).docNumber("DOC").build(),
                LocalDateTime.now(),
                "franchise",
                "PHYSICAL",
                "business",
                "fiscal-code",
                eventType);
    }

    private void insertTransaction(
            String transactionId,
            SyncTrxStatus status,
            long revision,
            String userId) {
        jdbcTemplate.update("""
                INSERT INTO "idpay-pagamenti".transaction (
                    id, "trxCode", "operationType", status, "trxDate", "userId",
                    "merchantId", "pointOfSaleId", "initiativeId", initiatives,
                    "amountCents", "transactionRevision", "invoiceData",
                    "additionalProperties"
                ) VALUES (?, ?, '00', ?, now(), ?, 'merchant-1', 'pos-1',
                    'initiative-1', '["initiative-1"]', 100, ?, ?::jsonb,
                    '{"productName":"product-1"}')
                """,
                transactionId,
                "code-" + transactionId,
                status.name(),
                userId,
                revision,
                status == SyncTrxStatus.CAPTURED
                        ? null
                        : "{\"filename\":\"old.pdf\",\"docNumber\":\"OLD\"}");
    }

    private int eventCount(String transactionId, long revision, String eventType) {
        return jdbcTemplate.queryForObject("""
                SELECT count(*)
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = ?
                  AND transaction_revision = ?
                  AND event_type = ?
                """, Integer.class, transactionId, revision, eventType);
    }

    private void assertEventTimestampsAligned(String transactionId, long revision) {
        OffsetDateTime createdAt = jdbcTemplate.queryForObject("""
                SELECT created_at
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = ?
                  AND transaction_revision = ?
                """, OffsetDateTime.class, transactionId, revision);
        OffsetDateTime occurredAt = jdbcTemplate.queryForObject("""
                SELECT occurred_at
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = ?
                  AND transaction_revision = ?
                """, OffsetDateTime.class, transactionId, revision);
        OffsetDateTime payloadOccurredAt = OffsetDateTime.parse(jdbcTemplate.queryForObject("""
                SELECT payload ->> 'occurredAt'
                FROM "idpay-pagamenti".transaction_outbox
                WHERE transaction_id = ?
                  AND transaction_revision = ?
                """, String.class, transactionId, revision));

        assertNotNull(createdAt);
        assertNotNull(occurredAt);
        assertEquals(payloadOccurredAt.toInstant(), createdAt.toInstant());
        assertEquals(payloadOccurredAt.toInstant(), occurredAt.toInstant());
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = TransactionRepository.class)
    @Import({InvoiceTransactionRepositoryImpl.class, ReversalTransactionRepositoryImpl.class,
            ReversalEventPayloadMapper.class, RewardTransactionMapper.class, JsonConfig.class})
    static class TestConfig {

        @Bean
        DataSource dataSource() {
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(POSTGRES.getJdbcUrl());
            dataSource.setUser(POSTGRES.getUsername());
            dataSource.setPassword(POSTGRES.getPassword());
            dataSource.setOptions("-c TimeZone=Europe/Rome");
            return dataSource;
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource dataSource) {
            return Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .defaultSchema("idpay-pagamenti")
                    .schemas("idpay-pagamenti")
                    .load();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(
                DataSource dataSource,
                Flyway flyway) {
            LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(Transaction.class.getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
                    "hibernate.default_schema", "idpay-pagamenti",
                    "hibernate.physical_naming_strategy",
                    "org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl"));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
