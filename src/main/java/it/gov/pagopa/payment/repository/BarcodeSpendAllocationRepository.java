package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class BarcodeSpendAllocationRepository {

    private final JdbcClient jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(String transactionId, BeneficiaryBudgetKey key, long allocatedCents,
                       int countDelta, long amountDeltaCents) {
        jdbc.sql("""
                INSERT INTO "idpay-pagamenti".barcode_spend_allocation
                    (transaction_id, initiative_id, beneficiary_type, beneficiary_id, allocated_cents,
                     count_delta, amount_delta_cents)
                VALUES (:id, :initiative, :type, :beneficiary, :cents, :count, :amount)
                """)
                .param("id", transactionId)
                .param("initiative", key.initiativeId())
                .param("type", key.beneficiaryType().name())
                .param("beneficiary", key.beneficiaryId())
                .param("cents", allocatedCents)
                .param("count", countDelta)
                .param("amount", amountDeltaCents)
                .update();
    }
}
