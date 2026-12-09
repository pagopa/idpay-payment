package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.BeneficiarySpendBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BeneficiarySpendBudget;
import it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey.BeneficiaryType.PF;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = BeneficiarySpendBudgetRepositoryImplTest.TestConfig.class)
class BeneficiarySpendBudgetRepositoryImplTest {

    private static final String TABLE = "\"idpay-pagamenti\".beneficiary_spend_budget";
    private static final BeneficiarySpendBudgetKey KEY = new BeneficiarySpendBudgetKey("initiative", NF, "id");

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private BeneficiarySpendBudgetRepository repository;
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
        var individual = new BeneficiarySpendBudgetKey("initiative", PF, "id");
        var otherInitiative = new BeneficiarySpendBudgetKey("other", NF, "id");
        assertTrue(repository.findByKey(KEY).isEmpty());
        transaction().executeWithoutResult(status -> assertTrue(repository.findByKeyForUpdate(KEY).isEmpty()));

        repository.initialize(KEY, 500);
        repository.initialize(individual, 900);
        repository.initialize(otherInitiative, 200);

        assertEquals(new BeneficiarySpendBudget(KEY, 500, 0, 0, 0), repository.findByKey(KEY).orElseThrow());
        assertEquals(900, repository.findByKey(individual).orElseThrow().initialAmountCents());
        assertEquals(200, repository.findByKey(otherInitiative).orElseThrow().initialAmountCents());
    }

    @Test
    void replayAndConflictingInitialAmountLeaveExistingStateUnchanged() {
        repository.initialize(KEY, 500);
        allocate();

        repository.initialize(KEY, 500);
        assertEquals(allocatedBudget(), repository.findByKey(KEY).orElseThrow());

        assertThrows(BeneficiarySpendBudgetAmountConflictException.class, () -> repository.initialize(KEY, 501));
        assertEquals(allocatedBudget(), repository.findByKey(KEY).orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(longs = {500, 501})
    void concurrentInitializationWaitsForWinnerWithoutOverwritingItsState(long contenderInitialAmountCents) throws Exception {
        var contenderPid = new CompletableFuture<Integer>();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var winner = transaction();
            var contender = winner.execute(status -> {
                repository.initialize(KEY, 500);
                var pending = executor.submit(() -> transaction().executeWithoutResult(other -> {
                    jdbc.execute("SET LOCAL lock_timeout = '15s'");
                    contenderPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    repository.initialize(KEY, contenderInitialAmountCents);
                }));

                assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                    int pid = contenderPid.get(5, TimeUnit.SECONDS);
                    while (!Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid))) {
                        Thread.sleep(20);
                    }
                });
                allocate();
                return pending;
            });

            if (contenderInitialAmountCents == 500) {
                contender.get(5, TimeUnit.SECONDS);
            } else {
                var failure = assertThrows(ExecutionException.class, () -> contender.get(5, TimeUnit.SECONDS));
                assertInstanceOf(BeneficiarySpendBudgetAmountConflictException.class, failure.getCause());
            }
            assertEquals(allocatedBudget(), repository.findByKey(KEY).orElseThrow());
        }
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

    private void allocate() {
        assertEquals(1, jdbc.update("UPDATE " + TABLE
                + " SET allocated_spend_cents = 125, trx_number = 2, budget_version = 3"));
    }

    private BeneficiarySpendBudget allocatedBudget() {
        return new BeneficiarySpendBudget(KEY, 500, 125, 2, 3);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import(BeneficiarySpendBudgetRepositoryImpl.class)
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
