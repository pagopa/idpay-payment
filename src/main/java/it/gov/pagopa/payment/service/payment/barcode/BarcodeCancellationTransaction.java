package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository.Allocation;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.Consumer;

import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;

@Service
@RequiredArgsConstructor
public class BarcodeCancellationTransaction {

    private final BarcodeAuthorizationTransaction payments;
    private final BarcodeSpendAllocationRepository allocations;
    private final BeneficiaryBudgetRepository budgets;
    private final BarCodeCreationServiceImpl barCodeCreationService;
    private final TransactionRepository transactionRepository;

    public static boolean isBarcode(Transaction payment) {
        return TRX_CHANNEL_BARCODE.equals(payment.getChannel());
    }

    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public Transaction cancelPayment(String id, String trxCode, Consumer<Transaction> validateContext) {
        Transaction payment = payments.lockPayment(id, trxCode);
        validateContext.accept(payment);
        if (!isBarcode(payment)) {
            throw notCancellable(id);
        }
        boolean wasAuthorized = payment.getStatus() == SyncTrxStatus.AUTHORIZED;
        boolean isReset = Boolean.TRUE.equals(payment.getExtendedAuthorization());
        switch (payment.getStatus()) {
            case CREATED, IDENTIFIED -> { }
            case INVOICED -> { return payment; }
            case AUTHORIZED -> {
                var allocation = allocations.findByTransactionId(id);
                if (allocation.isEmpty()) {
                    throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING",
                            "Cannot determine the budget authority for this authorized barcode");
                }
                release(payment, allocation.orElseThrow());
            }
            case null, default -> throw notCancellable(id);
        }
        payment.setStatus(SyncTrxStatus.CANCELLED);
        payment.incrementTransactionRevision();
        if (wasAuthorized && isReset) {
            Transaction newTransaction = barCodeCreationService.createExtendedTransactionPostDelete(
                    new TransactionBarCodeCreationRequest(payment.getInitiativeId(), payment.getVoucherAmountCents()),
                    payment.getChannel(), payment.getUserId(), payment.getTrxEndDate());
            newTransaction.setTrxCode(payment.getTrxCode());
            newTransaction.setTrxDate(payment.getTrxDate());
            transactionRepository.save(newTransaction);
        }
        return payment;
    }

    private void release(Transaction payment, Allocation allocation) {
        var budget = budgets.findByKeyForUpdate(allocation.key()).orElseThrow(BarcodeBudgetService::missingBudget);
        var committed = budgets.releaseAllocation(budget, allocation.allocatedCents(), allocation.amountDeltaCents());
        long reversal = -allocation.allocatedCents();
        var originalReward = payment.getRewards().get(payment.getInitiativeId());
        var refund = new Reward(payment.getInitiativeId(), originalReward.getOrganizationId(), reversal, true);
        refund.setCompleteRefund(true);
        refund.setCounters(BarcodeAuthorizationTransaction.budgetCounters(committed));
        payment.setRewards(Map.of(payment.getInitiativeId(), refund));
        payment.setRewardCents(reversal);
        payment.setCounterVersion(committed.budgetVersion());
        payment.setElaborationDateTime(LocalDateTime.now(ZoneId.of("Europe/Rome")));
    }

    public static OperationNotAllowedException notCancellable(String id) {
        return new OperationNotAllowedException(ExceptionCode.TRX_DELETE_NOT_ALLOWED,
                "Cannot cancel transaction with transactionId [%s]".formatted(id));
    }
}
