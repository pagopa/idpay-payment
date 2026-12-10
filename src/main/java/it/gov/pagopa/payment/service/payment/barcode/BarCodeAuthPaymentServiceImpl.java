package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.VoucherMode;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResultDTO;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.exception.custom.TransactionRejectedException;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.LegacyVoucher;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.PerBarcodeVoucher;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.Identity;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.LegacyExpectation;
import it.gov.pagopa.payment.service.payment.barcode.StandardBarcodeAuthorizationTransaction.Preparation;
import it.gov.pagopa.payment.service.payment.barcode.expired.BarCodeAuthorizationExpiredService;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesOperation;
import it.gov.pagopa.payment.service.payment.barcode.validation.BarCodeAdditionalPropertiesValidationResolver;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.utils.AuditUtilities;
import it.gov.pagopa.payment.utils.CommonPaymentUtilities;
import it.gov.pagopa.payment.utils.RewardConstants;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
public class BarCodeAuthPaymentServiceImpl implements BarCodeAuthPaymentService {

    private static final String PRODUCT_TYPE_KEY = "productType";

    private final BarCodeAuthorizationExpiredService barCodeAuthorizationExpiredService;
    private final MerchantConnector merchantConnector;
    private final TransactionRepository transactionRepository;
    private final CommonAuthServiceImpl commonAuthService;
    private final DecryptRestConnector decryptRestConnector;
    private final BarCodeAdditionalPropertiesValidationResolver additionalPropertiesValidationResolver;
    private final StandardBarcodeBudgetService standardBudgetService;
    private final StandardBarcodeAuthorizationTransaction standardAuthorization;
    protected final AuditUtilities auditUtilities;

    public BarCodeAuthPaymentServiceImpl(BarCodeAuthorizationExpiredService barCodeAuthorizationExpiredService,
                                         MerchantConnector merchantConnector,
                                         TransactionRepository transactionRepository,
                                         CommonAuthServiceImpl commonAuthService,
                                         DecryptRestConnector decryptRestConnector,
                                         BarCodeAdditionalPropertiesValidationResolver additionalPropertiesValidationResolver,
                                         StandardBarcodeBudgetService standardBudgetService,
                                         StandardBarcodeAuthorizationTransaction standardAuthorization,
                                         AuditUtilities auditUtilities) {
        this.barCodeAuthorizationExpiredService = barCodeAuthorizationExpiredService;
        this.merchantConnector = merchantConnector;
        this.transactionRepository = transactionRepository;
        this.commonAuthService = commonAuthService;
        this.decryptRestConnector = decryptRestConnector;
        this.additionalPropertiesValidationResolver = additionalPropertiesValidationResolver;
        this.standardBudgetService = standardBudgetService;
        this.standardAuthorization = standardAuthorization;
        this.auditUtilities = auditUtilities;
    }

    @Override
    public PreviewPaymentResultDTO previewPayment(String initiativeId,
                                                  String trxCode,
                                                  Map<String, String> additionalProperties,
                                                  Long amountCents) {

        validateMandatoryIdentifiers(initiativeId, trxCode);
        validateAmount(amountCents, "preview");

        final String normalizedTrxCode = trxCode.toLowerCase();

        final Transaction transaction = transactionRepository.findByTrxCodeAndInitiativeIdAndStatusNot(
                        normalizedTrxCode,
                        initiativeId,
                        SyncTrxStatus.CANCELLED)
                .orElseThrow(() -> new TransactionNotFoundOrExpiredException(
                        "Cannot find transaction with trxCode [%s] for initiative [%s]".formatted(
                                normalizedTrxCode, initiativeId)));

        boolean usePaymentBudget = standardBudgetService.appliesTo(transaction.getChannel(), transaction.getExtendedAuthorization());
        if (!usePaymentBudget) {
            transaction.setAmountCents(amountCents);
        }
        Map<String, String> enriched = validateAdditionalProperties(
                transaction, additionalProperties, BarCodeAdditionalPropertiesOperation.PREVIEW);
        final AuthPaymentDTO preview;
        if (usePaymentBudget) {
            preview = previewWithPaymentBudget(transaction, amountCents, enriched.get(PRODUCT_TYPE_KEY));
        } else {
            transaction.setAdditionalProperties(enriched);
            transaction.setProductType(enriched.get(PRODUCT_TYPE_KEY));
            preview = commonAuthService.previewPayment(transaction, transaction.getUserId());
        }

        final long rewardCents = Objects.requireNonNullElse(preview.getRewardCents(), 0L);
        final long residualAmountCents = amountCents - rewardCents;
        validateRewardAndResidual(amountCents, rewardCents, residualAmountCents);

        final String userCf = decryptRestConnector.getPiiByToken(transaction.getUserId()).getPii();

        return PreviewPaymentResultDTO.builder()
                .trxCode(preview.getTrxCode())
                .trxDate(preview.getTrxDate())
                .status(preview.getStatus())
                .originalAmountCents(amountCents)
                .rewardCents(preview.getRewardCents())
                .residualAmountCents(residualAmountCents)
                .userId(userCf)
                .additionalProperties(enriched)
                .extendedAuthorization(transaction.getExtendedAuthorization())
                .build();
    }

