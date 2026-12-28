package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class BeneficiaryBudgetRepositoryImpl implements BeneficiaryBudgetRepository {

    private static final String SELECT = """
            SELECT initial_amount_cents, allocated_spend_cents, transaction_count, budget_version, total_amount_cents,
                   captured_spend_cents, released_cents
            FROM "idpay-pagamenti".beneficiary_budget
            WHERE initiative_id = :initiativeId
              AND beneficiary_type = :beneficiaryType
              AND beneficiary_id = :beneficiaryId
            """;

    private final JdbcClient jdbcClient;

    @Override
    public Optional<BeneficiaryBudget> findByKey(BeneficiaryBudgetKey key) {
        return find(key, SELECT);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BeneficiaryBudget> findByKeyForUpdate(BeneficiaryBudgetKey key) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalTransactionStateException("Budget locking requires a write transaction");
        }
        return find(key, SELECT + "FOR UPDATE");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public BeneficiaryBudget applyAuthorization(BeneficiaryBudget locked, long spendCents,
                                                long transactionAmountCents) {
        if (spendCents < 0 || transactionAmountCents < 0) {
            throw new IllegalArgumentException("Invalid authorization budget delta");
        }
        return applyDelta(locked, spendCents, 1, transactionAmountCents);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public BeneficiaryBudget releaseAllocation(BeneficiaryBudget locked, long spendCents,
                                               long transactionAmountCents) {
        if (spendCents < 0 || transactionAmountCents < 0) {
            throw new IllegalArgumentException("Invalid allocation reversal delta");
        }
        return applyDelta(locked, -spendCents, -1, -transactionAmountCents);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public BeneficiaryBudget applyCapture(BeneficiaryBudget locked, long capturedCents, long releasedCents) {
        if (capturedCents < 0 || releasedCents < 0) {
            throw new IllegalArgumentException("Invalid capture budget delta");
        }
        var key = locked.key();
        return forKey("""
                UPDATE "idpay-pagamenti".beneficiary_budget
                SET captured_spend_cents = captured_spend_cents + :capturedCents,
                    released_cents = released_cents + :releasedCents,
                    budget_version = budget_version + 1
                WHERE initiative_id = :initiativeId
                  AND beneficiary_type = :beneficiaryType
                  AND beneficiary_id = :beneficiaryId
                  AND budget_version = :version
                RETURNING initial_amount_cents, allocated_spend_cents, transaction_count, budget_version, total_amount_cents,
                          captured_spend_cents, released_cents
                """, key)
                .param("capturedCents", capturedCents)
                .param("releasedCents", releasedCents)
                .param("version", locked.budgetVersion())
                .query((rs, rowNum) -> mapBudget(key, rs))
                .optional()
                .orElseThrow(() -> new IllegalStateException("Locked budget version changed"));
    }

    private BeneficiaryBudget applyDelta(BeneficiaryBudget locked, long spendCents,
                                         long countDelta, long transactionAmountCents) {
        var key = locked.key();
        return forKey("""
                UPDATE "idpay-pagamenti".beneficiary_budget
                SET allocated_spend_cents = allocated_spend_cents + :spendCents,
                    transaction_count = transaction_count + :countDelta,
                    total_amount_cents = total_amount_cents + :transactionAmountCents,
                    budget_version = budget_version + 1
                WHERE initiative_id = :initiativeId
                  AND beneficiary_type = :beneficiaryType
                  AND beneficiary_id = :beneficiaryId
                  AND budget_version = :version
                RETURNING initial_amount_cents, allocated_spend_cents, transaction_count, budget_version, total_amount_cents,
                          captured_spend_cents, released_cents
                """, key)
                .param("spendCents", spendCents)
                .param("countDelta", countDelta)
                .param("transactionAmountCents", transactionAmountCents)
                .param("version", locked.budgetVersion())
                .query((rs, rowNum) -> mapBudget(key, rs))
                .optional()
                .orElseThrow(() -> new IllegalStateException("Locked budget version changed"));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void initialize(BeneficiaryBudgetKey key, long initialAmountCents) {
        if (initialAmountCents < 0) {
            throw new IllegalArgumentException("initialAmountCents must be nonnegative");
        }

        int inserted = forKey("""
                INSERT INTO "idpay-pagamenti".beneficiary_budget
                    (initiative_id, beneficiary_type, beneficiary_id, initial_amount_cents)
                VALUES (:initiativeId, :beneficiaryType, :beneficiaryId, :initialAmountCents)
                ON CONFLICT (initiative_id, beneficiary_type, beneficiary_id) DO NOTHING
                """, key).param("initialAmountCents", initialAmountCents).update();

        if (inserted == 0) {
            // A separate READ COMMITTED statement sees the concurrent insert after it commits.
            BeneficiaryBudget existing = findByKey(key).orElseThrow(
                    () -> new IllegalStateException("Existing beneficiary budget is missing after insert conflict"));
            if (existing.initialAmountCents() != initialAmountCents) {
                throw new BeneficiaryBudgetAmountConflictException();
            }
        }
    }

    private Optional<BeneficiaryBudget> find(BeneficiaryBudgetKey key, String sql) {
        return forKey(sql, key).query((rs, rowNum) -> mapBudget(key, rs)).optional();
    }

    private static BeneficiaryBudget mapBudget(BeneficiaryBudgetKey key, ResultSet rs) throws SQLException {
        return new BeneficiaryBudget(
                key,
                rs.getLong("initial_amount_cents"),
                rs.getLong("allocated_spend_cents"),
                rs.getLong("transaction_count"),
                rs.getLong("budget_version"),
                rs.getLong("total_amount_cents"),
                rs.getLong("captured_spend_cents"),
                rs.getLong("released_cents"));
    }

    private JdbcClient.StatementSpec forKey(String sql, BeneficiaryBudgetKey key) {
        return jdbcClient.sql(sql)
                .param("initiativeId", key.initiativeId())
                .param("beneficiaryType", key.beneficiaryType().name())
                .param("beneficiaryId", key.beneficiaryId());
    }
}
