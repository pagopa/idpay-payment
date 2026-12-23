package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
class BarcodeCaptureTransaction {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");

    private final BarcodeAuthorizationTransaction payments;
    private final BarcodeSpendAllocationRepository allocations;
    private final BeneficiaryBudgetRepository budgets;
    private final TransactionRepository transactionRepository;

    /**
     * Captures an authorized barcode and updates its beneficiary budget atomically.
     *
     * @param validate checks status and context again on the locked payment
     * @param maxAuthorizations purchases allowed on the budget, or {@code null} when unlimited
     */
    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public Transaction capturePayment(String id, String trxCode, Consumer<Transaction> validate, Long maxAuthorizations) {
        Transaction payment = payments.lockPayment(id, trxCode);
        validate.accept(payment);
        var allocation = allocations.findByTransactionId(id).orElseThrow(BarcodeBudgetService::missingAllocation);

        // Authorization locks payment then budget: deleting vouchers after the budget lock could deadlock with it.
        if (maxAuthorizations != null && maxAuthorizations == 1) {
            deleteUnusedVouchers(payment);
        }

        var budget = budgets.findByKeyForUpdate(allocation.key()).orElseThrow(BarcodeBudgetService::missingBudget);
        var committed = budgets.applyCapture(budget, allocation.allocatedCents(),
                centsToRelease(budget, allocation.allocatedCents(), maxAuthorizations));

        var reward = payment.getRewards().get(payment.getInitiativeId()).toBuilder()
                .counters(BarcodeAuthorizationTransaction.budgetCounters(committed)).build();
        payment.setRewards(Map.of(payment.getInitiativeId(), reward));
        payment.setCounterVersion(committed.budgetVersion());
        LocalDateTime now = LocalDateTime.now(ROME);
        payment.setStatus(SyncTrxStatus.CAPTURED);
        payment.setElaborationDateTime(now);
        payment.setUpdateDate(now);
        payment.incrementTransactionRevision();
        return payment;
    }

    /** The unspent budget is released only when the purchase limit is reached and no authorization is pending. */
    private static long centsToRelease(BeneficiaryBudget budget, long capturedCents, Long maxAuthorizations) {
        boolean limitReached = maxAuthorizations != null && budget.transactionCount() >= maxAuthorizations;
        boolean allCaptured = budget.capturedSpendCents() + capturedCents == budget.allocatedSpendCents();
        return limitReached && allCaptured ? budget.availableCents() : 0;
    }

    private void deleteUnusedVouchers(Transaction payment) {
        int deleted = transactionRepository.deleteCreatedVouchersOfOtherType(
                payment.getUserId(), payment.getInitiativeId(), payment.getExtendedAuthorization());
        if (deleted > 0) {
            log.info("[CAPTURE_PAYMENT] Removed {} unused {} voucher(s) for user={} initiative={}", deleted,
                    Boolean.TRUE.equals(payment.getExtendedAuthorization()) ? "APP" : "WEB",
                    payment.getUserId(), payment.getInitiativeId());
        }
    }
}
