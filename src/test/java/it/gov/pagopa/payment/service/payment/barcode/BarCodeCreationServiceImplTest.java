package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.connector.rest.wallet.WalletConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.controller.payment.BarCodePaymentControllerImpl;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.InitiativeRewardType;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.InitiativeInvalidException;
import it.gov.pagopa.payment.exception.custom.InitiativeNotfoundException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.UserNotOnboardedException;
import it.gov.pagopa.payment.exception.custom.VoucherAmountExceedsBalanceException;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.service.payment.BarCodePaymentServiceImpl;
import it.gov.pagopa.payment.service.payment.TransactionService;
import it.gov.pagopa.payment.service.pdf.PdfService;
import it.gov.pagopa.payment.test.fakers.TransactionBarCodeResponseFaker;
import it.gov.pagopa.payment.test.fakers.TransactionFaker;
import it.gov.pagopa.payment.test.fakers.WalletDTOFaker;
import it.gov.pagopa.payment.utils.AuditUtilities;
import it.gov.pagopa.payment.utils.RewardConstants;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@ExtendWith(MockitoExtension.class)
class BarCodeCreationServiceImplTest {
    public static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Rome"));
    @Mock
    private RewardRuleRepository rewardRuleRepository;
    @Mock
    private AuditUtilities auditUtilitiesMock;
    @Mock
    private TransactionMapper transactionMapper;
    @Mock
    private WalletConnector walletConnector;
    @Mock
    private TransactionService transactionServiceMock;

    private static final String INITIATIVE_NAME = "INITIATIVE_NAME";

    BarCodeCreationServiceImpl barCodeCreationService;

    int authorizationExpirationMinutes = 5;
    int extendedAuthorizationExpirationMinutes = 14400;

    @BeforeEach
    void setUp() {
        barCodeCreationService =
                new BarCodeCreationServiceImpl(
                        rewardRuleRepository,
                        auditUtilitiesMock,
                        transactionMapper,
                        walletConnector,
                        transactionServiceMock,
                        authorizationExpirationMinutes,
                        extendedAuthorizationExpirationMinutes);
    }

