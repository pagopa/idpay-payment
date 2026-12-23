package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class BarcodeSpendAllocationRepository {

    private final JdbcClient jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Allocation> findByTransactionId(String transactionId) {
        return jdbc.sql("""
                SELECT initiative_id, beneficiary_type, beneficiary_id, allocated_cents, amount_delta_cents
                FROM "idpay-pagamenti".barcode_spend_allocation WHERE transaction_id = :id
                """)
                .param("id", transactionId)
                .query((rs, rowNum) -> new Allocation(new BeneficiaryBudgetKey(rs.getString("initiative_id"),
                        BeneficiaryType.valueOf(rs.getString("beneficiary_type")), rs.getString("beneficiary_id")),
                        rs.getLong("allocated_cents"), rs.getLong("amount_delta_cents")))
                .optional();
    }

    public record Allocation(BeneficiaryBudgetKey key, long allocatedCents, long amountDeltaCents) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void reduceAllocation(String transactionId, Allocation expected, long spendCents, long transactionAmountCents) {
        if (spendCents <= 0 || spendCents > expected.allocatedCents()
                || transactionAmountCents < 0 || transactionAmountCents > expected.amountDeltaCents()) {
            throw new IllegalArgumentException("Invalid barcode allocation reduction");
        }
        int updated = jdbc.sql("""
                UPDATE "idpay-pagamenti".barcode_spend_allocation
                SET allocated_cents = allocated_cents - :spend,
                    amount_delta_cents = amount_delta_cents - :amount
                WHERE transaction_id = :id AND allocated_cents = :expectedSpend
                  AND amount_delta_cents = :expectedAmount
                """)
                .param("id", transactionId)
                .param("spend", spendCents)
                .param("amount", transactionAmountCents)
                .param("expectedSpend", expected.allocatedCents())
                .param("expectedAmount", expected.amountDeltaCents())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Barcode allocation changed during reversal");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(String transactionId, BeneficiaryBudgetKey key, long allocatedCents,
                       long transactionAmountCents) {
        jdbc.sql("""
                INSERT INTO "idpay-pagamenti".barcode_spend_allocation
                    (transaction_id, initiative_id, beneficiary_type, beneficiary_id, allocated_cents,
                     amount_delta_cents)
                VALUES (:id, :initiative, :type, :beneficiary, :cents, :transactionAmountCents)
                """)
                .param("id", transactionId)
                .param("initiative", key.initiativeId())
                .param("type", key.beneficiaryType().name())
                .param("beneficiary", key.beneficiaryId())
                .param("cents", allocatedCents)
                .param("transactionAmountCents", transactionAmountCents)
                .update();
    }
}
