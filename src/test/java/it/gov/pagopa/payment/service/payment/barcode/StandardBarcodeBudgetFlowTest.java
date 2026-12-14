package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarCodeAdditionalPropertiesValidationProperties;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.Initiative;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.Owner;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.VoucherMode;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.connector.rest.reward.RewardCalculatorConnector;
import it.gov.pagopa.payment.connector.rest.wallet.WalletConnector;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.DecryptCfDTO;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.InitiativeRewardType;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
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

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StandardBarcodeBudgetFlowTest {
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
    @CsvSource(value = {"PER_BARCODE, false, null, 500, 5", "PER_BARCODE, false, 500, 500, 15",
            "LEGACY, false, 200, 200, 15", "LEGACY, true, 501, 500, 5"}, nullValues = "null")
    void issuesUnifiedVoucherUsingPaymentFunds(VoucherMode manifestMode, boolean v1, Long selected, long cap, int minutes) {
        stubIssuanceRule();
        stubPublication(REVISION, null);
        stubBudget(500);
        var service = creation(Map.of(ID, paymentOwned(manifestMode)));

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
        verifyNoInteractions(calculator);
    }

    @Test
    void selectedCapDoesNotRequireDynamicVoucherConfigurationOrChangeDefaultExpiry() {
        var rule = issuanceRule();
        rule.getInitiativeConfig().setDynamicVoucherEnabled(false);
        when(rules.findPublishedRule(ID, REVISION)).thenReturn(Optional.of(rule));
        stubPublication(REVISION, null);
        stubBudget(500);
        var response = creation(Map.of(ID, paymentOwned(VoucherMode.LEGACY)))
                .createTransaction(new TransactionBarCodeCreationRequest(ID, 200L), TRX_CHANNEL_BARCODE, USER);
        assertEquals(200L, response.getVoucherAmountCents());
        assertEquals(500L, response.getResidualBudgetCents());
        assertEquals(300L, response.getTrxExpirationSeconds());
    }

    @ParameterizedTest
    @CsvSource({"0, 500, INVALID", "-1, 500, INVALID", "501, 500, ABOVE", "1, 0, EXHAUSTED"})
    void invalidSelectionsAndExhaustionDoNotIssue(long requested, long available, String reason) {
        stubIssuanceRule();
        stubPublication(REVISION, null);
        stubBudget(available);
        var service = creation(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)));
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
    void independentPreviewRereadsBalanceWithoutRevalidatingTheStoredCapOrMutatingTheTransaction() {
        var trx = stubTransaction(false);
        trx.setAdditionalProperties(Map.of("original", "value"));
        stubPublication(REVISION, null);
        stubEligibleWallet();
        when(budgets.findByKey(KEY)).thenReturn(Optional.of(budget(150)), Optional.of(budget(60)), Optional.of(budget(0)));
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));
        var service = preview(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)));

        var first = service.previewPayment(ID, CODE, Map.of(), 1_000L);
        assertEquals(SyncTrxStatus.REWARDED, first.getStatus());
        assertEquals(150L, first.getRewardCents());
        assertEquals(850L, first.getResidualAmountCents());
        assertEquals(60L, service.previewPayment(ID, CODE, Map.of(), 1_000L).getRewardCents());
        var exhausted = service.previewPayment(ID, CODE, Map.of(), 1_000L);
        assertEquals(SyncTrxStatus.REJECTED, exhausted.getStatus());
        assertEquals(0L, exhausted.getRewardCents());
        assertEquals("PII", first.getUserId());
        assertEquals(300L, trx.getVoucherAmountCents());
        assertNull(trx.getAmountCents());
        assertNull(trx.getTrxChargeDate());
        assertEquals(Map.of("original", "value"), trx.getAdditionalProperties());
        verify(budgets, times(3)).findByKey(KEY);
        verify(transactions, times(3)).findByTrxCodeAndInitiativeIdAndStatusNot(CODE, ID, SyncTrxStatus.CANCELLED);
        verifyNoMoreInteractions(budgets, transactions);
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void unifiedPreviewUsesTheValidatedProductAndPreviousReward() {
        var trx = stubTransaction(false);
        trx.setRewardCents(30L);
        stubPublication(REVISION, Map.of("DIGITAL", 100L));
        stubBudget(500);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)))
                .previewPayment(ID, CODE, Map.of("productType", "DIGITAL"), 1_000L);
        assertEquals(70L, result.getRewardCents());
        assertEquals(Map.of("productType", "DIGITAL"), result.getAdditionalProperties());
        verifyNoInteractions(calculator);
    }

    @Test
    void unifiedPreviewAppliesThePublishedCountLimitWithoutWritingTheBudget() {
        stubTransaction(false);
        when(policies.getPublishedPolicy(ID)).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(ID, REVISION), NF, BigDecimal.valueOf(70), null,
                new BarcodeRewardPolicy.CountRange(null, false, 1L, true)));
        stubBudget(500);
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var result = preview(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)))
                .previewPayment(ID, CODE, Map.of(), 1_000L);

        assertEquals(SyncTrxStatus.REJECTED, result.getStatus());
        assertEquals(0L, result.getRewardCents());
        verify(budgets).findByKey(KEY);
        verifyNoMoreInteractions(budgets);
        verifyNoInteractions(calculator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void enabledExtendedAndDisabledStandardPreviewStillUseCalculator(boolean extended) {
        var trx = stubTransaction(extended);
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().build());
        when(calculator.previewTransaction(trx)).thenReturn(AuthPaymentDTO.builder().rewardCents(33L).build());
        when(decrypt.getPiiByToken(USER)).thenReturn(new DecryptCfDTO("PII"));

        var service = preview(extended ? Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)) : Map.of());
        assertEquals(33L, service.previewPayment(ID, CODE, Map.of(), 1_000L).getRewardCents());
        verifyNoInteractions(policies, budgets);
    }

    @Test
    void enabledOwnershipDoesNotInterceptExtendedIssuance() {
        when(rules.findById(ID)).thenReturn(Optional.of(issuanceRule()));
        var result = creation(Map.of("other", paymentOwned(VoucherMode.PER_BARCODE)))
                .createExtendedTransaction(new TransactionBarCodeCreationRequest(ID, 123L), TRX_CHANNEL_BARCODE, USER);
        var saved = ArgumentCaptor.forClass(Transaction.class);
        verify(transactionService).generateTrxCodeAndSave(saved.capture(), anyString());
        assertEquals(true, saved.getValue().getExtendedAuthorization());
        assertEquals(123L, result.getVoucherAmountCents());
        verifyNoInteractions(policies, budgets, wallet, calculator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void enabledStandardTrafficFailsClosedForNonPaymentOwnership(boolean classified) {
        Map<String, Initiative> ownership = Map.of(classified ? ID : "other", new Initiative(Owner.CALCULATOR, null, null));
        String code = classified ? "PAYMENT_BARCODE_BUDGET_NOT_OWNED" : "PAYMENT_BARCODE_BUDGET_OWNER_UNKNOWN";
        stubTransaction(false);
        assertCode(code, () -> preview(ownership).previewPayment(ID, CODE, Map.of(), 1_000L));
        assertCode(code, () -> creation(ownership)
                .createTransaction(new TransactionBarCodeCreationRequest(ID, null), TRX_CHANNEL_BARCODE, USER));
        verifyNoInteractions(policies, budgets, rules, wallet, transactionService, calculator);
    }

    @Test
    void stalePolicyCannotUseCalculatorOrWallet() {
        stubTransaction(false);
        stubPublication(REVISION.minusSeconds(1), null);
        assertCode("PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE", () ->
                preview(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE))).previewPayment(ID, CODE, Map.of(), 1_000L));
        verifyNoInteractions(budgets, wallet, calculator);
    }

    @Test
    void missingFamilyIdDoesNotFallBackToTheIndividualKey() {
        stubTransaction(false);
        stubPublication(REVISION, null);
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().amountCents(9_999L).build());
        assertCode("PAYMENT_BARCODE_BUDGET_BENEFICIARY_UNAVAILABLE", () ->
                preview(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE))).previewPayment(ID, CODE, Map.of(), 1_000L));
        verifyNoInteractions(budgets, calculator);
    }

    @Test
    void missingPaymentBudgetDoesNotFallBackToWalletFunds() {
        stubIssuanceRule();
        stubPublication(REVISION, null);
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().familyId("family").amountCents(9_999L).build());
        assertCode("PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED", () ->
                creation(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)))
                        .createTransaction(new TransactionBarCodeCreationRequest(ID, null), TRX_CHANNEL_BARCODE, USER));
        verify(budgets).findByKey(KEY);
        verifyNoInteractions(transactionService, calculator);
    }

    @Test
    void walletEligibilityStillAppliesBeforeTheBudgetRead() {
        stubIssuanceRule();
        stubPublication(REVISION, null);
        when(wallet.getWallet(ID, USER)).thenReturn(WalletDTO.builder().familyId("family").status("SUSPENDED").build());
        assertThrows(UserSuspendedException.class, () -> creation(Map.of(ID, paymentOwned(VoucherMode.PER_BARCODE)))
                .createTransaction(new TransactionBarCodeCreationRequest(ID, null), TRX_CHANNEL_BARCODE, USER));
        verifyNoInteractions(budgets, calculator, transactionService);
    }

    private CommonAuthServiceImpl commonAuth() {
        return new CommonAuthServiceImpl(transactions, calculator, audit, wallet, null, null) {};
    }

    private StandardBarcodeBudgetService inputs(Map<String, Initiative> ownership, CommonAuthServiceImpl commonAuth) {
        return new StandardBarcodeBudgetService(new BarcodeBudgetPolicyService(
                new BarcodeBudgetOwnershipProperties(!ownership.isEmpty(), ownership), policies), budgets, commonAuth);
    }

    private BarCodeCreationServiceImpl creation(Map<String, Initiative> ownership) {
        return new BarCodeCreationServiceImpl(rules, audit, new TransactionMapper(5, 5, "", ""), wallet,
                transactionService, inputs(ownership, commonAuth()), 5, 14400);
    }

    private BarCodeAuthPaymentServiceImpl preview(Map<String, Initiative> ownership) {
        var commonAuth = commonAuth();
        var validation = new BarCodeAdditionalPropertiesValidationResolver(
                List.of(new NoOpBarCodeAdditionalPropertiesValidationStrategy()), new BarCodeAdditionalPropertiesValidationProperties());
        return new BarCodeAuthPaymentServiceImpl(null, null, transactions, commonAuth, decrypt, validation,
                inputs(ownership, commonAuth), audit);
    }

    private void stubPublication(Instant revision, Map<String, Long> productCaps) {
        when(policies.getPublishedPolicy(ID)).thenReturn(new BarcodeRewardPolicy(
                new BarcodeRewardPolicy.SnapshotId(ID, revision), NF, BigDecimal.valueOf(70), productCaps, null));
    }

    private void stubIssuanceRule() {
        when(rules.findPublishedRule(ID, REVISION)).thenReturn(Optional.of(issuanceRule()));
    }

    private RewardRule issuanceRule() {
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Rome"));
        return RewardRule.builder().id(ID)
                .initiativeConfig(InitiativeConfig.builder().initiativeName("Initiative").initiativeRewardType(InitiativeRewardType.DISCOUNT)
                        .startDate(today.minusDays(1)).endDate(today.plusDays(1)).dynamicVoucherEnabled(true)
                        .authorizationExpirationMinutes(15).build()).build();
    }

    private Transaction stubTransaction(boolean extended) {
        var trx = Transaction.builder().initiativeId(ID).userId(USER).trxCode(CODE).trxDate(OffsetDateTime.now())
                .channel(TRX_CHANNEL_BARCODE).extendedAuthorization(extended).voucherAmountCents(300L)
                .status(SyncTrxStatus.CREATED).build();
        when(transactions.findByTrxCodeAndInitiativeIdAndStatusNot(CODE, ID, SyncTrxStatus.CANCELLED)).thenReturn(Optional.of(trx));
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

    private static Initiative paymentOwned(VoucherMode mode) {
        return new Initiative(Owner.PAYMENT, REVISION, mode);
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable operation) {
        assertEquals(code, assertThrows(ClientExceptionWithBody.class, operation).getCode());
    }
}
