package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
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
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = BeneficiaryBudgetRepositoryImplTest.TestConfig.class)
class BeneficiaryBudgetRepositoryImplTest {

    private static final String TABLE = "\"idpay-pagamenti\".beneficiary_budget";
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", NF, "id");

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private BeneficiaryBudgetRepository repository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void clearBudgets() {
        jdbc.update("DELETE FROM " + TABLE);
    }

    @Test
    void initializesBudgetsByFullKeyAndReturnsEmptyForMissingBudget() {
        var individual = new BeneficiaryBudgetKey("initiative", PF, "id");
        var otherInitiative = new BeneficiaryBudgetKey("other", NF, "id");
        assertTrue(repository.findByKey(KEY).isEmpty());
        transaction().executeWithoutResult(status -> assertTrue(repository.findByKeyForUpdate(KEY).isEmpty()));

        repository.initialize(KEY, 500);
        repository.initialize(individual, 900);
        repository.initialize(otherInitiative, 200);

        assertEquals(new BeneficiaryBudget(KEY, 500, 0, 0, 0), repository.findByKey(KEY).orElseThrow());
        assertEquals(900, repository.findByKey(individual).orElseThrow().initialAmountCents());
        assertEquals(200, repository.findByKey(otherInitiative).orElseThrow().initialAmountCents());
    }

    @Test
    void rejectsNegativeInitialAmountWithoutCreatingBudget() {
        var exception = assertThrows(IllegalArgumentException.class, () -> repository.initialize(KEY, -1));

        assertEquals("initialAmountCents must be nonnegative", exception.getMessage());
        assertTrue(repository.findByKey(KEY).isEmpty());
    }

    @Test
    void replayAndConflictingInitialAmountLeaveExistingStateUnchanged() {
        repository.initialize(KEY, 500);
        seedExistingSpend(KEY);

        repository.initialize(KEY, 500);
        assertEquals(allocatedBudget(), repository.findByKey(KEY).orElseThrow());

        assertThrows(BeneficiaryBudgetAmountConflictException.class, () -> repository.initialize(KEY, 501));
        assertEquals(allocatedBudget(), repository.findByKey(KEY).orElseThrow());
    }

    @Test
    void partialThenTotalReversalRestoresSpendAndUpdatesCountCorrectly() {
        repository.initialize(KEY, 50000);
        transaction().executeWithoutResult(status -> {
            BeneficiaryBudget initial = repository.findByKeyForUpdate(KEY).orElseThrow();
            BeneficiaryBudget authorized = repository.applyAuthorization(initial, 10000, 10000);
            BeneficiaryBudget partial = repository.releasePartialAllocation(authorized, 4000, 4000);
            assertEquals(new BeneficiaryBudget(KEY, 50000, 6000, 1, 2, 6000), partial);
            BeneficiaryBudget total = repository.releaseAllocation(partial, 6000, 6000);
            assertEquals(new BeneficiaryBudget(KEY, 50000, 0, 0, 3, 0), total);
        });
        assertEquals(new BeneficiaryBudget(KEY, 50000, 0, 0, 3, 0), repository.findByKey(KEY).orElseThrow());
    }

    @Test
    void reinitializesClosedOneShotBudgetOnlyForLaterEnrollmentAndKeepsVersionMonotonic() {
        repository.initialize(KEY, 50000);
        OffsetDateTime oldAttempt = jdbc.queryForObject("SELECT clock_timestamp() - interval '1 minute'", OffsetDateTime.class);
        transaction().executeWithoutResult(status -> {
            BeneficiaryBudget initial = repository.findByKeyForUpdate(KEY).orElseThrow();
            BeneficiaryBudget authorized = repository.applyAuthorization(initial, 10000, 20000);
            repository.closeForReinitialization(authorized);
        });
        repository.initialize(KEY, 50000, oldAttempt);
        assertThrows(it.gov.pagopa.payment.exception.custom.TransactionConflictException.class,
                () -> repository.initialize(KEY, 50000));
        assertEquals(new BeneficiaryBudget(KEY, 50000, 10000, 1, 2, 20000), repository.findByKey(KEY).orElseThrow());

        OffsetDateTime newAttempt = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        repository.initialize(KEY, 40000, newAttempt);
        assertThrows(BeneficiaryBudgetAmountConflictException.class, () -> repository.initialize(KEY, 50000, oldAttempt));
        assertEquals(new BeneficiaryBudget(KEY, 40000, 0, 0, 3, 0), repository.findByKey(KEY).orElseThrow());
        transaction().executeWithoutResult(status -> repository.applyAuthorization(repository.findByKeyForUpdate(KEY).orElseThrow(), 5000, 5000));
        repository.initialize(KEY, 40000, newAttempt);
        assertEquals(new BeneficiaryBudget(KEY, 40000, 5000, 1, 4, 5000), repository.findByKey(KEY).orElseThrow());
    }

