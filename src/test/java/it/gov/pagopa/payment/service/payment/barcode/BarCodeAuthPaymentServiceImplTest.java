package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.DecryptCfDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResultDTO;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.PointOfSaleTypeEnum;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.ExpectedTransaction;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.Preparation;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Budget;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Evaluation;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import it.gov.pagopa.payment.service.payment.barcode.expired.BarCodeAuthorizationExpiredService;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationResolver;
import it.gov.pagopa.payment.service.payment.barcode.validation.NoOpBarCodeAdditionalPropertiesValidationStrategy;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.test.fakers.TransactionFaker;
import it.gov.pagopa.payment.utils.AuditUtilities;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BarCodeAuthPaymentServiceImplTest {

    private static final String USER_ID = "USERID1";
    private static final String MERCHANT_ID = "MERCHANT_ID";
    private static final String POINTOFSALE_ID = "POS_ID";
    private static final String TRX_CODE1 = "trxcode1";
    private static final String ACQUIRER_ID = "ACQUIRER_ID";
    private static final long AMOUNT_CENTS = 1000L;

    @Mock private BarCodeAuthorizationExpiredService barCodeAuthorizationExpiredServiceMock;
    @Mock private AuditUtilities auditUtilitiesMock;
    @Mock private MerchantConnector merchantConnector;
    @Mock private CommonAuthServiceImpl commonAuthServiceMock;
    @Mock private DecryptRestConnector decryptRestConnector;
    @Mock private BarcodeBudgetService barcodeBudgetService;
    @Mock private BarcodeAuthorizationTransaction barcodeAuthorization;

    private BarCodeAuthPaymentServiceImpl barCodeAuthPaymentService;

    @BeforeEach
    void setup() {
        BarCodeAdditionalPropertiesValidationProperties validationProperties = new BarCodeAdditionalPropertiesValidationProperties();
        BarCodeAdditionalPropertiesValidationResolver validationResolver = new BarCodeAdditionalPropertiesValidationResolver(
                List.of(new NoOpBarCodeAdditionalPropertiesValidationStrategy()),
                validationProperties);
        barCodeAuthPaymentService = new BarCodeAuthPaymentServiceImpl(
                barCodeAuthorizationExpiredServiceMock,
                merchantConnector,
                commonAuthServiceMock,
                decryptRestConnector,
                validationResolver,
                barcodeBudgetService,
                barcodeAuthorization,
                auditUtilitiesMock);
    }

    @Test
    void barCodeAuthPayment_ok() {
        Transaction transaction = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        transaction.setUserId(USER_ID);
        transaction.setChannel("BARCODE");
        String initiativeId = transaction.getInitiativeId();
        Map<String, String> additionalProperties = Map.of("customField", "customValue", "productType", "DIGITAL");
        AuthBarCodePaymentDTO authBarCodePaymentDTO = AuthBarCodePaymentDTO.builder()
                .amountCents(AMOUNT_CENTS)
                .idTrxAcquirer("ID_TRX_ACQUIRER")
                .additionalProperties(additionalProperties)
                .build();
        AuthPaymentDTO authPaymentDTO = new AuthPaymentDTO();
        authPaymentDTO.setId(transaction.getId());
        authPaymentDTO.setInitiativeId(transaction.getInitiativeId());
        authPaymentDTO.setTrxCode(transaction.getTrxCode());
        authPaymentDTO.setRewardCents(100L);
        authPaymentDTO.setRewards(Map.of(transaction.getInitiativeId(), new it.gov.pagopa.payment.dto.Reward(transaction.getInitiativeId(), "ORG", 100L)));
        authPaymentDTO.setStatus(SyncTrxStatus.REWARDED);

        PointOfSaleDTO pointOfSaleDTO = PointOfSaleDTO.builder()
                .type(PointOfSaleTypeEnum.PHYSICAL)
                .franchiseName("Test Franchise")
                .businessName("Test Business")
                .fiscalCode("FISCALCODE123")
                .vatNumber("12345678901")
                .build();
        WalletDTO walletDTO = new WalletDTO();
        walletDTO.setFamilyId("FAMILY");
        var policy = new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(initiativeId, Instant.EPOCH),
                BeneficiaryBudgetKey.BeneficiaryType.NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.valueOf(100), null, null, "ORG");
        var budgetKey = new BeneficiaryBudgetKey(
                initiativeId, BeneficiaryBudgetKey.BeneficiaryType.NF, "FAMILY");

        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(TRX_CODE1, initiativeId)).thenReturn(transaction);
        when(barcodeBudgetService.appliesTo("BARCODE")).thenReturn(true);
        when(barcodeBudgetService.requirePolicy(initiativeId)).thenReturn(policy);
        when(barcodeBudgetService.resolveBudgetKey(policy, USER_ID, "FAMILY")).thenReturn(budgetKey);
        when(merchantConnector.getPointOfSale(MERCHANT_ID, POINTOFSALE_ID, initiativeId)).thenReturn(pointOfSaleDTO);
        when(commonAuthServiceMock.checkWalletStatusAndReturn(transaction.getInitiativeId(), USER_ID)).thenReturn(walletDTO);
        when(barcodeAuthorization.authorize(
                any(ExpectedTransaction.class), any(Preparation.class))).thenReturn(authPaymentDTO);

        AuthPaymentDTO result = barCodeAuthPaymentService.authPayment(initiativeId, TRX_CODE1, authBarCodePaymentDTO, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID);

        assertNotNull(result);
        ArgumentCaptor<Preparation> preparationCaptor = ArgumentCaptor.forClass(Preparation.class);
        verify(barcodeAuthorization).authorize(
                any(ExpectedTransaction.class), preparationCaptor.capture());
        assertEquals(additionalProperties, preparationCaptor.getValue().additionalProperties());
        verify(commonAuthServiceMock, never()).invokeRuleEngine(any());
        verify(commonAuthServiceMock, never()).checkTrxStatusToInvokePreAuth(any());
    }

    @Test
    void barCodeAuthPayment_rejectsNonBarcodeChannelWithoutCalculatorFallback() {
        Transaction transaction = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        transaction.setUserId(USER_ID);
        transaction.setChannel("QR");
        String initiativeId = transaction.getInitiativeId();
        AuthBarCodePaymentDTO request = AuthBarCodePaymentDTO.builder().amountCents(AMOUNT_CENTS).build();
        when(barCodeAuthorizationExpiredServiceMock
                .findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(TRX_CODE1, initiativeId))
                .thenReturn(transaction);

        assertThrows(OperationNotAllowedException.class,
                () -> barCodeAuthPaymentService.authPayment(
                        initiativeId, TRX_CODE1, request, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));

        verify(commonAuthServiceMock, never()).invokeRuleEngine(any());
        verifyNoInteractions(barcodeAuthorization, merchantConnector);
    }

    @Test
    void barCodeAuthPayment_invalidAmount() {
        AuthBarCodePaymentDTO dto = AuthBarCodePaymentDTO.builder().amountCents(0L).build();
        TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                () -> barCodeAuthPaymentService.authPayment("initiativeId", TRX_CODE1, dto, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));
        assertEquals(PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID, ex.getCode());
    }

    @Test
    void barCodeAuthPayment_trxNotFound() {
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(eq(TRX_CODE1), anyString()))
                .thenReturn(null);
        AuthBarCodePaymentDTO dto = AuthBarCodePaymentDTO.builder().amountCents(1L).build();

        assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> barCodeAuthPaymentService.authPayment("initiativeId", TRX_CODE1, dto, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));
    }

    @Test
    void barCodeAuthPayment_initiativeIdMismatch() {
        String differentInitiativeId = "DIFFERENT_INITIATIVE";
        AuthBarCodePaymentDTO authBarCodePaymentDTO = AuthBarCodePaymentDTO.builder()
                .amountCents(AMOUNT_CENTS)
                .build();

        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(TRX_CODE1, differentInitiativeId))
                .thenThrow(new TransactionNotFoundOrExpiredException("Cannot find transaction"));

        assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> barCodeAuthPaymentService.authPayment(differentInitiativeId, TRX_CODE1, authBarCodePaymentDTO, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));
    }

    @Test
    void barCodeAuthPayment_negativeAmount() {
        AuthBarCodePaymentDTO dto = AuthBarCodePaymentDTO.builder().amountCents(-1L).build();
        TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                () -> barCodeAuthPaymentService.authPayment("initiativeId", TRX_CODE1, dto, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));
        assertEquals(PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID, ex.getCode());
    }

    @Test
    void barCodeAuthPayment_missingIdentifiers_invalidRequest() {
        AuthBarCodePaymentDTO dto = AuthBarCodePaymentDTO.builder().amountCents(1L).build();

        TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                () -> barCodeAuthPaymentService.authPayment(" ", TRX_CODE1, dto, MERCHANT_ID, POINTOFSALE_ID, ACQUIRER_ID));

        assertEquals(PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST, ex.getCode());
    }

    @Test
    void previewPayment_ok() {
        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        trx.setUserId(USER_ID);
        trx.setVoucherAmountCents(10_000L);
        OffsetDateTime trxEndDate = OffsetDateTime.parse("2026-12-10T16:00:00+01:00");
        trx.setTrxEndDate(trxEndDate);
        String initiativeId = trx.getInitiativeId();
        stubPaymentBudget(trx);
        Map<String, String> additionalProperties = Map.of("customField", "customValue", "productType", "DIGITAL");
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(initiativeId))).thenReturn(trx);
        when(decryptRestConnector.getPiiByToken(any())).thenReturn(new DecryptCfDTO("Pii"));

        PreviewPaymentResultDTO result = barCodeAuthPaymentService.previewPayment(initiativeId, "trxCode", additionalProperties, 90000L);
        assertNotNull(result);
        assertEquals(additionalProperties, result.getAdditionalProperties());
        assertEquals(9_000L, result.getRewardCents());
        verify(commonAuthServiceMock).checkWalletStatusAndReturn(initiativeId, USER_ID);
        verify(barcodeBudgetService).resolveBudgetKey(any(BarcodeRewardPolicy.class), eq(USER_ID), eq("FAMILY"));
        verify(commonAuthServiceMock, never()).previewPayment(any(), any());
        assertEquals(trxEndDate, result.getTrxEndDate());
    }

    @Test
    void previewPayment_invalidStatus_throwsOperationNotAllowed() {
        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.REFUNDED);
        String initiativeId = trx.getInitiativeId();
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(initiativeId))).thenReturn(trx);

        OperationNotAllowedException ex = assertThrows(OperationNotAllowedException.class,
                () -> barCodeAuthPaymentService.previewPayment(initiativeId, "trxCode", Map.of(), 90000L));

        assertEquals(PaymentConstants.ExceptionCode.TRX_OPERATION_NOT_ALLOWED, ex.getCode());
        verifyNoInteractions(barcodeBudgetService);
        verify(commonAuthServiceMock, never()).previewPayment(any(), any());
    }

    @Test
    void previewPayment_alreadyAuthorizedDoesNotQuoteAgain() {
        var trx = TransactionFaker.mockInstance(1, SyncTrxStatus.AUTHORIZED);
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(trx.getInitiativeId()))).thenReturn(trx);

        String initiativeId = trx.getInitiativeId();
        assertThrows(TransactionAlreadyAuthorizedException.class,
                () -> barCodeAuthPaymentService.previewPayment(initiativeId, "trxCode", Map.of(), 90000L));
        verifyNoInteractions(barcodeBudgetService);
    }

    @Test
    void previewPayment_negativeReward() {
        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        trx.setUserId(USER_ID);
        trx.setVoucherAmountCents(10_000L);
        String initiativeId = trx.getInitiativeId();
        stubPaymentBudget(trx);
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(initiativeId))).thenReturn(trx);

        try (MockedStatic<BarcodeRewardEvaluator> evaluator = mockStatic(BarcodeRewardEvaluator.class)) {
            evaluator.when(() -> BarcodeRewardEvaluator.evaluate(
                    any(BarcodeRewardPolicy.class), anyLong(), any(), any(Budget.class), any(Voucher.class)))
                    .thenReturn(new Evaluation(Outcome.REWARDED, -1L, 0L));

            TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                    () -> barCodeAuthPaymentService.previewPayment(initiativeId, "trxCode", Map.of(), 1_000L));

            assertEquals(PaymentConstants.ExceptionCode.REWARD_NOT_VALID, ex.getCode());
        }
        verify(decryptRestConnector, never()).getPiiByToken(any());
    }

    @Test
    void previewPayment_negativeResidualAmount() {
        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        trx.setUserId(USER_ID);
        trx.setVoucherAmountCents(10_000L);
        String initiativeId = trx.getInitiativeId();
        stubPaymentBudget(trx);
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(initiativeId))).thenReturn(trx);

        try (MockedStatic<BarcodeRewardEvaluator> evaluator = mockStatic(BarcodeRewardEvaluator.class)) {
            evaluator.when(() -> BarcodeRewardEvaluator.evaluate(
                    any(BarcodeRewardPolicy.class), anyLong(), any(), any(Budget.class), any(Voucher.class)))
                    .thenReturn(new Evaluation(Outcome.REWARDED, 50_000L, 0L));

            TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                    () -> barCodeAuthPaymentService.previewPayment(initiativeId, "trxCode", Map.of(), 1_000L));

            assertEquals(PaymentConstants.ExceptionCode.REWARD_NOT_VALID, ex.getCode());
        }
        verify(decryptRestConnector, never()).getPiiByToken(any());
    }

    @Test
    void previewPayment_initiativeIdMismatch() {
        String differentInitiativeId = "DIFFERENT_INITIATIVE";
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), eq(differentInitiativeId)))
                .thenThrow(new TransactionNotFoundOrExpiredException("Cannot find transaction"));

        assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> barCodeAuthPaymentService.previewPayment(differentInitiativeId, "trxCode", Map.of(), 90000L));
    }

    @Test
    void previewPayment_trxNotFound() {
        when(barCodeAuthorizationExpiredServiceMock.findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                anyString(), anyString()))
                .thenThrow(new TransactionNotFoundOrExpiredException("Cannot find transaction"));

        assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> barCodeAuthPaymentService.previewPayment("initiativeId", TRX_CODE1, Map.of(), 90000L));
    }

    @Test
    void previewPayment_missingIdentifiers_invalidRequest() {
        TransactionInvalidException ex = assertThrows(TransactionInvalidException.class,
                () -> barCodeAuthPaymentService.previewPayment("initiativeId", " ", Map.of(), 90000L));

        assertEquals(PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST, ex.getCode());
    }

    private void stubPaymentBudget(Transaction transaction) {
        String initiativeId = transaction.getInitiativeId();
        var key = new BeneficiaryBudgetKey(initiativeId, BeneficiaryBudgetKey.BeneficiaryType.PF, USER_ID);
        var policy = new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(initiativeId, Instant.parse("2026-11-30T09:00:00Z")),
                BeneficiaryBudgetKey.BeneficiaryType.PF, LocalDate.MIN, LocalDate.MAX, BigDecimal.TEN, null, null);
        var wallet = WalletDTO.builder().familyId("FAMILY").build();
        when(barcodeBudgetService.requirePolicy(initiativeId)).thenReturn(policy);
        when(commonAuthServiceMock.checkWalletStatusAndReturn(initiativeId, USER_ID)).thenReturn(wallet);
        when(barcodeBudgetService.resolveBudgetKey(policy, USER_ID, wallet.getFamilyId())).thenReturn(key);
        when(barcodeBudgetService.readBudget(key)).thenReturn(new BeneficiaryBudget(key, 1_000_000L, 0L, 0L, 0L));
    }
}
