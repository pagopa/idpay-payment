package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository.Allocation;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.TRANSACTION_CONFLICT;

@Service
@RequiredArgsConstructor
public class ReversalBudgetService {

    private final BeneficiaryBudgetRepository budgets;
    private final BarcodeSpendAllocationRepository allocations;

    @Transactional(propagation = Propagation.MANDATORY)
    public Reward reconcile(ReversalExecutionCommand command) {
        Transaction transaction = command.transaction();
        Reward original = transaction.getRewards() == null ? null : transaction.getRewards().get(transaction.getInitiativeId());
        if (original == null) {
            throw conflict("Transaction reward is missing");
        }
        Reward updatedReward = new Reward(original.getInitiativeId(), original.getOrganizationId(),
                original.getProvidedRewardCents(), command.netRewardCents(), original.isCapped(), true);
        updatedReward.setCompleteRefund(command.netRewardCents() == 0);
        if (command.destination() == ReversalDestination.INITIATIVE) {
            closeOneShotBudget(transaction);
            updatedReward.setCounters(original.getCounters());
            return updatedReward;
        }

        Allocation allocation = allocations.findByTransactionId(transaction.getId())
                .orElseThrow(() -> conflict("Barcode budget allocation is missing"));
        BeneficiaryBudgetKey expectedKey = BeneficiaryBudgetKey.resolve(transaction.getInitiativeId(),
                BeneficiaryBudgetKey.BeneficiaryType.PF, transaction.getUserId(), null);
        if (!expectedKey.equals(allocation.key()) || allocation.allocatedCents() != transaction.getRewardCents()) {
            throw conflict("Barcode allocation does not match the transaction reward");
        }
        BeneficiaryBudget locked = budgets.findByKeyForUpdate(allocation.key())
                .orElseThrow(() -> conflict("Beneficiary budget is missing"));
        boolean total = command.netRewardCents() == 0;
        long amountDelta = total ? allocation.amountDeltaCents() : command.reversalAmountCents();
        if (amountDelta > allocation.amountDeltaCents() || locked.allocatedSpendCents() < command.reversalAmountCents()
                || locked.totalAmountCents() < amountDelta || (total && locked.transactionCount() == 0)) {
            throw conflict("Insufficient recorded beneficiary allocation for reversal");
        }
        BeneficiaryBudget committed = total
                ? budgets.releaseAllocation(locked, command.reversalAmountCents(), amountDelta)
                : budgets.releasePartialAllocation(locked, command.reversalAmountCents(), amountDelta);
        allocations.reduceAllocation(transaction.getId(), allocation, command.reversalAmountCents(), amountDelta);
        updatedReward.setCounters(RewardCounters.builder()
                .initiativeBudgetCents(committed.initialAmountCents())
                .totalRewardCents(committed.allocatedSpendCents())
                .totalAmountCents(committed.totalAmountCents())
                .trxNumber(committed.transactionCount())
                .version(committed.budgetVersion())
                .exhaustedBudget(committed.allocatedSpendCents() == committed.initialAmountCents())
                .build());
        return updatedReward;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void closeOneShotBudget(Transaction transaction) {
        allocations.findByTransactionId(transaction.getId()).ifPresent(allocation -> {
            BeneficiaryBudgetKey expectedKey = BeneficiaryBudgetKey.resolve(transaction.getInitiativeId(),
                    allocation.key().beneficiaryType(), transaction.getUserId(), transaction.getFamilyId());
            if (!expectedKey.equals(allocation.key()) || !Long.valueOf(allocation.allocatedCents()).equals(transaction.getRewardCents())) {
                throw conflict("Barcode allocation does not match the one-shot transaction");
            }
            BeneficiaryBudget locked = budgets.findByKeyForUpdate(allocation.key())
                    .orElseThrow(() -> conflict("Beneficiary budget is missing"));
            if (locked.transactionCount() != 1 || locked.allocatedSpendCents() != allocation.allocatedCents()
                    || locked.totalAmountCents() != allocation.amountDeltaCents()) {
                throw conflict("One-shot beneficiary budget does not match the recorded allocation");
            }
            budgets.closeForReinitialization(locked);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean hasRecordedAllocation(String transactionId) {
        return allocations.findByTransactionId(transactionId).isPresent();
    }

    private TransactionConflictException conflict(String message) {
        return new TransactionConflictException(TRANSACTION_CONFLICT, message);
    }
}