    @Test
    void concurrentInitializationWithSameAmountCreatesOneBudget() throws Exception {
        var readCommitted = transaction();
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var lockObserver = new JdbcTemplate(jdbc.getDataSource());
        lockObserver.setQueryTimeout(2);
        var contenderPid = new CompletableFuture<Integer>();

        try (var executor = Executors.newSingleThreadExecutor()) {
            var contender = readCommitted.execute(status -> {
                repository.initialize(KEY, 500);
                int firstTransactionPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                var pending = executor.submit(() -> readCommitted.executeWithoutResult(other -> {
                    jdbc.execute("SET LOCAL statement_timeout = '10s'");
                    contenderPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    repository.initialize(KEY, 500);
                }));

                await("contender blocked by the first budget insert")
                        .atMost(Duration.ofSeconds(5))
                        .until(() -> {
                            if (pending.isDone()) {
                                pending.get();
                                fail("Contender finished before the first transaction committed");
                            }
                            return isBlockedBy(lockObserver, contenderPid.getNow(null), firstTransactionPid);
                        });
                return pending;
            });

            contender.get(5, TimeUnit.SECONDS);
        }

        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM " + TABLE, Long.class));
        assertEquals(new BeneficiaryBudget(KEY, 500, 0, 0, 0), repository.findByKey(KEY).orElseThrow());
    }

    @Test
    void lockingReadRequiresWriteTransactionAndDoesNotBlockPlainRead() {
        repository.initialize(KEY, 500);
        assertThrows(IllegalTransactionStateException.class, () -> repository.findByKeyForUpdate(KEY));
        var readOnly = transaction();
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class,
                () -> readOnly.executeWithoutResult(status -> repository.findByKeyForUpdate(KEY)));

        var separate = transaction();
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction().executeWithoutResult(status -> {
            var locked = repository.findByKeyForUpdate(KEY).orElseThrow();
            var failure = assertThrows(DataAccessException.class, () -> separate.executeWithoutResult(other -> {
                jdbc.execute("SET LOCAL lock_timeout = '200ms'");
                assertEquals(locked, repository.findByKey(KEY).orElseThrow());
                repository.findByKeyForUpdate(KEY);
            }));
            assertEquals("55P03", assertInstanceOf(SQLException.class, failure.getMostSpecificCause()).getSQLState());
        });
        separate.executeWithoutResult(status -> assertTrue(repository.findByKeyForUpdate(KEY).isPresent()));
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 501})
    void databaseRejectsAllocatedSpendOutsideInitialAmount(long spend) {
        repository.initialize(KEY, 500);
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE " + TABLE + " SET allocated_spend_cents = ?", spend));
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    private boolean isBlockedBy(JdbcTemplate observer, Integer contenderPid, int blockerPid) {
        return contenderPid != null && Boolean.TRUE.equals(observer.queryForObject(
                "SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, blockerPid, contenderPid));
    }

    private void seedExistingSpend(BeneficiaryBudgetKey key) {
        assertEquals(1, jdbc.update("UPDATE " + TABLE + """
                 SET allocated_spend_cents = 125, transaction_count = 2, budget_version = 3
                 WHERE initiative_id = ? AND beneficiary_type = ? AND beneficiary_id = ?
                """, key.initiativeId(), key.beneficiaryType().name(), key.beneficiaryId()));
    }

    private BeneficiaryBudget allocatedBudget() {
        return new BeneficiaryBudget(KEY, 500, 125, 2, 3);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import(BeneficiaryBudgetRepositoryImpl.class)
    static class TestConfig {

        @Bean
        DataSource dataSource() {
            var dataSource = new PGSimpleDataSource();
            dataSource.setURL(POSTGRES.getJdbcUrl());
            dataSource.setUser(POSTGRES.getUsername());
            dataSource.setPassword(POSTGRES.getPassword());
            Flyway.configure().dataSource(dataSource).load().migrate();
            return dataSource;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(Transaction.class.getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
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

        @Bean
        JdbcClient jdbcClient(JdbcTemplate jdbcTemplate) {
            return JdbcClient.create(jdbcTemplate);
        }
    }
}
