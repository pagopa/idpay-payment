package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.connector.rest.rewardbatch.dto.RewardBatchEligibilityOperation;
import it.gov.pagopa.payment.connector.storage.FileStorageClient;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.RevertTransactionAuditDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.ReversalType;
import it.gov.pagopa.payment.enums.RewardValueType;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.exception.custom.*;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.InitiativeRewardRule;
import it.gov.pagopa.payment.model.InitiativeTrxConditions;
import it.gov.pagopa.payment.model.InvoiceData;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.model.TrxCountDTO;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.utils.AuditUtilities;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CommonReversalServiceImplTest {

    @Mock
    private TransactionRepository transactionRepositoryMock;
    @Mock
    private FileStorageClient fileStorageClientMock;
    @Mock
    private AuditUtilities auditUtilitiesMock;
    @Mock
    private RewardBatchEligibilityPreflightService rewardBatchEligibilityPreflightServiceMock;
    @Mock
    private RewardRuleRepository rewardRuleRepositoryMock;
    @Mock
    private BarcodeRewardPolicyRepository barcodeRewardPolicyRepositoryMock;
    @Mock
    private ReversalPersistenceService reversalPersistenceService;
    @Mock
    private ReversalBudgetService reversalBudgetService;
    private ReversalExecutionService reversalExecutionService;
    private CommonReversalServiceImpl commonReversalService;

    @BeforeEach
    void setUp() {
        reversalExecutionService = spy(new ReversalExecutionService(reversalPersistenceService));
        commonReversalService = new CommonReversalServiceImpl(transactionRepositoryMock, fileStorageClientMock,
                auditUtilitiesMock, rewardBatchEligibilityPreflightServiceMock, rewardRuleRepositoryMock,
                barcodeRewardPolicyRepositoryMock, reversalExecutionService, reversalBudgetService);
    }

    private static final String TRX_ID = "TRX_ID_123";
    private static final String MERCHANT_ID = "MERCHANT_ID_123";
    private static final String POS_ID = "POS_ID_123";
    private static final String DOC_NUMBER = "CREDIT_NOTE_12345";
    private static final String INITIATIVE_ID = "INITIATIVE_123";
    private static final String USER_ID = "USER_123";

    @Test
    void testReversalTransaction_Success(){
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        transaction.setTransactionRevision(10L);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        // When
        long transactionRevision = commonReversalService.reversalTransaction(
                INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER);

        // Then
        assertEquals(11L, transactionRevision);
        assertEquals(SyncTrxStatus.REFUNDED, transaction.getStatus());
        assertNotNull(transaction.getCreditNoteData());
        assertEquals("credit_note.pdf", transaction.getCreditNoteData().getFilename());
        assertEquals(DOC_NUMBER, transaction.getCreditNoteData().getDocNumber());

        // MODIFICA: il path dello storage ora usa l'initiativeId invece del nome categoria "elettrodomestici".
        String expectedPath = String.format("invoices/%s/merchant/%s/pos/%s/transaction/%s/creditNote/%s",
                INITIATIVE_ID, MERCHANT_ID, POS_ID, TRX_ID, file.getOriginalFilename());
        verify(fileStorageClientMock, times(1)).upload(any(InputStream.class), eq(expectedPath), eq(file.getContentType()));
        verify(auditUtilitiesMock, times(1)).logReverseTransaction(any(RevertTransactionAuditDTO.class));
        verify(transactionRepositoryMock, times(1)).save(transaction);
        verify(auditUtilitiesMock, never()).logErrorReversalTransaction(any(), any());
        verifyNoInteractions(rewardBatchEligibilityPreflightServiceMock);
    }

    @Test
    void legacyOneShotBarcodeReversalClosesPaymentBudget() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        transaction.setChannel("BARCODE");
        transaction.setTransactionRevision(1L);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(1L, true, RewardValueType.PERCENTAGE, BigDecimal.valueOf(100));

        assertEquals(2L, commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                "Bearer token", creditNote(), DOC_NUMBER));
        verify(reversalBudgetService).closeOneShotBudget(transaction);
    }

    @Test
    void testReversalTransaction_InvoicedSuccessChecksEligibility() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.INVOICED, MERCHANT_ID, POS_ID);
        transaction.setInvoiceData(InvoiceData.builder()
                .filename("invoice.pdf")
                .docNumber("INVOICE")
                .build());
        String authorization = "******";

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        commonReversalService.reversalTransaction(
                INITIATIVE_ID, TRX_ID, MERCHANT_ID, authorization, file, DOC_NUMBER);

        verify(rewardBatchEligibilityPreflightServiceMock).verifyEligibility(
                transaction,
                RewardBatchEligibilityOperation.INVOICED_REVERSAL,
                authorization);
        verify(fileStorageClientMock).upload(any(InputStream.class), anyString(), eq(file.getContentType()));
        verify(transactionRepositoryMock).save(transaction);
        assertEquals(SyncTrxStatus.REFUNDED, transaction.getStatus());
    }

    @Test
    void testReversalTransaction_RewardedSuccessChecksEligibility() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.REWARDED, MERCHANT_ID, POS_ID);
        transaction.setInvoiceData(InvoiceData.builder()
                .filename("invoice.pdf")
                .docNumber("INVOICE")
                .build());
        String authorization = "******";

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        commonReversalService.reversalTransaction(
                INITIATIVE_ID, TRX_ID, MERCHANT_ID, authorization, file, DOC_NUMBER);

        verify(rewardBatchEligibilityPreflightServiceMock).verifyEligibility(
                transaction,
                RewardBatchEligibilityOperation.INVOICED_REVERSAL,
                authorization);
        verify(fileStorageClientMock).upload(any(InputStream.class), anyString(), eq(file.getContentType()));
        verify(transactionRepositoryMock).save(transaction);
        assertEquals(SyncTrxStatus.REFUNDED, transaction.getStatus());
    }

    @Test
    void testRevokedTransactionCannotBeReversed() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.REVOKED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        assertThrows(OperationNotAllowedException.class, () ->
                commonReversalService.reversalTransaction(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER));

        verify(fileStorageClientMock, never()).upload(any(InputStream.class), anyString(), any());
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_InvalidFileExtension() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "invalid_file.exe", "application/octet-stream", "content".getBytes());

        // When & Then
        InvalidInvoiceFormatException exception = assertThrows(
                InvalidInvoiceFormatException.class,
                () -> commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER)
        );

        assertEquals("PAYMENT_GENERIC_ERROR", exception.getCode());
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
        verifyNoInteractions(transactionRepositoryMock, fileStorageClientMock);
    }

    @Test
    void testReversalTransaction_TransactionNotFound() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.empty());

        // When & Then
        TransactionNotFoundOrExpiredException exception = assertThrows(
                TransactionNotFoundOrExpiredException.class,
                () -> commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER)
        );

        assertTrue(exception.getMessage().contains("Cannot find transaction with transactionId"));
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_MerchantMismatch() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, "OTHER_MERCHANT", POS_ID);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        // When & Then
        TransactionInvalidException exception = assertThrows(
                TransactionInvalidException.class,
                () -> commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER)
        );

        assertEquals(ExceptionCode.GENERIC_ERROR, exception.getCode());
        assertTrue(exception.getMessage().contains("associated to the transaction is not equal to the merchant"));
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_InitiativeMismatch() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        // When & Then
        InitiativeNotfoundException exception = assertThrows(
                InitiativeNotfoundException.class,
                () -> commonReversalService.reversalTransaction("OTHER_INITIATIVE", TRX_ID, MERCHANT_ID, file, DOC_NUMBER)
        );

        assertTrue(exception.getMessage().contains("associated to the transaction is not equal to the initiative"));
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_UsesPointOfSaleFromTransaction() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        String transactionPosId = "OTHER_POS";
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, transactionPosId);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        // When
        commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER);

        // Then
        // MODIFICA: il path dello storage ora usa l'initiativeId invece del nome categoria "elettrodomestici".
        // Il codice di produzione (StoragePathUtils.buildCreditNotePath) costruisce il path con transaction.getInitiativeId().
        String expectedPath = String.format("invoices/%s/merchant/%s/pos/%s/transaction/%s/creditNote/%s",
                INITIATIVE_ID, MERCHANT_ID, transactionPosId, TRX_ID, file.getOriginalFilename());
        verify(fileStorageClientMock, times(1)).upload(any(InputStream.class), eq(expectedPath), eq(file.getContentType()));
        verify(transactionRepositoryMock, times(1)).save(transaction);
        verify(auditUtilitiesMock, never()).logErrorReversalTransaction(any(), any());
    }

    @Test
    void testReversalTransaction_InvalidStatus() {
        // Given
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.AUTHORIZED, MERCHANT_ID, POS_ID);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        // When & Then
        OperationNotAllowedException exception = assertThrows(
                OperationNotAllowedException.class,
                () -> commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER)
        );

        assertEquals(ExceptionCode.TRX_STATUS_NOT_VALID, exception.getCode());
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_RewardedWithoutInvoiceIsInvalid() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.REWARDED, MERCHANT_ID, POS_ID);

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        OperationNotAllowedException exception = assertThrows(
                OperationNotAllowedException.class,
                () -> commonReversalService.reversalTransaction(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, file, DOC_NUMBER));

        assertEquals(ExceptionCode.TRX_STATUS_NOT_VALID, exception.getCode());
        verifyNoInteractions(rewardBatchEligibilityPreflightServiceMock, fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
    }

    @Test
    void testReversalTransaction_FileUploadIOException() throws Exception {
        // Given
        MultipartFile fileMock = mock(MultipartFile.class);
        when(fileMock.getOriginalFilename()).thenReturn("credit_note.pdf");
        when(fileMock.getInputStream()).thenThrow(new java.io.IOException("Disk upload error"));

        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        // When & Then
        InternalServerErrorException exception = assertThrows(
                InternalServerErrorException.class,
                () -> commonReversalService.reversalTransaction(INITIATIVE_ID, TRX_ID, MERCHANT_ID, fileMock, DOC_NUMBER)
        );

        assertEquals(ExceptionCode.GENERIC_ERROR, exception.getCode());
        assertEquals("Error uploading credit note file", exception.getMessage());
        verify(auditUtilitiesMock, times(1)).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @Test
    void testReversalTransaction_EligibilityFailureDoesNotMutateBlobOrTransaction() {
        MockMultipartFile file = new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
        Transaction transaction = createDummyTransaction(SyncTrxStatus.INVOICED, MERCHANT_ID, POS_ID);
        transaction.setInvoiceData(InvoiceData.builder()
                .filename("invoice.pdf")
                .docNumber("INVOICE")
                .build());
        transaction.setTransactionRevision(4L);
        String authorization = "Bearer token";

        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        doThrow(new RewardBatchEligibilityNotAllowedException("Not allowed"))
                .when(rewardBatchEligibilityPreflightServiceMock)
                .verifyEligibility(
                        transaction,
                        RewardBatchEligibilityOperation.INVOICED_REVERSAL,
                        authorization);

        assertThrows(
                RewardBatchEligibilityNotAllowedException.class,
                () -> commonReversalService.reversalTransaction(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, authorization, file, DOC_NUMBER));

        InOrder inOrder = inOrder(rewardBatchEligibilityPreflightServiceMock, fileStorageClientMock);
        inOrder.verify(rewardBatchEligibilityPreflightServiceMock)
                .verifyEligibility(
                        transaction,
                        RewardBatchEligibilityOperation.INVOICED_REVERSAL,
                        authorization);
        verifyNoInteractions(fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock, never()).logReverseTransaction(any());
        assertEquals(SyncTrxStatus.INVOICED, transaction.getStatus());
        assertNull(transaction.getCreditNoteData());
        assertEquals(4L, transaction.getTransactionRevision());
    }


    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0L, -1L, 151L})
    void testReversalV2RejectsInvalidReversalAmount(Long reversalAmountCents) {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        TransactionInvalidException exception = assertThrows(TransactionInvalidException.class,
                () -> commonReversalService.reversalTransactionV2(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", creditNote(), DOC_NUMBER, reversalAmountCents));

        assertEquals(ExceptionCode.AMOUNT_NOT_VALID, exception.getCode());
        verifyNoInteractions(rewardRuleRepositoryMock, rewardBatchEligibilityPreflightServiceMock, fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
        assertEquals(150L, transaction.getRewardCents());
        assertEquals(SyncTrxStatus.CAPTURED, transaction.getStatus());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0L, -1L})
    void testReversalV2RejectsInvalidTransactionReward(Long rewardCents) {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        transaction.setRewardCents(rewardCents);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        TransactionInvalidException exception = assertThrows(TransactionInvalidException.class,
                () -> commonReversalService.reversalTransactionV2(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", creditNote(), DOC_NUMBER, 1L));

        assertEquals(ExceptionCode.AMOUNT_NOT_VALID, exception.getCode());
        verifyNoInteractions(rewardRuleRepositoryMock, rewardBatchEligibilityPreflightServiceMock, fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "1, true, PERCENTAGE, 100",
            "2, false, PERCENTAGE, 100",
            "0, true, PERCENTAGE, 100",
            "NULL, true, PERCENTAGE, 30",
            "NULL, true, ABSOLUTE, 100",
            "NULL, true, PERCENTAGE, NULL",
            "NULL, true, NULL, 100",
            "NULL, true, NULL, NULL"
    }, nullValues = "NULL")
    void testReversalV2RejectsPartialReversalForIneligibleInitiative(
            Long to, boolean toIncluded, RewardValueType rewardValueType, BigDecimal rewardValue) {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(to, toIncluded, rewardValueType, rewardValue);

        OperationNotAllowedException exception = assertThrows(OperationNotAllowedException.class,
                () -> commonReversalService.reversalTransactionV2(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", creditNote(), DOC_NUMBER, 50L));

        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, exception.getCode());
        assertEquals("Partial reversal is not allowed for this initiative", exception.getMessage());
        verifyNoInteractions(rewardBatchEligibilityPreflightServiceMock, fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
        assertEquals(150L, transaction.getRewardCents());
        assertEquals(SyncTrxStatus.CAPTURED, transaction.getStatus());
    }

    @ParameterizedTest
    @CsvSource(value = {
            "INVOICED, NULL, true, PERCENTAGE, 100.00, 50",
            "REWARDED, 3, false, PERCENTAGE, 100, 50",
            "INVOICED, 1, true, ABSOLUTE, 30, 150",
            "REWARDED, NULL, true, PERCENTAGE, 30, 150"
    }, nullValues = "NULL")
    void testReversalV2ReachesBatchEligibilityForAllowedReversal(
            SyncTrxStatus status, Long to, boolean toIncluded, RewardValueType rewardValueType,
            BigDecimal rewardValue, long reversalAmountCents) {
        Transaction transaction = createDummyTransaction(status, MERCHANT_ID, POS_ID);
        transaction.setInvoiceData(InvoiceData.builder().filename("invoice.pdf").build());
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(to, toIncluded, rewardValueType, rewardValue);
        String authorization = "Bearer token";
        doThrow(new RewardBatchEligibilityNotAllowedException("Not allowed"))
                .when(rewardBatchEligibilityPreflightServiceMock).verifyEligibility(
                        transaction, RewardBatchEligibilityOperation.INVOICED_REVERSAL, authorization);

        assertThrows(RewardBatchEligibilityNotAllowedException.class,
                () -> commonReversalService.reversalTransactionV2(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, authorization, creditNote(), DOC_NUMBER, reversalAmountCents));

        verify(rewardBatchEligibilityPreflightServiceMock).verifyEligibility(
                transaction, RewardBatchEligibilityOperation.INVOICED_REVERSAL, authorization);
        verifyNoInteractions(fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
        verify(auditUtilitiesMock).logErrorReversalTransaction(TRX_ID, MERCHANT_ID);
        assertEquals(status, transaction.getStatus());
        assertEquals(150L, transaction.getRewardCents());
    }

    @Test
    void testReversalV2RejectsSecondPartialReversal() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        transaction.setPartialReversalAmountCents(50L);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        assertThrows(TransactionConflictException.class,
                () -> commonReversalService.reversalTransactionV2(
                        INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", creditNote(), DOC_NUMBER, 50L));

        verifyNoInteractions(fileStorageClientMock);
        verifyNoInteractions(reversalPersistenceService);
        verify(transactionRepositoryMock, never()).save(any());
        assertEquals(150L, transaction.getRewardCents());
        assertEquals(SyncTrxStatus.CAPTURED, transaction.getStatus());
    }

    @Test
    void testReversalV2AcceptsPartialWithoutCreditNote() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(null, true, RewardValueType.PERCENTAGE, BigDecimal.valueOf(100));
        when(reversalPersistenceService.persist(any())).thenReturn(1L);

        assertEquals(1L, commonReversalService.reversalTransactionV2(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                "Bearer token", null, null, 50L));
        verify(reversalPersistenceService).persist(argThat(command -> command.file() == null && command.creditNoteData() == null));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testReversalV2RejectsTotalWithoutNonEmptyCreditNote(boolean emptyFile) {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        MultipartFile file = emptyFile
                ? new MockMultipartFile("file", "credit_note.pdf", "application/pdf", new byte[0])
                : null;

        TransactionInvalidException exception = assertThrows(TransactionInvalidException.class,
                () -> commonReversalService.reversalTransactionV2(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                        "Bearer token", file, DOC_NUMBER, 150L));

        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, exception.getCode());
        assertEquals("Credit note file is mandatory for total reversal", exception.getMessage());
        verifyNoInteractions(reversalPersistenceService, fileStorageClientMock);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "  "})
    void testReversalV2RejectsTotalWithoutDocumentNumber(String docNumber) {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        TransactionInvalidException exception = assertThrows(TransactionInvalidException.class,
                () -> commonReversalService.reversalTransactionV2(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                        "Bearer token", creditNote(), docNumber, 150L));

        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, exception.getCode());
        assertEquals("Credit note document number is mandatory for total reversal", exception.getMessage());
        verifyNoInteractions(reversalPersistenceService, fileStorageClientMock);
    }

    @Test
    void testReversalV2AcceptsPartialWithCreditNoteAndWithoutDocumentNumber() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(null, true, RewardValueType.PERCENTAGE, BigDecimal.valueOf(100));
        when(reversalPersistenceService.persist(any())).thenReturn(1L);

        assertEquals(1L, commonReversalService.reversalTransactionV2(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                "Bearer token", creditNote(), null, 50L));
        verify(reversalPersistenceService).persist(argThat(command -> command.creditNoteData() != null
                && command.creditNoteData().getDocNumber() == null));
    }

    @Test
    void testReversalV2RequiresExplicitTotalWhenAmountMatchesPreviousPartial() {
        Transaction transaction = createDummyTransaction(SyncTrxStatus.CAPTURED, MERCHANT_ID, POS_ID);
        transaction.setRewardCents(75L);
        transaction.setPartialReversalAmountCents(75L);
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));

        assertThrows(TransactionConflictException.class, () -> commonReversalService.reversalTransactionV2(
                INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", null, null, 75L));
        mockInitiativeConfig(null, true, RewardValueType.PERCENTAGE, BigDecimal.valueOf(100));
        when(reversalPersistenceService.persist(any())).thenReturn(2L);
        assertEquals(2L, commonReversalService.reversalTransactionV2(INITIATIVE_ID, TRX_ID, MERCHANT_ID,
                "Bearer token", creditNote(), DOC_NUMBER, 75L, ReversalType.TOTAL));
    }

    @ParameterizedTest
    @CsvSource(value = {
            "CAPTURED, NULL, true, PERCENTAGE, 100, 50, CITIZEN, CAPTURED, TRANSACTION_PARTIAL_REVERSAL",
            "INVOICED, NULL, true, PERCENTAGE, 100, 50, CITIZEN, INVOICED, TRANSACTION_PARTIAL_REVERSAL",
            "CAPTURED, NULL, true, PERCENTAGE, 30, 150, CITIZEN, REFUNDED, TRANSACTION_REFUNDED",
            "CAPTURED, 2, false, PERCENTAGE, 100, 150, INITIATIVE, REFUNDED, TRANSACTION_REFUNDED",
            "INVOICED, 1, true, ABSOLUTE, 30, 150, INITIATIVE, REFUNDED, TRANSACTION_REFUNDED"
    }, nullValues = "NULL")
    void testReversalV2DelegatesCompleteExecutionCommand(
            SyncTrxStatus currentStatus, Long to, boolean toIncluded, RewardValueType rewardValueType,
            BigDecimal rewardValue, long reversalAmountCents, ReversalDestination expectedDestination,
            SyncTrxStatus expectedFinalStatus, TransactionEventType expectedEventType) {
        Transaction transaction = createDummyTransaction(currentStatus, MERCHANT_ID, POS_ID);
        transaction.setTransactionRevision(7L);
        if (currentStatus == SyncTrxStatus.INVOICED) {
            transaction.setInvoiceData(InvoiceData.builder().filename("invoice.pdf").build());
        }
        when(transactionRepositoryMock.findById(TRX_ID)).thenReturn(Optional.of(transaction));
        mockInitiativeConfig(to, toIncluded, rewardValueType, rewardValue);
        boolean partialReversal = expectedEventType == TransactionEventType.TRANSACTION_PARTIAL_REVERSAL;
        if (partialReversal) {
            doReturn(8L).when(reversalExecutionService).executePartialReversal(any(ReversalExecutionCommand.class));
        } else {
            doReturn(8L).when(reversalExecutionService).executeTotalReversal(any(ReversalExecutionCommand.class));
        }

        assertEquals(8L, commonReversalService.reversalTransactionV2(
                INITIATIVE_ID, TRX_ID, MERCHANT_ID, "Bearer token", creditNote(), DOC_NUMBER, reversalAmountCents));

        ArgumentCaptor<ReversalExecutionCommand> captor = ArgumentCaptor.forClass(ReversalExecutionCommand.class);
        if (partialReversal) {
            verify(reversalExecutionService).executePartialReversal(captor.capture());
            verify(reversalExecutionService, never()).executeTotalReversal(any());
        } else {
            verify(reversalExecutionService).executeTotalReversal(captor.capture());
            verify(reversalExecutionService, never()).executePartialReversal(any());
        }
        ReversalExecutionCommand command = captor.getValue();
        assertSame(transaction, command.transaction());
        assertEquals(7L, command.expectedRevision());
        assertEquals(currentStatus, command.expectedStatus());
        assertEquals(expectedFinalStatus, command.finalStatus());
        assertEquals(expectedEventType, command.eventType());
        assertEquals(expectedDestination, command.destination());
        assertEquals(reversalAmountCents, command.reversalAmountCents());
        assertEquals(150L - reversalAmountCents, command.netRewardCents());
        assertEquals("credit_note.pdf", command.creditNoteData().getFilename());
        assertEquals(DOC_NUMBER, command.creditNoteData().getDocNumber());
        assertTrue(command.creditNotePath().endsWith("/creditNote/credit_note.pdf"));
        assertNotNull(command.auditData());
        assertEquals(currentStatus, transaction.getStatus());
        assertEquals(150L, transaction.getRewardCents());
        verifyNoInteractions(fileStorageClientMock);
        verify(transactionRepositoryMock, never()).save(any());
    }

    private void mockInitiativeConfig(Long to, boolean toIncluded, RewardValueType rewardValueType, BigDecimal rewardValue) {
        if (rewardValueType == RewardValueType.PERCENTAGE && rewardValue != null) {
            Long maximum = to == null ? null : toIncluded ? to : to - 1;
            when(barcodeRewardPolicyRepositoryMock.getPublishedPolicy(INITIATIVE_ID)).thenReturn(new BarcodeRewardPolicy(
                    new BarcodeRewardPolicy.SnapshotId(INITIATIVE_ID, java.time.Instant.EPOCH),
                    BeneficiaryBudgetKey.BeneficiaryType.PF, java.time.LocalDate.MIN, java.time.LocalDate.MAX,
                    rewardValue, null, maximum));
            return;
        }
        when(barcodeRewardPolicyRepositoryMock.getPublishedPolicy(INITIATIVE_ID)).thenThrow(new IllegalStateException("Unsupported policy"));
        InitiativeTrxConditions trxRule = InitiativeTrxConditions.builder()
                .trxCount(TrxCountDTO.builder().to(to).toIncluded(toIncluded).build())
                .build();
        InitiativeRewardRule rewardRule = rewardValueType == null && rewardValue == null
                ? null
                : InitiativeRewardRule.builder().rewardValueType(rewardValueType).rewardValue(rewardValue).build();
        InitiativeConfig initiativeConfig = InitiativeConfig.builder()
                .initiativeId(INITIATIVE_ID)
                .trxRule(trxRule)
                .rewardRule(rewardRule)
                .build();
        lenient().when(rewardRuleRepositoryMock.findById(INITIATIVE_ID)).thenReturn(Optional.of(
                RewardRule.builder().id(INITIATIVE_ID).initiativeConfig(initiativeConfig).build()));
    }

    private MockMultipartFile creditNote() {
        return new MockMultipartFile("file", "credit_note.pdf", "application/pdf", "content".getBytes());
    }

    private Transaction createDummyTransaction(SyncTrxStatus status, String merchantId, String pointOfSaleId) {
        Transaction transaction = new Transaction();
        transaction.setId(TRX_ID);
        transaction.setTrxCode("TRX_CODE_123");
        transaction.setInitiativeId(INITIATIVE_ID);
        transaction.setUserId(USER_ID);
        transaction.setMerchantId(merchantId);
        transaction.setPointOfSaleId(pointOfSaleId);
        transaction.setStatus(status);
        transaction.setRewardCents(150L);
        return transaction;
    }
}
