package it.gov.pagopa.payment.service.payment.barcode;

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
import it.gov.pagopa.payment.exception.custom.TransactionRejectedException;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.ExpectedTransaction;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeAuthorizationTransaction.Preparation;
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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
public class BarCodeAuthPaymentServiceImpl implements BarCodeAuthPaymentService {

    private static final String ZONE_EUROPE_ROME = "Europe/Rome";
    private final BarCodeAuthorizationExpiredService barCodeAuthorizationExpiredService;
    private final MerchantConnector merchantConnector;
    private final CommonAuthServiceImpl commonAuthService;
    private final DecryptRestConnector decryptRestConnector;
    private final BarCodeAdditionalPropertiesValidationResolver additionalPropertiesValidationResolver;
    private final BarcodeBudgetService barcodeBudgetService;
    private final BarcodeAuthorizationTransaction barcodeAuthorization;
    protected final AuditUtilities auditUtilities;

    public BarCodeAuthPaymentServiceImpl(BarCodeAuthorizationExpiredService barCodeAuthorizationExpiredService,
                                         MerchantConnector merchantConnector,
                                         CommonAuthServiceImpl commonAuthService,
                                         DecryptRestConnector decryptRestConnector,
                                         BarCodeAdditionalPropertiesValidationResolver additionalPropertiesValidationResolver,
                                         BarcodeBudgetService barcodeBudgetService,
                                         BarcodeAuthorizationTransaction barcodeAuthorization,
                                         AuditUtilities auditUtilities) {
        this.barCodeAuthorizationExpiredService = barCodeAuthorizationExpiredService;
        this.merchantConnector = merchantConnector;
        this.commonAuthService = commonAuthService;
        this.decryptRestConnector = decryptRestConnector;
        this.additionalPropertiesValidationResolver = additionalPropertiesValidationResolver;
        this.barcodeBudgetService = barcodeBudgetService;
        this.barcodeAuthorization = barcodeAuthorization;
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

        final Transaction transaction = barCodeAuthorizationExpiredService
                .findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNotAndInitiativeId(
                        normalizedTrxCode, initiativeId);

        BarcodeAuthorizationTransaction.checkStatus(transaction);
        Map<String, String> enriched = validateAdditionalProperties(
                transaction, additionalProperties, BarCodeAdditionalPropertiesOperation.PREVIEW);
        final AuthPaymentDTO preview = evaluatePreview(
                transaction, amountCents, enriched.get(BarcodeBudgetService.PRODUCT_TYPE_KEY));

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

    private AuthPaymentDTO evaluatePreview(Transaction transaction, long amountCents, String productType) {
        var policy = barcodeBudgetService.requirePolicy(transaction.getInitiativeId());
        var wallet = commonAuthService.checkWalletStatusAndReturn(transaction.getInitiativeId(), transaction.getUserId());
        if (!policy.isActiveOn(LocalDate.now(ZoneId.of(ZONE_EUROPE_ROME)))) {
            return AuthPaymentDTO.builder()
                    .trxCode(transaction.getTrxCode())
                    .trxDate(transaction.getTrxDate())
                    .status(SyncTrxStatus.REJECTED)
                    .rewardCents(0L)
                    .build();
        }
        var key = barcodeBudgetService.resolveBudgetKey(policy, transaction.getUserId(), wallet.getFamilyId());
        var evaluation = BarcodeBudgetService.evaluateReward(policy, amountCents, productType,
                barcodeBudgetService.readBudget(key), transaction.getVoucherAmountCents());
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
            if (transaction != null && barcodeBudgetService.appliesTo(transaction.getChannel())) {
                authPaymentDTO = authorize(transaction, authBarCodePaymentDTO, merchantId, pointOfSaleId, acquirerId);
            } else {
                commonAuthService.checkAuth(trxCode, transaction);
                var properties = validateAdditionalProperties(transaction, authBarCodePaymentDTO.getAdditionalProperties(),
                        BarCodeAdditionalPropertiesOperation.AUTHORIZE);
                transaction.setAdditionalProperties(properties);
                transaction.setProductType(properties.get(BarcodeBudgetService.PRODUCT_TYPE_KEY));
                PointOfSaleDTO pointOfSaleDTO = merchantConnector.getPointOfSale(
                        merchantId, pointOfSaleId, transaction.getInitiativeId());
                WalletDTO walletDTO = commonAuthService.checkWalletStatusAndReturn(transaction.getInitiativeId(), transaction.getUserId());
                BarcodeAuthorizationTransaction.setTransactionFields(
                        transaction, amountCents, authBarCodePaymentDTO.getIdTrxAcquirer(),
                        merchantId, pointOfSaleDTO, acquirerId, pointOfSaleId);
                transaction.setFamilyId(walletDTO.getFamilyId());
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

    private AuthPaymentDTO authorize(Transaction payment, AuthBarCodePaymentDTO request,
                                     String merchantId, String pointOfSaleId, String acquirerId) {
        BarcodeAuthorizationTransaction.checkStatus(payment);
        var expectedTransaction = ExpectedTransaction.from(payment);
        var properties = validateAdditionalProperties(payment, request.getAdditionalProperties(),
                BarCodeAdditionalPropertiesOperation.AUTHORIZE);
        PointOfSaleDTO pointOfSale = merchantConnector.getPointOfSale(
                merchantId, pointOfSaleId, expectedTransaction.initiativeId());
        var policy = barcodeBudgetService.requirePolicy(expectedTransaction.initiativeId());
        WalletDTO wallet = commonAuthService.checkWalletStatusAndReturn(
                expectedTransaction.initiativeId(), expectedTransaction.userId());
        var beneficiaryKey = barcodeBudgetService.resolveBudgetKey(
                policy, expectedTransaction.userId(), wallet.getFamilyId());
        var preparation = new Preparation(policy, beneficiaryKey, request.getAmountCents(), request.getIdTrxAcquirer(),
                merchantId, pointOfSaleId, acquirerId, pointOfSale, wallet.getFamilyId(), properties);
        AuthPaymentDTO response = barcodeAuthorization.authorize(expectedTransaction, preparation);
        if (response.getStatus() == SyncTrxStatus.REJECTED) {
            if (response.getRejectionReasons().contains(RewardConstants.INITIATIVE_REJECTION_REASON_BUDGET_EXHAUSTED)) {
                throw new BudgetExhaustedException(
                        "Budget exhausted for the current user and initiative [%s]"
                                .formatted(expectedTransaction.initiativeId()));
            }
            throw new TransactionRejectedException(
                    "Transaction with transactionId [%s] is rejected".formatted(expectedTransaction.id()));
        }
        return response;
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

}
