package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.exception.custom.BeneficiarySpendBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BeneficiarySpendBudget;
import it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class BeneficiarySpendBudgetRepositoryImpl implements BeneficiarySpendBudgetRepository {

    private static final String SELECT = """
            SELECT initial_amount_cents, allocated_spend_cents, trx_number, budget_version
            FROM "idpay-pagamenti".beneficiary_spend_budget
            WHERE initiative_id = :initiativeId
              AND beneficiary_type = :beneficiaryType
              AND beneficiary_id = :beneficiaryId
            """;

    private final JdbcClient jdbcClient;

    @Override
    public Optional<BeneficiarySpendBudget> findByKey(BeneficiarySpendBudgetKey key) {
        return find(key, SELECT);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BeneficiarySpendBudget> findByKeyForUpdate(BeneficiarySpendBudgetKey key) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalTransactionStateException("Budget locking requires a write transaction");
        }
        return find(key, SELECT + "FOR UPDATE");
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void initialize(BeneficiarySpendBudgetKey key, long initialAmountCents) {
        if (initialAmountCents < 0) {
            throw new IllegalArgumentException("initialAmountCents must be nonnegative");
        }

        int inserted = forKey("""
                INSERT INTO "idpay-pagamenti".beneficiary_spend_budget
                    (initiative_id, beneficiary_type, beneficiary_id, initial_amount_cents)
                VALUES (:initiativeId, :beneficiaryType, :beneficiaryId, :initialAmountCents)
                ON CONFLICT (initiative_id, beneficiary_type, beneficiary_id) DO NOTHING
                """, key).param("initialAmountCents", initialAmountCents).update();

        if (inserted == 0) {
            // A separate READ COMMITTED statement sees the concurrent insert after it commits.
            BeneficiarySpendBudget existing = findByKey(key).orElseThrow(
                    () -> new IllegalStateException("Existing beneficiary spend budget is missing after insert conflict"));
            if (existing.initialAmountCents() != initialAmountCents) {
                throw new BeneficiarySpendBudgetAmountConflictException();
            }
        }
    }

    private Optional<BeneficiarySpendBudget> find(BeneficiarySpendBudgetKey key, String sql) {
        return forKey(sql, key).query((rs, rowNum) -> new BeneficiarySpendBudget(
                key,
                rs.getLong("initial_amount_cents"),
                rs.getLong("allocated_spend_cents"),
                rs.getLong("trx_number"),
                rs.getLong("budget_version"))).optional();
    }

    private JdbcClient.StatementSpec forKey(String sql, BeneficiarySpendBudgetKey key) {
        return jdbcClient.sql(sql)
                .param("initiativeId", key.initiativeId())
                .param("beneficiaryType", key.beneficiaryType().name())
                .param("beneficiaryId", key.beneficiaryId());
    }
}