    private AuthPaymentDTO previewWithPaymentBudget(Transaction transaction, long amountCents, String productType) {
        var owned = standardBudgetService.requirePolicy(transaction.getInitiativeId());
        var key = standardBudgetService.resolveEligibleKey(owned, transaction.getUserId());
        commonAuthService.checkNotAllowPreviewOperation(transaction);
        var budget = StandardBarcodeBudgetService.toEvaluatorBudget(standardBudgetService.readBudget(key));
        Long cap = transaction.getVoucherAmountCents();
        Voucher voucher;
        if (owned.voucherMode() == VoucherMode.PER_BARCODE) {
            if (cap == null || cap <= 0) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID,
                        "The stored voucher amount must be positive");
            }
            voucher = new PerBarcodeVoucher(cap);
        } else {
            voucher = new LegacyVoucher(cap, transaction.getRewardCents());
        }
        var evaluation = BarcodeRewardEvaluator.evaluate(owned.policy(), amountCents, productType, budget, voucher);
        return AuthPaymentDTO.builder()
                .trxCode(transaction.getTrxCode())
                .trxDate(transaction.getTrxDate())
                .status(evaluation.outcome() == Outcome.REWARDED ? SyncTrxStatus.REWARDED : SyncTrxStatus.REJECTED)
                .rewardCents(evaluation.rewardCents())
                .build();
    }


    @Override
    public AuthPaymentDTO authPayment(String initiativeId, String trxCode, AuthBarCodePaymentDTO authBarCodePaymentDTO, String merchantId, String pointOfSaleId, String acquirerId) {
        try {
            validateMandatoryIdentifiers(initiativeId, trxCode);
            Objects.requireNonNull(authBarCodePaymentDTO, "authBarCodePaymentDTO cannot be null");
            final Long amountCents = authBarCodePaymentDTO.getAmountCents();
            validateAmount(amountCents, "authorize");

            Transaction transaction = barCodeAuthorizationExpiredService
                    .findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                            trxCode.toLowerCase(),
                            initiativeId);
            final AuthPaymentDTO authPaymentDTO;
            if (transaction != null && standardBudgetService.appliesTo(transaction.getChannel(), transaction.getExtendedAuthorization())) {
                authPaymentDTO = authorizeWithPaymentBudget(transaction, authBarCodePaymentDTO, merchantId, pointOfSaleId, acquirerId);
            } else {
                commonAuthService.checkAuth(trxCode, transaction);
                enrich(transaction, transaction, authBarCodePaymentDTO);
                PointOfSaleDTO pointOfSaleDTO = merchantConnector.getPointOfSale(
                        merchantId, pointOfSaleId, transaction.getInitiativeId());
                WalletDTO walletDTO = commonAuthService.checkWalletStatusAndReturn(transaction.getInitiativeId(), transaction.getUserId());
                setTrxFields(merchantId, authBarCodePaymentDTO, transaction, pointOfSaleDTO, acquirerId, pointOfSaleId, walletDTO.getFamilyId());
                commonAuthService.checkTrxStatusToInvokePreAuth(transaction);
                authPaymentDTO = commonAuthService.invokeRuleEngine(transaction);
            }

            logAuthorizedPayment(authPaymentDTO.getInitiativeId(), authPaymentDTO.getId(), trxCode, merchantId, authPaymentDTO.getRewardCents(), authPaymentDTO.getRejectionReasons());
            authPaymentDTO.setResidualBudgetCents(CommonPaymentUtilities.calculateResidualBudget(authPaymentDTO.getRewards()));
            authPaymentDTO.setRejectionReasons(Collections.emptyList());
            Pair<Boolean, Long> splitPaymentAndResidualAmountCents = CommonPaymentUtilities.getSplitPaymentAndResidualAmountCents(authBarCodePaymentDTO.getAmountCents(), authPaymentDTO.getRewardCents());
            authPaymentDTO.setSplitPayment(splitPaymentAndResidualAmountCents.getKey());
            authPaymentDTO.setResidualAmountCents(splitPaymentAndResidualAmountCents.getValue());

            return authPaymentDTO;
        } catch (RuntimeException e) {
            logErrorAuthorizedPayment(trxCode, merchantId);
            throw e;
        }
    }

    private AuthPaymentDTO authorizeWithPaymentBudget(Transaction payment, AuthBarCodePaymentDTO request,
                                                       String merchantId, String pointOfSaleId, String acquirerId) {
        Identity identity = Identity.from(payment);
        if (!StandardBarcodeAuthorizationTransaction.canAuthorize(payment)) {
            // Re-check terminal state under the payment lock; do not need policy or a budget for a retry.
            return standardAuthorization.authorize(identity, null);
        }
        Transaction enriched = new Transaction();
        enrich(payment, enriched, request);
        PointOfSaleDTO pointOfSale = merchantConnector.getPointOfSale(merchantId, pointOfSaleId, identity.initiativeId());
        var owned = standardBudgetService.requirePolicy(identity.initiativeId());
        var beneficiary = standardBudgetService.resolveEligibility(owned, identity.userId());
        setTrxFields(merchantId, request, enriched, pointOfSale, acquirerId, pointOfSaleId, beneficiary.familyId());

        LegacyExpectation expected = null;
        if (owned.voucherMode() == VoucherMode.LEGACY) {
            if (payment.getStatus() == SyncTrxStatus.IDENTIFIED && payment.getRewardCents() != null) {
                expected = new LegacyExpectation(payment.getCounterVersion(), payment.getRewardCents(), null);
            } else {
                var advisory = standardBudgetService.readBudget(beneficiary.key());
                var preview = StandardBarcodeAuthorizationTransaction.evaluate(owned, payment, enriched, advisory);
                expected = preview.outcome() == Outcome.REWARDED
                        ? new LegacyExpectation(Math.addExact(advisory.budgetVersion(), 1), preview.rewardCents(), null)
                        : new LegacyExpectation(null, null, preview.outcome());
            }
        }
        AuthPaymentDTO response = standardAuthorization.authorize(identity, new Preparation(enriched, owned, beneficiary.key(), expected));
        if (response.getStatus() == SyncTrxStatus.REJECTED) {
            if (response.getRejectionReasons().contains(RewardConstants.INITIATIVE_REJECTION_REASON_BUDGET_EXHAUSTED)) {
                throw new BudgetExhaustedException("Budget exhausted for the current user and initiative [%s]".formatted(identity.initiativeId()));
            }
            if (!response.getRejectionReasons().contains(ExceptionCode.PAYMENT_CANNOT_GUARANTEE_REWARD)) {
                throw new TransactionRejectedException("Transaction with transactionId [%s] is rejected".formatted(identity.id()));
            }
        }
        return response;
    }

    private void enrich(Transaction payment, Transaction enriched, AuthBarCodePaymentDTO request) {
        enriched.setAdditionalProperties(validateAdditionalProperties(
                payment, request.getAdditionalProperties(), BarCodeAdditionalPropertiesOperation.AUTHORIZE));
        enriched.setProductType(enriched.getAdditionalProperties().get(PRODUCT_TYPE_KEY));
    }

    private void validateMandatoryIdentifiers(String initiativeId, String trxCode) {
        if (StringUtils.isBlank(initiativeId) || StringUtils.isBlank(trxCode)) {
            throw new TransactionInvalidException(ExceptionCode.PAYMENT_INVALID_REQUEST,
                    "Cannot process transaction with missing identifiers");
        }
    }

    private void validateAmount(Long amountCents, String operation) {
        if (amountCents == null || amountCents <= 0L) {
            log.info("[{}_TRANSACTION] Cannot process transaction with invalid amount: [{}]", operation.toUpperCase(), amountCents);
            throw new TransactionInvalidException(
                    ExceptionCode.AMOUNT_NOT_VALID,
                    "Cannot %s transaction with invalid amount [%s]".formatted(operation, amountCents));
        }
    }

    private void validateRewardAndResidual(long amountCents, long rewardCents, long residualAmountCents) {
        if (rewardCents < 0L) {
            log.info("[PREVIEW_TRANSACTION] Cannot preview transaction with negative reward: {}", rewardCents);
            throw new TransactionInvalidException(ExceptionCode.REWARD_NOT_VALID,
                    "Cannot preview transaction with negative reward [%s]".formatted(rewardCents));
        }

        if (residualAmountCents < 0L) {
            log.info("[PREVIEW_TRANSACTION] Residual amountCents calculated negative: original = {}, reward = {}", amountCents, rewardCents);
            throw new TransactionInvalidException(ExceptionCode.REWARD_NOT_VALID,
                    "Residual amountCents cannot be negative: amountCents [%s], rewardCents [%s]".formatted(amountCents, rewardCents));
        }
    }

    private Map<String, String> validateAdditionalProperties(Transaction transaction,
                                                             Map<String, String> additionalProperties,
                                                             BarCodeAdditionalPropertiesOperation operation) {
        Map<String, String> validatedAdditionalProperties = additionalPropertiesValidationResolver
                .resolve(transaction.getInitiativeId())
                .validateAndEnrich(additionalProperties, operation, transaction.getInitiativeId());
        return Objects.requireNonNullElse(validatedAdditionalProperties, Collections.emptyMap());
    }

    private void logAuthorizedPayment(String initiativeId, String id, String trxCode, String merchantId, Long rewardCents, List<String> rejectionReasons) {
        auditUtilities.logBarCodeAuthorizedPayment(initiativeId, id, trxCode, merchantId, rewardCents, rejectionReasons);
    }

    private void logErrorAuthorizedPayment(String trxCode, String merchantId) {
        auditUtilities.logBarCodeErrorAuthorizedPayment(trxCode, merchantId);
    }

    private static void setTrxFields(String merchantId, AuthBarCodePaymentDTO authBarCodePaymentDTO,
                                     Transaction transaction, PointOfSaleDTO pointOfSaleDTO, String acquirerId, String pointOfSaleId,
                                     String familyId) {
        transaction.setAmountCents(authBarCodePaymentDTO.getAmountCents());
        transaction.setEffectiveAmountCents(authBarCodePaymentDTO.getAmountCents());
        transaction.setIdTrxAcquirer(authBarCodePaymentDTO.getIdTrxAcquirer());
        transaction.setMerchantId(merchantId);
        transaction.setBusinessName(pointOfSaleDTO.getBusinessName());
        transaction.setMerchantFiscalCode(pointOfSaleDTO.getFiscalCode());
        transaction.setVat(pointOfSaleDTO.getVatNumber());
        transaction.setFranchiseName(pointOfSaleDTO.getFranchiseName());
        transaction.setPointOfSaleType(pointOfSaleDTO.getType().name());
        transaction.setAcquirerId(acquirerId);
        transaction.setAmountCurrency(PaymentConstants.CURRENCY_EUR);
        transaction.setPointOfSaleId(pointOfSaleId);
        transaction.setFamilyId(familyId);
    }
}