    @ParameterizedTest
    @MethodSource("standardVoucherCases")
    void createTransaction(Boolean enabled, Long requestedCents, Integer configuredMinutes,
                           long expectedCents, int expectedMinutes) {
        String channel = RewardConstants.TRX_CHANNEL_BARCODE;
        stubStandardVoucher(enabled, configuredMinutes);
        TransactionMapper realMapper = new TransactionMapper(authorizationExpirationMinutes, 5, "", "");
        BarCodeCreationServiceImpl service = new BarCodeCreationServiceImpl(
                rewardRuleRepository, auditUtilitiesMock, realMapper, walletConnector, transactionServiceMock,
                authorizationExpirationMinutes, extendedAuthorizationExpirationMinutes);

        TransactionBarCodeResponse result = service.createTransaction(
                new TransactionBarCodeCreationRequest("INITIATIVEID", requestedCents), channel, "USERID");

        ArgumentCaptor<Transaction> saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionServiceMock).generateTrxCodeAndSave(saved.capture(), anyString());
        Transaction transaction = saved.getValue();
        Assertions.assertEquals(expectedCents, transaction.getVoucherAmountCents());
        Assertions.assertEquals(SyncTrxStatus.CREATED, transaction.getStatus());
        Assertions.assertNull(transaction.getAmountCents());
        Assertions.assertEquals(transaction.getTrxDate().plusMinutes(expectedMinutes), transaction.getTrxEndDate());
        Assertions.assertEquals(expectedCents, result.getVoucherAmountCents());
        Assertions.assertEquals(500L, result.getResidualBudgetCents());
        Assertions.assertEquals(expectedMinutes * 60L, result.getTrxExpirationSeconds());
    }

    private static Stream<Arguments> standardVoucherCases() {
        return Stream.of(
                Arguments.of(true, 400L, 15, 400L, 15),
                Arguments.of(true, 500L, null, 500L, 5),
                Arguments.of(true, 400L, 0, 400L, 5),
                Arguments.of(true, null, 15, 500L, 15),
                Arguments.of(false, 600L, 15, 500L, 15),
                Arguments.of(null, null, 15, 500L, 15),
                Arguments.of(null, null, null, 500L, 5));
    }

    @ParameterizedTest
    @CsvSource({"v2,true,400,500", "v2,false,500,500", "v1,false,1000,1000", ",false,1000,1000"})
    void postUsesConfiguredDurationForEveryStandardVoucher(String apiVersion, boolean amountProvided,
                                                           int expectedAmountCents, int expectedBudgetCents) throws Exception {
        stubStandardVoucher(true, 12);
        TransactionMapper realMapper = new TransactionMapper(authorizationExpirationMinutes, 5, "", "");
        BarCodeCreationServiceImpl creationService = new BarCodeCreationServiceImpl(
                rewardRuleRepository, auditUtilitiesMock, realMapper, walletConnector, transactionServiceMock,
                authorizationExpirationMinutes, extendedAuthorizationExpirationMinutes);
        BarCodePaymentServiceImpl paymentService = new BarCodePaymentServiceImpl(
                creationService, mock(BarCodeCaptureService.class), mock(BarCodeAuthPaymentService.class), mock(RetrieveActiveBarcode.class));
        BarCodePaymentControllerImpl controller = new BarCodePaymentControllerImpl(paymentService, mock(PdfService.class));
        String body = amountProvided
                ? "{\"initiativeId\":\"INITIATIVEID\",\"voucherAmountCents\":400}"
                : "{\"initiativeId\":\"INITIATIVEID\"}";

        var request = post("/idpay/payment/bar-code")
                .header("x-user-id", "USERID")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (apiVersion != null) {
            request.header("X-API-Version", apiVersion);
        }

        standaloneSetup(controller).build().perform(request)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.voucherAmountCents").value(expectedAmountCents))
                .andExpect(jsonPath("$.residualBudgetCents").value(expectedBudgetCents))
                .andExpect(jsonPath("$.trxExpirationSeconds").value(720));
    }

    @ParameterizedTest
    @CsvSource({"15,15", "0,5", "-1,5", ",5"})
    void createLegacyTransaction_UsesInitialBudgetAndResolvesDuration(Integer configuredMinutes, int expectedMinutes) {
        stubStandardVoucher(true, configuredMinutes);
        TransactionMapper realMapper = new TransactionMapper(authorizationExpirationMinutes, 5, "", "");
        BarCodeCreationServiceImpl service = new BarCodeCreationServiceImpl(
                rewardRuleRepository, auditUtilitiesMock, realMapper, walletConnector, transactionServiceMock,
                authorizationExpirationMinutes, extendedAuthorizationExpirationMinutes);

        TransactionBarCodeResponse response = service.createLegacyTransaction(
                new TransactionBarCodeCreationRequest("INITIATIVEID", 600L), RewardConstants.TRX_CHANNEL_BARCODE, "USERID");

        ArgumentCaptor<Transaction> saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionServiceMock).generateTrxCodeAndSave(saved.capture(), anyString());
        Transaction transaction = saved.getValue();
        Assertions.assertEquals(1000L, transaction.getVoucherAmountCents());
        Assertions.assertEquals(transaction.getTrxDate().plusMinutes(expectedMinutes), transaction.getTrxEndDate());
        Assertions.assertEquals(1000L, response.getVoucherAmountCents());
        Assertions.assertEquals(1000L, response.getResidualBudgetCents());
        Assertions.assertEquals(expectedMinutes * 60L, response.getTrxExpirationSeconds());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void createTransaction_RejectsNonPositiveRequestedAmount(long requestedCents) {
        stubStandardVoucher(true, null);
        TransactionBarCodeCreationRequest request = new TransactionBarCodeCreationRequest("INITIATIVEID", requestedCents);

        TransactionInvalidException error = Assertions.assertThrows(TransactionInvalidException.class,
                () -> barCodeCreationService.createTransaction(request, RewardConstants.TRX_CHANNEL_BARCODE, "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID, error.getCode());
        verifyNoInteractions(transactionMapper, transactionServiceMock);
    }

    @Test
    void createTransaction_RejectsRequestedAmountAboveBalance() {
        stubStandardVoucher(true, null);
        TransactionBarCodeCreationRequest request = new TransactionBarCodeCreationRequest("INITIATIVEID", 600L);

        VoucherAmountExceedsBalanceException error = Assertions.assertThrows(VoucherAmountExceedsBalanceException.class,
                () -> barCodeCreationService.createTransaction(request, RewardConstants.TRX_CHANNEL_BARCODE, "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.VOUCHER_AMOUNT_EXCEEDS_BALANCE, error.getCode());
        verifyNoInteractions(transactionMapper, transactionServiceMock);
    }

    private void stubStandardVoucher(Boolean enabled, Integer configuredMinutes) {
        RewardRule rule = buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT);
        rule.getInitiativeConfig().setDynamicVoucherEnabled(enabled);
        rule.getInitiativeConfig().setAuthorizationExpirationMinutes(configuredMinutes);
        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(rule));

        WalletDTO wallet = WalletDTOFaker.mockInstance(1, "REFUNDABLE");
        wallet.setAmountCents(500L);
        wallet.setInitialAmountCents(1000L);
        when(walletConnector.getWallet("INITIATIVEID", "USERID")).thenReturn(wallet);
    }

    private RewardRule buildRule(String initiativeid, InitiativeRewardType initiativeRewardType) {
        return RewardRule.builder().id(initiativeid)
                .initiativeConfig(InitiativeConfig.builder()
                        .initiativeId(initiativeid)
                        .initiativeRewardType(initiativeRewardType)
                        .initiativeName(INITIATIVE_NAME)
                        .startDate(TODAY.minusDays(1))
                        .endDate(TODAY.plusDays(1))
                        .build())
                .build();
    }

    @Test
    void createTransaction_InitiativeNotFound() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.empty());

        InitiativeNotfoundException result =
                Assertions.assertThrows(
                        InitiativeNotfoundException.class,
                        () ->
                                barCodeCreationService.createTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_NOT_FOUND, result.getCode());
    }

    @Test
    void createTransaction_InitiativeNotDiscount() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.REFUND)));

        InitiativeNotfoundException result =
                Assertions.assertThrows(
                        InitiativeNotfoundException.class,
                        () ->
                                barCodeCreationService.createTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_NOT_DISCOUNT, result.getCode());
    }

    @ParameterizedTest
    @ValueSource(longs = {-100, 0})
    void createTransaction_UserBudgetExhausted(long budgetAmount) {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        WalletDTO walletDTO = WalletDTOFaker.mockInstance(1, "REFUNDABLE");
        walletDTO.setAmountCents(budgetAmount);
        walletDTO.setInitialAmountCents(1000L);

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT)));
        when(walletConnector.getWallet("INITIATIVEID", "USERID")).thenReturn(walletDTO);

        BudgetExhaustedException result =
                Assertions.assertThrows(
                        BudgetExhaustedException.class,
                        () ->
                                barCodeCreationService.createTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(String.format("Budget exhausted for the current user and initiative [%s]", trxCreationReq.getInitiativeId()), result.getMessage());
        verifyNoInteractions(transactionMapper, transactionServiceMock);
    }

    @Test
    void createTransaction_walletStatusUnsubscribed() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        WalletDTO walletDTO = WalletDTOFaker.mockInstance(1, PaymentConstants.WALLET_STATUS_UNSUBSCRIBED);
        walletDTO.setAmountCents(1000L);
        walletDTO.setInitialAmountCents(1000L);

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT)));
        when(walletConnector.getWallet("INITIATIVEID", "USERID")).thenReturn(walletDTO);

        UserNotOnboardedException result = Assertions.assertThrows(UserNotOnboardedException.class,
                () -> barCodeCreationService.createTransaction(trxCreationReq, RewardConstants.TRX_CHANNEL_BARCODE, "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.USER_UNSUBSCRIBED, result.getCode());
    }

    @Test
    void createTransaction_UserNotOnboarded() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT)));
        when(walletConnector.getWallet("INITIATIVEID", "USERID")).thenThrow(new UserNotOnboardedException(String.format("The current user is not onboarded on initiative [%s]", "INITIATIVEID"), true, null));

        UserNotOnboardedException result = Assertions.assertThrows(UserNotOnboardedException.class,
                () -> barCodeCreationService.createTransaction(trxCreationReq, RewardConstants.TRX_CHANNEL_BARCODE, "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.USER_NOT_ONBOARDED, result.getCode());
    }

    @ParameterizedTest
    @MethodSource("dateArguments")
    void createTransaction_InvalidDate(LocalDate invalidDate) {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        RewardRule rule = buildRuleWithInvalidDate(trxCreationReq, invalidDate);
        when(rewardRuleRepository.findById(trxCreationReq.getInitiativeId()))
                .thenReturn(Optional.of(rule));

        InitiativeInvalidException result =
                Assertions.assertThrows(
                        InitiativeInvalidException.class,
                        () ->
                                barCodeCreationService.createTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_INVALID_DATE, result.getCode());
    }

    private static Stream<Arguments> dateArguments() {
        return Stream.of(
                Arguments.of(TODAY.plusDays(1)),
                Arguments.of(TODAY.minusDays(1))
        );
    }

    private RewardRule buildRuleWithInvalidDate(TransactionBarCodeCreationRequest trxCreationReq, LocalDate invalidDate) {
        RewardRule rule = buildRule(trxCreationReq.getInitiativeId(), InitiativeRewardType.DISCOUNT);
        InitiativeConfig config = rule.getInitiativeConfig();

        if (invalidDate.isAfter(TODAY)) {
            config.setStartDate(invalidDate);
        } else {
            config.setEndDate(invalidDate);
        }
        rule.setInitiativeConfig(config);

        return rule;
    }

    @Test
    void createExtendedTransaction() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .voucherAmountCents(1000L)
                .build();

        TransactionBarCodeResponse trxCreated = TransactionBarCodeResponseFaker.mockInstance(1);
        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        trx.setExtendedAuthorization(true);

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT)));
        when(transactionMapper.transactionBarCodeCreationRequestToTransaction(
                any(TransactionBarCodeCreationRequest.class),
                eq(RewardConstants.TRX_CHANNEL_BARCODE),
                anyString(),
                anyString(),
                anyMap(),
                eq(true),
                isNull()))
                .thenReturn(trx);
        when(transactionMapper.transactionToTransactionBarCodeResponse(any(Transaction.class)))
                .thenReturn(trxCreated);

        TransactionBarCodeResponse result =
                barCodeCreationService.createExtendedTransaction(
                        trxCreationReq,
                        RewardConstants.TRX_CHANNEL_BARCODE,
                        "USERID");

        Assertions.assertNotNull(result);
        Assertions.assertEquals(trxCreated, result);
    }

    @Test
    void createExtendedTransaction_InitiativeNotFound() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.empty());

        InitiativeNotfoundException result =
                Assertions.assertThrows(
                        InitiativeNotfoundException.class,
                        () ->
                                barCodeCreationService.createExtendedTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_NOT_FOUND, result.getCode());
    }

    @Test
    void createExtendedTransaction_InitiativeNotDiscount() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.REFUND)));

        InitiativeNotfoundException result =
                Assertions.assertThrows(
                        InitiativeNotfoundException.class,
                        () ->
                                barCodeCreationService.createExtendedTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_NOT_DISCOUNT, result.getCode());
    }

    @ParameterizedTest
    @MethodSource("dateArguments")
    void createExtendedTransaction_InvalidDate(LocalDate invalidDate) {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .build();

        RewardRule rule = buildRuleWithInvalidDate(trxCreationReq, invalidDate);
        when(rewardRuleRepository.findById(trxCreationReq.getInitiativeId()))
                .thenReturn(Optional.of(rule));

        InitiativeInvalidException result =
                Assertions.assertThrows(
                        InitiativeInvalidException.class,
                        () ->
                                barCodeCreationService.createExtendedTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(PaymentConstants.ExceptionCode.INITIATIVE_INVALID_DATE, result.getCode());
    }

    @ParameterizedTest
    @ValueSource(longs = {-100, -1})
    void createExtendedTransaction_UserBudgetExhausted(long voucherAmountCents) {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .voucherAmountCents(voucherAmountCents)
                .build();

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT)));

        BudgetExhaustedException result =
                Assertions.assertThrows(
                        BudgetExhaustedException.class,
                        () ->
                                barCodeCreationService.createExtendedTransaction(
                                        trxCreationReq,
                                        RewardConstants.TRX_CHANNEL_BARCODE,
                                        "USERID"));

        Assertions.assertEquals(String.format("Budget exhausted for the current user and initiative [%s]", trxCreationReq.getInitiativeId()), result.getMessage());
    }

    @Test
    void shouldReturnTrxDatePlusAuthorizationMinutesWhenNotExtended() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(false);

        InitiativeConfig initiative = null;

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = trx.getTrxDate().plusMinutes(authorizationExpirationMinutes);
        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldUseInitiativeEndDateWhenExtendedAndInitiativeEndDateNotNull() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = new InitiativeConfig();
        LocalDate initiativeEndDate = LocalDate.now(ZoneId.of("Europe/Rome")).plusDays(1);
        initiative.setEndDate(initiativeEndDate);

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = expectedTrxEndDate(trx.getTrxDate(), initiativeEndDate);

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldReturnTrxDatePlusExtendedAuthorizationMinutesWhenExtendedAndInitiativeEndDateNotNull() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = new InitiativeConfig();
        LocalDate initiativeEndDate = LocalDate.now(ZoneId.of("Europe/Rome")).plusDays(10);
        initiative.setEndDate(initiativeEndDate);

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = expectedTrxEndDate(trx.getTrxDate(), initiativeEndDate);

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldReturnTrxDatePlusExtendedAuthorizationMinutesWhenExtendedAndInitiativeNull() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = null;

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = expectedTrxEndDate(trx.getTrxDate(), null);

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldReturnTrxDatePlusExtendedAuthorizationMinutesWhenExtendedAndInitiativeEndDateNull() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = new InitiativeConfig();

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = expectedTrxEndDate(trx.getTrxDate(), null);

        Assertions.assertEquals(expected, result);
    }

    // Mirrors BarCodeCreationServiceImpl#calculateTrxEndDate so the expected value is deterministic
    // and not affected by daylight-saving-time offset drift around the end-of-October transition.
    private OffsetDateTime expectedTrxEndDate(OffsetDateTime trxDate, LocalDate initiativeEndDate) {
        LocalDate localEndDate = initiativeEndDate != null ? initiativeEndDate : LocalDate.MAX;
        OffsetDateTime offsetEndDate = localEndDate.atStartOfDay(ZoneId.of("Europe/Rome")).toOffsetDateTime();
        if (!(offsetEndDate.minusMinutes(extendedAuthorizationExpirationMinutes).isBefore(trxDate))) {
            offsetEndDate = trxDate.plusMinutes(extendedAuthorizationExpirationMinutes);
        }
        return offsetEndDate.with(LocalTime.of(23, 59, 59));
    }

    @Test
    void shouldReturnTrxDatePlusVoucherDurationDaysWhenExtendedAndVoucherDurationDaysConfigured() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = new InitiativeConfig();
        initiative.setEndDate(LocalDate.now(ZoneId.of("Europe/Rome")).plusDays(60));
        initiative.setVoucherDurationDays(30);

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = trx.getTrxDate().plusDays(30)
                .with(LocalTime.of(23, 59, 59));

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldReturnTrxDatePlusVoucherDurationDaysWhenExtendedAndInitiativeEndDateNull() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = InitiativeConfig.builder().voucherDurationDays(30).build();

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = trx.getTrxDate().plusDays(30)
                .with(LocalTime.of(23, 59, 59));

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldUseInitiativeEndDateWhenExtendedAndVoucherDurationDaysExceedsInitiativeEndDate() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        LocalDate initiativeEndDate = LocalDate.now(ZoneId.of("Europe/Rome")).plusDays(20);
        InitiativeConfig initiative = InitiativeConfig.builder()
                .endDate(initiativeEndDate)
                .voucherDurationDays(30)
                .build();

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = initiativeEndDate.atStartOfDay(ZoneId.of("Europe/Rome")).toOffsetDateTime()
                .with(LocalTime.of(23, 59, 59));

        Assertions.assertEquals(expected, result);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void shouldFallbackToExtendedAuthorizationMinutesWhenVoucherDurationDaysNotPositive(int voucherDurationDays) {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(true);

        InitiativeConfig initiative = InitiativeConfig.builder().voucherDurationDays(voucherDurationDays).build();

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = trx.getTrxDate().plusMinutes(extendedAuthorizationExpirationMinutes)
                .with(LocalTime.of(23, 59, 59));

        Assertions.assertEquals(expected, result);
    }

    @Test
    void shouldIgnoreVoucherDurationDaysWhenNotExtended() {
        Transaction trx = new Transaction();
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setExtendedAuthorization(false);

        InitiativeConfig initiative = InitiativeConfig.builder().voucherDurationDays(30).build();

        OffsetDateTime result = barCodeCreationService.calculateTrxEndDate(trx, initiative);

        OffsetDateTime expected = trx.getTrxDate().plusMinutes(authorizationExpirationMinutes);
        Assertions.assertEquals(expected, result);
    }

    @Test
    void createExtendedTransaction_withVoucherDurationDays_setsTrxEndDate() {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequest.builder()
                .initiativeId("INITIATIVEID")
                .voucherAmountCents(1000L)
                .build();

        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        trx.setExtendedAuthorization(true);
        trx.setTrxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")));
        trx.setTrxEndDate(null);

        RewardRule rule = buildRule("INITIATIVEID", InitiativeRewardType.DISCOUNT);
        rule.getInitiativeConfig().setEndDate(TODAY.plusDays(60));
        rule.getInitiativeConfig().setVoucherDurationDays(30);

        when(rewardRuleRepository.findById("INITIATIVEID")).thenReturn(Optional.of(rule));
        when(transactionMapper.transactionBarCodeCreationRequestToTransaction(
                any(TransactionBarCodeCreationRequest.class),
                eq(RewardConstants.TRX_CHANNEL_BARCODE),
                anyString(),
                anyString(),
                anyMap(),
                eq(true),
                isNull()))
                .thenReturn(trx);
        when(transactionMapper.transactionToTransactionBarCodeResponse(any(Transaction.class)))
                .thenReturn(TransactionBarCodeResponseFaker.mockInstance(1));

        barCodeCreationService.createExtendedTransaction(
                trxCreationReq,
                RewardConstants.TRX_CHANNEL_BARCODE,
                "USERID");

        OffsetDateTime expected = trx.getTrxDate().plusDays(30).with(LocalTime.of(23, 59, 59));
        Assertions.assertEquals(expected, trx.getTrxEndDate());
    }
}
