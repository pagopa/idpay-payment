package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.PointOfSaleNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.utils.AuditUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BarCodeCaptureServiceImplTest {

    @Mock
    private TransactionRepository transactionRepositoryMock;
    @Mock
    private TransactionMapper transactionMapperMock;
    @Mock
    private AuditUtilities auditUtilitiesMock;
    @Mock
    private MerchantConnector merchantConnector;
    @Mock
    private BarcodeBudgetService barcodeBudgetServiceMock;
    @Mock
    private BarcodeCaptureTransaction barcodeCaptureMock;
    @InjectMocks
    private BarCodeCaptureServiceImpl barCodeCaptureService;

    private static final String TRX_CODE = "TRX_CODE_123";
    private static final String LOWER_TRX_CODE = "trx_code_123";
    private static final String INITIATIVE_ID = "INITIATIVE_ID";
    private static final String USER_ID = "USER_ID";
    private static final String TRX_ID = "TRX_ID";
    private static final String MERCHANT_ID = "MERCHANT_ID";
    private static final String POS_ID = "POS_ID";
    private static final String ACQUIRER_ID = "ACQUIRER_ID";

    @Test
    void testCapturePayment_Success() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);
        TransactionBarCodeResponse expectedResponse = new TransactionBarCodeResponse();
        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED)).thenReturn(Optional.of(transaction));
        when(barcodeBudgetServiceMock.requirePolicy(INITIATIVE_ID)).thenReturn(policy());
        when(barcodeCaptureMock.capturePayment(eq(TRX_ID), eq(LOWER_TRX_CODE), any(), eq(1L))).thenReturn(transaction);
        when(transactionMapperMock.transactionBarCodeToTransactionResponse(transaction)).thenReturn(expectedResponse);

        TransactionBarCodeResponse result = barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, POS_ID, ACQUIRER_ID);

        assertSame(expectedResponse, result);
        verify(merchantConnector).merchantDetail(MERCHANT_ID, INITIATIVE_ID);
        verify(merchantConnector).getPointOfSale(MERCHANT_ID, POS_ID, INITIATIVE_ID);
        verify(auditUtilitiesMock).logCapturePayment(
                INITIATIVE_ID, TRX_ID, LOWER_TRX_CODE, USER_ID, 100L, null, MERCHANT_ID
        );
        verify(auditUtilitiesMock, never()).logErrorCapturePayment(any());
    }

    @Test
    void testCapturePayment_ContextIsCheckedAgainOnTheLockedPayment() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);
        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED)).thenReturn(Optional.of(transaction));
        when(barcodeBudgetServiceMock.requirePolicy(INITIATIVE_ID)).thenReturn(policy());
        Transaction locked = createDummyTransaction(SyncTrxStatus.AUTHORIZED);
        locked.setPointOfSaleId("CHANGED_POS");
        when(barcodeCaptureMock.capturePayment(eq(TRX_ID), eq(LOWER_TRX_CODE), any(), eq(1L))).thenAnswer(invocation -> {
            invocation.<Consumer<Transaction>>getArgument(2).accept(locked);
            return locked;
        });

        assertThrows(PointOfSaleNotAllowedException.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, POS_ID, ACQUIRER_ID));
        verify(auditUtilitiesMock).logErrorCapturePayment(TRX_CODE);
    }

    @Test
    void testCapturePayment_NotFound() {
        // Given
        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED)).thenReturn(Optional.empty());

        // When & Then
        TransactionNotFoundOrExpiredException exception = assertThrows(
                TransactionNotFoundOrExpiredException.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, POS_ID, ACQUIRER_ID)
        );

        assertEquals("Cannot find transaction with transactionCode [%s]".formatted(TRX_CODE), exception.getMessage());
        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
        verifyNoInteractions(barcodeCaptureMock);
    }

    @Test
    void testCapturePayment_InvalidStatus() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CREATED);
        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED)).thenReturn(Optional.of(transaction));

        // When & Then
        OperationNotAllowedException exception = assertThrows(
                OperationNotAllowedException.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, POS_ID, ACQUIRER_ID)
        );

        assertEquals(PaymentConstants.ExceptionCode.TRX_OPERATION_NOT_ALLOWED, exception.getCode());
        assertTrue(exception.getMessage().contains("Cannot operate on transaction with transactionCode"));
        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
        verifyNoInteractions(barcodeCaptureMock);
    }

    @Test
    void testRetriveVoucher_Success() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CREATED);
        TransactionBarCodeResponse expectedResponse = new TransactionBarCodeResponse();

        when(transactionRepositoryMock.findByInitiativeIdAndTrxCodeAndUserIdAndStatus(INITIATIVE_ID, TRX_CODE, USER_ID, SyncTrxStatus.CREATED))
                .thenReturn(Optional.of(transaction));
        when(transactionMapperMock.transactionBarCodeToTransactionResponse(transaction))
                .thenReturn(expectedResponse);

        // When
        TransactionBarCodeResponse result = barCodeCaptureService.retriveVoucher(INITIATIVE_ID, TRX_CODE, USER_ID);

        // Then
        assertNotNull(result);
        assertEquals(expectedResponse, result);
        verify(auditUtilitiesMock, times(1)).logRetriveVoucher(
                INITIATIVE_ID, TRX_ID, LOWER_TRX_CODE, USER_ID, 100L, null
        );
        verify(auditUtilitiesMock, never()).logErrorRetriveVoucher(any(), any(), any());
    }

    @Test
    void testRetriveVoucher_NotFound() {
        // Given
        when(transactionRepositoryMock.findByInitiativeIdAndTrxCodeAndUserIdAndStatus(INITIATIVE_ID, TRX_CODE, USER_ID, SyncTrxStatus.CREATED))
                .thenReturn(Optional.empty());

        // When & Then
        TransactionNotFoundOrExpiredException exception = assertThrows(
                TransactionNotFoundOrExpiredException.class,
                () -> barCodeCaptureService.retriveVoucher(INITIATIVE_ID, TRX_CODE, USER_ID)
        );

        assertEquals("Cannot find voucher with transactionCode [%s]".formatted(TRX_CODE), exception.getMessage());
        verify(auditUtilitiesMock, times(1)).logErrorRetriveVoucher(INITIATIVE_ID, TRX_CODE, USER_ID);
    }

    @Test
    void testCapturePayment_TrxCodeNull() {
        // When & Then
        TransactionNotFoundOrExpiredException exception = assertThrows(
                TransactionNotFoundOrExpiredException.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, null, MERCHANT_ID, POS_ID, ACQUIRER_ID)
        );

        assertEquals("Cannot find transaction with transactionCode [null]", exception.getMessage());
        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(null);
    }

    @Test
    void testCapturePayment_InitiativeIdMismatch() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);
        String differentInitiativeId = "DIFFERENT_INITIATIVE";

        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED))
                .thenReturn(Optional.of(transaction));

        // When & Then
        assertThrows(
                Exception.class,
                () -> barCodeCaptureService.capturePayment(differentInitiativeId, TRX_CODE, MERCHANT_ID, POS_ID, ACQUIRER_ID)
        );

        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
    }

    @Test
    void testCapturePayment_MerchantIdMismatch() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);

        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED))
                .thenReturn(Optional.of(transaction));

        // When & Then
        assertThrows(
                Exception.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, "DIFFERENT_MERCHANT", POS_ID, ACQUIRER_ID)
        );

        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
    }

    @Test
    void testCapturePayment_AcquirerIdMismatch() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);

        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED))
                .thenReturn(Optional.of(transaction));

        // When & Then
        assertThrows(
                Exception.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, POS_ID, "DIFFERENT_ACQUIRER")
        );

        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
    }

    @Test
    void testCapturePayment_PointOfSaleIdMismatch() {
        // Given
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED);

        when(transactionRepositoryMock.findByTrxCodeAndStatusNot(LOWER_TRX_CODE, SyncTrxStatus.CANCELLED))
                .thenReturn(Optional.of(transaction));

        // When & Then
        assertThrows(
                Exception.class,
                () -> barCodeCaptureService.capturePayment(INITIATIVE_ID, TRX_CODE, MERCHANT_ID, "DIFFERENT_POS", ACQUIRER_ID)
        );

        verify(auditUtilitiesMock, times(1)).logErrorCapturePayment(TRX_CODE);
    }

    private static BarcodeRewardPolicy policy() {
        return new BarcodeRewardPolicy(new BarcodeRewardPolicy.SnapshotId(INITIATIVE_ID, Instant.EPOCH),
                BeneficiaryBudgetKey.BeneficiaryType.PF, LocalDate.MIN, LocalDate.MAX, BigDecimal.TEN, null, 1L);
    }

    private Transaction createDummyTransaction(SyncTrxStatus status) {
        Transaction transaction = new Transaction();
        transaction.setId(TRX_ID);
        transaction.setTrxCode(LOWER_TRX_CODE);
        transaction.setInitiativeId(INITIATIVE_ID);
        transaction.setUserId(USER_ID);
        transaction.setMerchantId(MERCHANT_ID);
        transaction.setPointOfSaleId(POS_ID);
        transaction.setAcquirerId(ACQUIRER_ID);
        transaction.setStatus(status);
        transaction.setRewardCents(100L);
        transaction.setExtendedAuthorization(false);
        return transaction;
    }
}
