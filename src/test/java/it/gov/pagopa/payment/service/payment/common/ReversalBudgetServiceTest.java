package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.dto.RevertTransactionAuditDTO;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.InvoiceData;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository.Allocation;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReversalBudgetServiceTest {
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", BeneficiaryBudgetKey.BeneficiaryType.PF, "user");
    private static final Allocation ALLOCATION = new Allocation(KEY, 10000L, 10000L);
    private static final BeneficiaryBudget LOCKED = new BeneficiaryBudget(KEY, 50000L, 10000L, 1L, 3L, 10000L);

    @Mock private BeneficiaryBudgetRepository budgets;
    @Mock private BarcodeSpendAllocationRepository allocations;
    @InjectMocks private ReversalBudgetService service;

    @Test
    void partialRestoresSpendWithoutDecrementingTransactionCount() {
        when(allocations.findByTransactionId("trx")).thenReturn(Optional.of(ALLOCATION));
        when(budgets.findByKeyForUpdate(KEY)).thenReturn(Optional.of(LOCKED));
        when(budgets.releasePartialAllocation(LOCKED, 4000L, 4000L))
                .thenReturn(new BeneficiaryBudget(KEY, 50000L, 6000L, 1L, 4L, 6000L));

        Reward reward = service.reconcile(command(4000L, ReversalDestination.CITIZEN));

        assertEquals(6000L, reward.getAccruedRewardCents());
        assertEquals(6000L, reward.getCounters().getTotalRewardCents());
        assertEquals(1L, reward.getCounters().getTrxNumber());
        assertEquals(4L, reward.getCounters().getVersion());
        verify(allocations).reduceAllocation("trx", ALLOCATION, 4000L, 4000L);
        verify(budgets, never()).releaseAllocation(any(), anyLong(), anyLong());
    }

    @Test
    void totalCitizenRestoresRemainingAllocationAndCount() {
        when(allocations.findByTransactionId("trx")).thenReturn(Optional.of(ALLOCATION));
        when(budgets.findByKeyForUpdate(KEY)).thenReturn(Optional.of(LOCKED));
        when(budgets.releaseAllocation(LOCKED, 10000L, 10000L))
                .thenReturn(new BeneficiaryBudget(KEY, 50000L, 0L, 0L, 4L, 0L));

        Reward reward = service.reconcile(command(10000L, ReversalDestination.CITIZEN));

        assertEquals(0L, reward.getAccruedRewardCents());
        assertEquals(0L, reward.getCounters().getTotalRewardCents());
        assertEquals(0L, reward.getCounters().getTrxNumber());
        verify(allocations).reduceAllocation("trx", ALLOCATION, 10000L, 10000L);
    }

    @Test
    void initiativeDestinationDoesNotRestoreCitizenBudget() {
        Reward reward = service.reconcile(command(10000L, ReversalDestination.INITIATIVE));
        assertEquals(0L, reward.getAccruedRewardCents());
        verify(allocations).findByTransactionId("trx");
        verifyNoInteractions(budgets);
    }

    @Test
    void initiativeDestinationClosesOneShotBudgetWithoutRecreditingIt() {
        when(allocations.findByTransactionId("trx")).thenReturn(Optional.of(ALLOCATION));
        when(budgets.findByKeyForUpdate(KEY)).thenReturn(Optional.of(LOCKED));
        Reward reward = service.reconcile(command(10000L, ReversalDestination.INITIATIVE));
        assertEquals(0L, reward.getAccruedRewardCents());
        verify(budgets).closeForReinitialization(LOCKED);
        verify(budgets, never()).releaseAllocation(any(), anyLong(), anyLong());
        verify(allocations, never()).reduceAllocation(anyString(), any(), anyLong(), anyLong());
    }

    private ReversalExecutionCommand command(long amount, ReversalDestination destination) {
        long net = 10000L - amount;
        Transaction transaction = Transaction.builder().id("trx").initiativeId("initiative").userId("user")
                .merchantId("merchant").rewardCents(10000L).status(SyncTrxStatus.CAPTURED)
                .rewards(Map.of("initiative", new Reward("initiative", "org", 10000L))).build();
        return new ReversalExecutionCommand(transaction, 2L, SyncTrxStatus.CAPTURED, amount, net, destination,
                net == 0 ? SyncTrxStatus.REFUNDED : SyncTrxStatus.CAPTURED,
                net == 0 ? TransactionEventType.TRANSACTION_REFUNDED : TransactionEventType.TRANSACTION_PARTIAL_REVERSAL,
                InvoiceData.builder().filename("note.pdf").build(), new MockMultipartFile("note", new byte[0]),
                "note.pdf", new RevertTransactionAuditDTO("initiative", "trx", "code", "user", amount,
                    "note.pdf", "document", "merchant", "pos"), LocalDateTime.now());
    }
}
