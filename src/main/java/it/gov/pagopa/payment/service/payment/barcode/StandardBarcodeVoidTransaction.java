package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.Owner;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository.Allocation;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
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
public class StandardBarcodeVoidTransaction {

    private final StandardBarcodeAuthorizationTransaction payments;
    private final BarcodeSpendAllocationRepository allocations;
    private final BeneficiaryBudgetRepository budgets;
    private final BarcodeBudgetOwnershipProperties ownership;

    public static boolean isStandardBarcode(Transaction payment) {
        return TRX_CHANNEL_BARCODE.equals(payment.getChannel()) && Boolean.FALSE.equals(payment.getExtendedAuthorization());
    }

    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public Transaction voidPayment(String id, String trxCode, Consumer<Transaction> validateContext) {
        Transaction payment = payments.lockPayment(id, trxCode);
        validateContext.accept(payment);
        if (!isStandardBarcode(payment)) {
            throw notDeletable(id);
        }
        switch (payment.getStatus()) {
            case CREATED, IDENTIFIED -> { }
            case INVOICED -> { return payment; }
            case AUTHORIZED -> {
                var allocation = allocations.findByTransactionId(id);
                if (allocation.isEmpty()) {
                    var initiative = ownership.initiatives().get(payment.getInitiativeId());
                    if (ownership.enabled() && (initiative == null || initiative.owner() != Owner.CALCULATOR)) {
                        throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING",
                                "Cannot determine the budget authority for this authorized standard barcode");
                    }
                    return payment;
                }
                release(payment, allocation.orElseThrow());
            }
            case null, default -> throw notDeletable(id);
        }
        payment.setStatus(SyncTrxStatus.CANCELLED);
        payment.incrementTransactionRevision();
        return payment;
    }

    private void release(Transaction payment, Allocation allocation) {
        var budget = budgets.findByKeyForUpdate(allocation.key()).orElseThrow(StandardBarcodeBudgetService::missingBudget);
        var committed = budgets.releaseAllocation(budget, allocation.allocatedCents(), allocation.countDelta(),
                allocation.amountDeltaCents());
        long reversal = -allocation.allocatedCents();
        var originalReward = payment.getRewards().get(payment.getInitiativeId());
        var refund = new Reward(payment.getInitiativeId(), originalReward.getOrganizationId(), reversal, true);
        refund.setCompleteRefund(true);
        refund.setCounters(StandardBarcodeAuthorizationTransaction.budgetCounters(committed));
        payment.setRewards(Map.of(payment.getInitiativeId(), refund));
        payment.setRewardCents(reversal);
        payment.setCounterVersion(committed.budgetVersion());
        payment.setElaborationDateTime(LocalDateTime.now(ZoneId.of("Europe/Rome")));
    }

    public static OperationNotAllowedException notDeletable(String id) {
        return new OperationNotAllowedException(ExceptionCode.TRX_DELETE_NOT_ALLOWED,
                "Cannot cancel transaction with transactionId [%s]".formatted(id));
    }
}
