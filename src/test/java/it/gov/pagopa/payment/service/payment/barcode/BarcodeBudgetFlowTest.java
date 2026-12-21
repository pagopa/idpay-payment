package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.connector.rest.reward.RewardCalculatorConnector;
import it.gov.pagopa.payment.connector.rest.wallet.WalletConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.dto.DecryptCfDTO;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.InitiativeRewardType;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.InitiativeInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.exception.custom.UserSuspendedException;
import it.gov.pagopa.payment.exception.custom.VoucherAmountExceedsBalanceException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.service.payment.TransactionService;
import it.gov.pagopa.payment.service.payment.barcode.expired.BarCodeAuthorizationExpiredServiceImpl;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationResolver;
import it.gov.pagopa.payment.service.payment.barcode.validation.NoOpBarCodeAdditionalPropertiesValidationStrategy;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.utils.AuditUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.AMOUNT_NOT_VALID;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BarcodeBudgetFlowTest {
    private static final String ID = "initiative";
    private static final String USER = "user";
    private static final String CODE = "barcode";
    private static final Instant REVISION = Instant.parse("2026-11-30T09:00:00Z");
    private static final BeneficiaryBudgetKey KEY = new BeneficiaryBudgetKey(ID, NF, "family");

    @Mock private BarcodeRewardPolicyRepository policies;
    @Mock private BeneficiaryBudgetRepository budgets;
    @Mock private RewardRuleRepository rules;
    @Mock private WalletConnector wallet;
    @Mock private TransactionService transactionService;
    @Mock private TransactionRepository transactions;
    @Mock private RewardCalculatorConnector calculator;
    @Mock private DecryptRestConnector decrypt;
    @Mock private AuditUtilities audit;

    @ParameterizedTest
    @CsvSource(value = {"false, null, 500, 15", "false, 500, 500, 15",
            "false, 200, 200, 15", "true, 501, 500, 15"}, nullValues = "null")
    void issuesUnifiedVoucherUsingPaymentFunds(boolean v1, Long selected, long cap, int minutes) {
        stubIssuanceRule();
        stubBudget(500);
        var service = creation();

        var request = new TransactionBarCodeCreationRequest(ID, selected);
        TransactionBarCodeResponse response = v1 ? service.createLegacyTransaction(request, TRX_CHANNEL_BARCODE, USER)
                : service.createTransaction(request, TRX_CHANNEL_BARCODE, USER);

        var saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionService).generateTrxCodeAndSave(saved.capture(), anyString());
        assertEquals(cap, saved.getValue().getVoucherAmountCents());
        assertEquals(false, saved.getValue().getExtendedAuthorization());
        assertEquals(cap, response.getVoucherAmountCents());
        assertEquals(500L, response.getResidualBudgetCents());
        assertEquals(minutes * 60L, response.getTrxExpirationSeconds());
        verify(budgets).findByKey(KEY);
        verifyNoMoreInteractions(budgets);
        verify(rules).findById(ID);
        verify(rules, never()).findPublishedRule(anyString(), any(Instant.class));
        verify(wallet).getWallet(ID, USER);
        verifyNoInteractions(policies, calculator);
    }

    @ParameterizedTest
    @CsvSource(value = {"false, 200", "null, 200", "false, -1", "null, 501"}, nullValues = "null")
    void ignoresSelectedCapWhenDynamicVoucherIsDisabledOrUnconfigured(Boolean dynamicVoucherEnabled, Long selectedCap) {
        var rule = issuanceRule();
        rule.getInitiativeConfig().setDynamicVoucherEnabled(dynamicVoucherEnabled);
        when(rules.findById(ID)).thenReturn(Optional.of(rule));
        stubBudget(500);
        var response = creation()
                .createTransaction(new TransactionBarCodeCreationRequest(ID, selectedCap), TRX_CHANNEL_BARCODE, USER);
        assertEquals(500L, response.getVoucherAmountCents());
        assertEquals(500L, response.getResidualBudgetCents());
        assertEquals(900L, response.getTrxExpirationSeconds());
    }

    @ParameterizedTest
    @CsvSource(value = {"null, 300", "0, 300", "-1, 300"}, nullValues = "null")
    void legacyIssuanceFallsBackToDefaultDurationWhenConfiguredMinutesAreNotPositive(
            Integer configuredMinutes, long expectedExpirationSeconds) {
        var rule = issuanceRule();
        rule.getInitiativeConfig().setAuthorizationExpirationMinutes(configuredMinutes);
        when(rules.findById(ID)).thenReturn(Optional.of(rule));
        stubBudget(500);

        var response = creation().createLegacyTransaction(
                new TransactionBarCodeCreationRequest(ID, 600L), TRX_CHANNEL_BARCODE, USER);

        assertEquals(500L, response.getVoucherAmountCents());
        assertEquals(expectedExpirationSeconds, response.getTrxExpirationSeconds());
    }

    @ParameterizedTest
    @CsvSource({"0, 500, INVALID", "-1, 500, INVALID", "501, 500, ABOVE", "1, 0, EXHAUSTED"})
    void invalidSelectionsAndExhaustionDoNotIssue(long requested, long available, String reason) {
        stubIssuanceRule();
        stubBudget(available);
        var service = creation();
        var exceptionType = switch (reason) {
            case "INVALID" -> TransactionInvalidException.class;
            case "ABOVE" -> VoucherAmountExceedsBalanceException.class;
            case "EXHAUSTED" -> BudgetExhaustedException.class;
            default -> throw new AssertionError(reason);
        };
        assertThrows(exceptionType, () ->
                service.createTransaction(new TransactionBarCodeCreationRequest(ID, requested), TRX_CHANNEL_BARCODE, USER));
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void previewRereadsTheCurrentPaymentBudgetOnEveryEvaluation() {
        stubTransaction(false);
        stubPublication(REVISION, null);
        stubEligibleWallet();
        when(budgets.findByKey(KEY)).thenReturn(Optional.of(budget(150)), Optional.of(budget(60)), Optional.of(budget(0)));
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));
        var service = preview();

        var first = service.previewPayment(ID, CODE, Map.of(), 1_000L);
        assertEquals(SyncTrxStatus.REWARDED, first.getStatus());
        assertEquals(150L, first.getRewardCents());
        assertEquals(850L, first.getResidualAmountCents());
        assertEquals(60L, service.previewPayment(ID, CODE, Map.of(), 1_000L).getRewardCents());
        var exhausted = service.previewPayment(ID, CODE, Map.of(), 1_000L);
        assertEquals(SyncTrxStatus.REJECTED, exhausted.getStatus());
        assertEquals(0L, exhausted.getRewardCents());
        assertEquals("PII", first.getUserId());
        verify(budgets, times(3)).findByKey(KEY);
        verify(transactions, times(3)).findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(
                eq(CODE), eq(ID), any(OffsetDateTime.class), eq(SyncTrxStatus.CANCELLED));
        verifyNoMoreInteractions(budgets, transactions);
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void previewDoesNotWriteToTheTransactionOrPaymentBudget() {
        var trx = stubTransaction(false);
        trx.setAdditionalProperties(Map.of("original", "value"));
        stubPublication(REVISION, null);
        stubBudget(150);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview().previewPayment(ID, CODE, Map.of(), 1_000L);

        assertEquals(SyncTrxStatus.REWARDED, result.getStatus());
        assertEquals(150L, result.getRewardCents());
        assertEquals(300L, trx.getVoucherAmountCents());
        assertNull(trx.getAmountCents());
        assertNull(trx.getTrxChargeDate());
        assertEquals(Map.of("original", "value"), trx.getAdditionalProperties());
        verify(budgets).findByKey(KEY);
        verify(transactions).findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(
                eq(CODE), eq(ID), any(OffsetDateTime.class), eq(SyncTrxStatus.CANCELLED));
        verifyNoMoreInteractions(budgets, transactions);
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void expiredBarcodeCannotBePreviewedOrEvaluated() {
        when(transactions.findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(
                eq(CODE), eq(ID), any(OffsetDateTime.class), eq(SyncTrxStatus.CANCELLED)))
                .thenReturn(Optional.empty());

        var service = preview();
        assertThrows(TransactionNotFoundOrExpiredException.class,
                () -> service.previewPayment(ID, CODE, Map.of(), 1_000L));

        verify(transactions).findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(
                eq(CODE), eq(ID), any(OffsetDateTime.class), eq(SyncTrxStatus.CANCELLED));
        verifyNoInteractions(policies, budgets, wallet, decrypt, calculator);
    }

    @Test
    void unifiedPreviewUsesTheValidatedProductAndConfiguredProductCap() {
        stubTransaction(false);
        stubPublication(REVISION, Map.of("DIGITAL", 100L));
        stubBudget(500);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview()
                .previewPayment(ID, CODE, Map.of("productType", "DIGITAL"), 1_000L);
        assertEquals(100L, result.getRewardCents());
        assertEquals(Map.of("productType", "DIGITAL"), result.getAdditionalProperties());
        verifyNoInteractions(calculator);
    }

    @Test
    void unifiedPreviewAppliesThePublishedCountLimitWithoutWritingTheBudget() {
        stubTransaction(false);
        when(policies.getPublishedPolicy(ID)).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(ID, REVISION), NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.valueOf(70), null,
                1L));
        stubBudget(500);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview()
                .previewPayment(ID, CODE, Map.of(), 1_000L);

        assertEquals(SyncTrxStatus.REJECTED, result.getStatus());
        assertEquals(0L, result.getRewardCents());
        verify(budgets).findByKey(KEY);
        verifyNoMoreInteractions(budgets);
        verifyNoInteractions(calculator);
    }

    @Test
    void previewAfterPublishedInitiativeEndDateIsRejectedBeforeBudgetEvaluation() {
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Rome"));
        stubTransaction(false);
        when(policies.getPublishedPolicy(ID)).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(ID, REVISION), NF, today.minusDays(1), today.minusDays(1),
                BigDecimal.valueOf(70), null, null));
        stubEligibleWallet();
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview().previewPayment(ID, CODE, Map.of(), 1_000L);

        assertEquals(SyncTrxStatus.REJECTED, result.getStatus());
        assertEquals(0L, result.getRewardCents());
        verifyNoInteractions(budgets, calculator);
    }

    @Test
    void extendedPreviewUsesPaymentBudget() {
        stubTransaction(true);
        stubPublication(REVISION, null);
        stubBudget(500);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var service = preview();
        assertEquals(300L, service.previewPayment(ID, CODE, Map.of(), 1_000L).getRewardCents());
        verify(budgets).findByKey(KEY);
        verifyNoInteractions(calculator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rewardEvaluationRequiresAStoredVoucherCapForEveryBarcodeType(boolean extended) {
        var transaction = stubTransaction(extended);
        transaction.setVoucherAmountCents(null);
        stubPublication(REVISION, null);
        stubBudget(500);
        var service = preview();

        var error = assertThrows(TransactionInvalidException.class,
                () -> service.previewPayment(ID, CODE, Map.of(), 1_000L));

        assertEquals(AMOUNT_NOT_VALID, error.getCode());
        verify(budgets).findByKey(KEY);
        verifyNoInteractions(calculator);
    }

    @Test
    void extendedIssuanceAssignsAvailableBudgetWhenNoCapIsRequested() {
        when(rules.findById(ID)).thenReturn(Optional.of(issuanceRule()));
        stubBudget(500);

        var request = new TransactionBarCodeCreationRequest(ID, null);
        var response = creation().createExtendedTransaction(request, TRX_CHANNEL_BARCODE, USER);

        assertEquals(500L, request.getVoucherAmountCents());
        var saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionService).generateTrxCodeAndSave(saved.capture(), anyString());
        assertEquals(500L, saved.getValue().getVoucherAmountCents());
        assertTrue(saved.getValue().getExtendedAuthorization());
        assertEquals(500L, response.getVoucherAmountCents());
        verify(budgets).findByKey(KEY);
        verify(wallet).getWallet(ID, USER);
        verifyNoInteractions(policies, calculator);
    }

    @Test
    void extendedIssuanceRemainsUnchanged() {
        when(rules.findById(ID)).thenReturn(Optional.of(issuanceRule()));
        var result = creation()
                .createExtendedTransaction(new TransactionBarCodeCreationRequest(ID, 123L), TRX_CHANNEL_BARCODE, USER);
        var saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionService).generateTrxCodeAndSave(saved.capture(), anyString());
        assertEquals(true, saved.getValue().getExtendedAuthorization());
        assertEquals(123L, result.getVoucherAmountCents());
        verifyNoInteractions(policies, budgets, wallet, calculator);
    }

    @Test
    void previewFailsClosedWithoutAPublishedPolicy() {
        stubTransaction(false).setExtendedAuthorization(null);
        when(policies.getPublishedPolicy(ID)).thenThrow(new IllegalStateException("Missing or unsupported policy"));
        String code = "PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE";
        assertPolicyUnavailable(code, () -> preview().previewPayment(ID, CODE, Map.of(), 1_000L));
        verifyNoInteractions(budgets, rules, wallet, transactionService, calculator);
    }

    @Test
    void issuanceFailsClosedWhenBeneficiaryTypeIsMissing() {
        var rule = issuanceRule();
        rule.getInitiativeConfig().setBeneficiaryType(null);
        when(rules.findById(ID)).thenReturn(Optional.of(rule));
        assertPolicyUnavailable("PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE", () ->
                creation().createTransaction(new TransactionBarCodeCreationRequest(ID, null), TRX_CHANNEL_BARCODE, USER));
        verifyNoInteractions(policies, budgets, wallet, calculator, transactionService);
    }

    @Test
    void issuanceChecksInitiativeValidityFromTheInitiativeConfig() {
        var rule = issuanceRule();
        rule.getInitiativeConfig().setStartDate(LocalDate.now(ZoneId.of("Europe/Rome")).plusDays(1));
        when(rules.findById(ID)).thenReturn(Optional.of(rule));

        var request = new TransactionBarCodeCreationRequest(ID, null);
        var service = creation();
        assertThrows(InitiativeInvalidException.class, () -> service
                .createTransaction(request, TRX_CHANNEL_BARCODE, USER));

        verify(rules).findById(ID);
        verifyNoInteractions(policies, budgets, wallet, calculator, transactionService);
    }

    @Test
    void missingFamilyIdDoesNotFallBackToTheIndividualKey() {
        stubTransaction(false);
        stubPublication(REVISION, null);
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().amountCents(9_999L).build());
        assertCode("PAYMENT_BARCODE_BUDGET_BENEFICIARY_UNAVAILABLE", () ->
                preview().previewPayment(ID, CODE, Map.of(), 1_000L));
        verifyNoInteractions(budgets, calculator);
    }

    @Test
    void missingPaymentBudgetDoesNotFallBackToWalletFunds() {
        stubIssuanceRule();
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().familyId("family").amountCents(9_999L).build());
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () ->
                creation()
                        .createTransaction(new TransactionBarCodeCreationRequest(ID, null), TRX_CHANNEL_BARCODE, USER));
        verify(budgets).findByKey(KEY);
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void walletEligibilityStillAppliesBeforeTheBudgetRead() {
        stubIssuanceRule();
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().familyId("family").status("SUSPENDED").build());
        var request = new TransactionBarCodeCreationRequest(ID, null);
        var service = creation();
        assertThrows(UserSuspendedException.class, () -> service
                .createTransaction(request, TRX_CHANNEL_BARCODE, USER));
        verifyNoInteractions(budgets, calculator, transactionService);
    }

    private CommonAuthServiceImpl commonAuth() {
        return new CommonAuthServiceImpl(transactions, calculator, audit, wallet, null, null) {};
    }

    private BarcodeBudgetService inputs() {
        return new BarcodeBudgetService(new BarcodeBudgetPolicyService(policies), budgets);
    }

    private BarCodeCreationServiceImpl creation() {
        var commonAuth = commonAuth();
        return new BarCodeCreationServiceImpl(rules, audit, new TransactionMapper(5, 5, "", ""),
                transactionService, commonAuth, inputs(), 5, 14400);
    }

    private BarCodeAuthPaymentServiceImpl preview() {
        var commonAuth = commonAuth();
        var validation = new BarCodeAdditionalPropertiesValidationResolver(
                List.of(new NoOpBarCodeAdditionalPropertiesValidationStrategy()), new BarCodeAdditionalPropertiesValidationProperties());
        var expiredService = new BarCodeAuthorizationExpiredServiceImpl(transactions, 15, calculator, audit);
        return new BarCodeAuthPaymentServiceImpl(
                expiredService, null, commonAuth, decrypt, validation, inputs(), null, audit);
    }

    private void stubPublication(Instant revision, Map<String, Long> productCaps) {
        when(policies.getPublishedPolicy(ID)).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(ID, revision), NF, LocalDate.MIN, LocalDate.MAX,
                BigDecimal.valueOf(70), productCaps, null));
    }

    private void stubIssuanceRule() {
        when(rules.findById(ID)).thenReturn(Optional.of(issuanceRule()));
    }

    private RewardRule issuanceRule() {
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Rome"));
        return RewardRule.builder().id(ID)
                .initiativeConfig(InitiativeConfig.builder().initiativeId(ID).initiativeName("Initiative")
                        .initiativeRewardType(InitiativeRewardType.DISCOUNT)
                        .beneficiaryType(NF)
                        .startDate(today.minusDays(1)).endDate(today.plusDays(1)).dynamicVoucherEnabled(true)
                        .authorizationExpirationMinutes(15).build()).build();
    }

    private Transaction stubTransaction(boolean extended) {
        var trx = Transaction.builder().initiativeId(ID).userId(USER).trxCode(CODE).trxDate(OffsetDateTime.now())
                .channel(TRX_CHANNEL_BARCODE).extendedAuthorization(extended).voucherAmountCents(300L)
                .status(SyncTrxStatus.CREATED).build();
        when(transactions.findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(
                eq(CODE), eq(ID), any(OffsetDateTime.class), eq(SyncTrxStatus.CANCELLED))).thenReturn(Optional.of(trx));
        return trx;
    }

    private void stubBudget(long available) {
        stubEligibleWallet();
        when(budgets.findByKey(KEY)).thenReturn(Optional.of(budget(available)));
    }

    private void stubEligibleWallet() {
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().familyId("family").amountCents(0L).build());
    }

    private static BeneficiaryBudget budget(long available) {
        return new BeneficiaryBudget(KEY, 1_000, 1_000 - available, 1, 2);
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable operation) {
        assertEquals(code, assertThrows(ClientExceptionWithBody.class, operation).getCode());
    }

    private static void assertPolicyUnavailable(String code, org.junit.jupiter.api.function.Executable operation) {
        assertEquals(code, assertThrows(BeneficiaryBudgetPolicyUnavailableException.class, operation).getCode());
    }
}
