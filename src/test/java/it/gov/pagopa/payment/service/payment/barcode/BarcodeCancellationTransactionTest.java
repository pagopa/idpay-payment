package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.TRX_DELETE_NOT_ALLOWED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BarcodeCancellationTransactionTest {

    private static final String PAYMENT_ID = "payment";
    private static final String TRX_CODE = "barcode-code";
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey("initiative", NF, "family");

    @Mock private BarcodeAuthorizationTransaction payments;
    @Mock private BarcodeSpendAllocationRepository allocations;
    @Mock private BeneficiaryBudgetRepository budgets;
    @Mock private BarCodeCreationServiceImpl barCodeCreationService;
    @Mock private TransactionRepository transactionRepository;
    @InjectMocks private BarcodeCancellationTransaction barcodeCancellation;

    @Test
    void extendedBarcodeCancellationReversesAllocationAndReissuesTheSameBarcode() {
        var payment = extendedAuthorizedPayment();
        var trxDate = payment.getTrxDate();
        var trxEndDate = payment.getTrxEndDate();
        var lockedBudget = new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200);
        var releasedBudget = new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0);
        var allocation = new BarcodeSpendAllocationRepository.Allocation(KEY, 80, 200);
        var replacement = Transaction.builder().id("replacement").extendedAuthorization(true)
                .trxEndDate(trxEndDate).build();
        when(payments.lockPayment(PAYMENT_ID, TRX_CODE)).thenReturn(payment);
        when(allocations.findByTransactionId(PAYMENT_ID)).thenReturn(Optional.of(allocation));
        when(budgets.findByKeyForUpdate(KEY)).thenReturn(Optional.of(lockedBudget));
        when(budgets.releaseAllocation(lockedBudget, 80, 200)).thenReturn(releasedBudget);
        when(barCodeCreationService.recreateExtendedTransactionPostDelete(payment)).thenReturn(replacement);

        var result = barcodeCancellation.cancelPayment(PAYMENT_ID, TRX_CODE, ignored -> { });

        assertSame(payment, result);
        assertEquals(SyncTrxStatus.CANCELLED, payment.getStatus());
        assertEquals(3L, payment.getTransactionRevision());
        assertEquals(-80L, payment.getRewardCents());
        assertEquals(2L, payment.getCounterVersion());
        assertEquals(TRX_CODE, replacement.getTrxCode());
        assertEquals(trxDate, replacement.getTrxDate());
        assertEquals(trxEndDate, replacement.getTrxEndDate());
        verify(barCodeCreationService).recreateExtendedTransactionPostDelete(payment);
        verify(transactionRepository).save(replacement);
    }

    @Test
    void expiredExtendedBarcodeCanBeCancelledWithoutReissue() {
        var payment = extendedAuthorizedPayment();
        payment.setTrxEndDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")).minusSeconds(1));
        var lockedBudget = new BeneficiaryBudget(KEY, 100, 80, 1, 1, 200);
        var releasedBudget = new BeneficiaryBudget(KEY, 100, 0, 0, 2, 0);
        var allocation = new BarcodeSpendAllocationRepository.Allocation(KEY, 80, 200);
        when(payments.lockPayment(PAYMENT_ID, TRX_CODE)).thenReturn(payment);
        when(allocations.findByTransactionId(PAYMENT_ID)).thenReturn(Optional.of(allocation));
        when(budgets.findByKeyForUpdate(KEY)).thenReturn(Optional.of(lockedBudget));
        when(budgets.releaseAllocation(lockedBudget, 80, 200)).thenReturn(releasedBudget);

        var result = barcodeCancellation.cancelPayment(PAYMENT_ID, TRX_CODE, ignored -> { });

        assertSame(payment, result);
        assertEquals(SyncTrxStatus.CANCELLED, payment.getStatus());
        assertEquals(-80L, payment.getRewardCents());
        verify(budgets).releaseAllocation(lockedBudget, 80, 200);
        verifyNoInteractions(barCodeCreationService, transactionRepository);
    }

    @Test
    void authorizedBarcodeWithoutAllocationFailsClosedWithoutReissue() {
        var payment = extendedAuthorizedPayment();
        when(payments.lockPayment(PAYMENT_ID, TRX_CODE)).thenReturn(payment);
        when(allocations.findByTransactionId(PAYMENT_ID)).thenReturn(Optional.empty());

        var error = assertThrows(ClientExceptionWithBody.class,
                () -> barcodeCancellation.cancelPayment(PAYMENT_ID, TRX_CODE, ignored -> { }));

        assertEquals("PAYMENT_BARCODE_BUDGET_ALLOCATION_MISSING", error.getCode());
        verifyNoInteractions(budgets, barCodeCreationService, transactionRepository);
    }

    @Test
    void nonBarcodePaymentCannotUseBarcodeCancellation() {
        var payment = Transaction.builder()
                .id(PAYMENT_ID)
                .trxCode(TRX_CODE)
                .status(SyncTrxStatus.AUTHORIZED)
                .channel("QRCODE")
                .build();
        when(payments.lockPayment(PAYMENT_ID, TRX_CODE)).thenReturn(payment);

        var error = assertThrows(OperationNotAllowedException.class,
                () -> barcodeCancellation.cancelPayment(PAYMENT_ID, TRX_CODE, ignored -> { }));

        assertEquals(TRX_DELETE_NOT_ALLOWED, error.getCode());
        verifyNoInteractions(allocations, budgets, barCodeCreationService, transactionRepository);
    }

    @ParameterizedTest
    @EnumSource(value = SyncTrxStatus.class, names = {"CREATED", "IDENTIFIED", "INVOICED"})
    void merchantCancellationRejectsNonAuthorizedBarcodes(SyncTrxStatus status) {
        var payment = Transaction.builder()
                .id(PAYMENT_ID)
                .trxCode(TRX_CODE)
                .status(status)
                .channel("BARCODE")
                .build();
        when(payments.lockPayment(PAYMENT_ID, TRX_CODE)).thenReturn(payment);

        var error = assertThrows(OperationNotAllowedException.class,
                () -> barcodeCancellation.cancelPayment(PAYMENT_ID, TRX_CODE, ignored -> { }));

        assertEquals(TRX_DELETE_NOT_ALLOWED, error.getCode());
        assertEquals(status, payment.getStatus());
        verifyNoInteractions(allocations, budgets, barCodeCreationService, transactionRepository);
    }

    private Transaction extendedAuthorizedPayment() {
        var trxDate = OffsetDateTime.now(ZoneId.of("Europe/Rome")).minusDays(1);
        return Transaction.builder()
                .id(PAYMENT_ID)
                .trxCode(TRX_CODE)
                .status(SyncTrxStatus.AUTHORIZED)
                .transactionRevision(2L)
                .trxDate(trxDate)
                .trxEndDate(trxDate.plusDays(7))
                .userId("user")
                .voucherAmountCents(80L)
                .channel("BARCODE")
                .initiativeId("initiative")
                .extendedAuthorization(true)
                .rewards(Map.of("initiative", new Reward("initiative", "organization", 80L)))
                .build();
    }
}
