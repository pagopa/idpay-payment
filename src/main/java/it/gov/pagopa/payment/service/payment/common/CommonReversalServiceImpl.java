package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.connector.rest.rewardbatch.dto.RewardBatchEligibilityOperation;
import it.gov.pagopa.payment.connector.storage.FileStorageClient;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.RevertTransactionAuditDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.ReversalType;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.exception.custom.InitiativeNotfoundException;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.exception.custom.InternalServerErrorException;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.*;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.utils.AuditUtilities;
import it.gov.pagopa.payment.utils.StoragePathUtils;
import it.gov.pagopa.payment.utils.Utilities;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ObjectUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;

@Slf4j
@Service("commonReversal")
public class CommonReversalServiceImpl {

    private final TransactionRepository transactionRepository;
    private final FileStorageClient fileStorageClient;
    private final AuditUtilities auditUtilities;
    private final RewardBatchEligibilityPreflightService rewardBatchEligibilityPreflightService;
    private final RewardRuleRepository rewardRuleRepository;
    private final BarcodeRewardPolicyRepository barcodeRewardPolicyRepository;
    private final ReversalBudgetService reversalBudgetService;
    private final ReversalExecutionService reversalExecutionService;

    public CommonReversalServiceImpl(
            TransactionRepository transactionRepository,
            FileStorageClient fileStorageClient,
            AuditUtilities auditUtilities,
            RewardBatchEligibilityPreflightService rewardBatchEligibilityPreflightService,
            RewardRuleRepository rewardRuleRepository,
            BarcodeRewardPolicyRepository barcodeRewardPolicyRepository,
            ReversalExecutionService reversalExecutionService,
            ReversalBudgetService reversalBudgetService) {
        this.transactionRepository = transactionRepository;
        this.fileStorageClient = fileStorageClient;
        this.auditUtilities = auditUtilities;
        this.rewardBatchEligibilityPreflightService = rewardBatchEligibilityPreflightService;
        this.rewardRuleRepository = rewardRuleRepository;
        this.barcodeRewardPolicyRepository = barcodeRewardPolicyRepository;
        this.reversalExecutionService = reversalExecutionService;
        this.reversalBudgetService = reversalBudgetService;
    }

    @Transactional
    public long reversalTransaction(
            String initiativeId,
            String transactionId,
            String merchantId,
            String authorization,
            MultipartFile file,
            String docNumber) {

        try {
            Utilities.checkFileExtensionOrThrow(file);

            Transaction transactionChecked = checkTransaction(transactionId, initiativeId, merchantId);
            if (transactionChecked.getPartialReversalAmountCents() != null) {
                throw new TransactionConflictException(ExceptionCode.TRANSACTION_CONFLICT,
                        "Use reversal v2 for a transaction already partially reversed");
            }
            checkRewardEligibility(transactionChecked, authorization);

            if ("BARCODE".equals(transactionChecked.getChannel())) {
                BarcodeRewardPolicy policy = null;
                try {
                    policy = barcodeRewardPolicyRepository.getPublishedPolicy(transactionChecked.getInitiativeId());
                } catch (IllegalStateException e) {
                    if (reversalBudgetService.hasRecordedAllocation(transactionId)) {
                        throw new BeneficiaryBudgetPolicyUnavailableException(e);
                    }
                }
                if (policy != null && Long.valueOf(1L).equals(policy.maxAuthorizations())) {
                    reversalBudgetService.closeOneShotBudget(transactionChecked);
                }
            }

            // Uploading invoice to storage
            String path = StoragePathUtils.buildCreditNotePath(transactionChecked, file.getOriginalFilename());
            fileStorageClient.upload(file.getInputStream(), path, file.getContentType());

            // updating the transaction
            transactionChecked.setStatus(SyncTrxStatus.REFUNDED);
            transactionChecked.setCreditNoteData(InvoiceData.builder()
                    .filename(file.getOriginalFilename())
                    .docNumber(docNumber)
                    .build());
            transactionChecked.incrementTransactionRevision();

            // logging operation
            RevertTransactionAuditDTO auditDTO = new RevertTransactionAuditDTO(
                    transactionChecked.getInitiativeId(),
                    transactionChecked.getId(),
                    transactionChecked.getTrxCode(),
                    transactionChecked.getUserId(),
                    ObjectUtils.firstNonNull(transactionChecked.getRewardCents(), 0L),
                    path,
                    docNumber,
                    merchantId,
                    transactionChecked.getPointOfSaleId()
            );
            auditUtilities.logReverseTransaction(auditDTO);

            transactionRepository.save(transactionChecked);
            return transactionChecked.getTransactionRevision();

        } catch (RuntimeException e) {
            auditUtilities.logErrorReversalTransaction(transactionId, merchantId);
            throw e;
        } catch (IOException e) {
            auditUtilities.logErrorReversalTransaction(transactionId, merchantId);
            throw new InternalServerErrorException(ExceptionCode.GENERIC_ERROR, "Error uploading credit note file", false, e);
        }

    }

    public long reversalTransactionV2(
            String initiativeId,
            String transactionId,
            String merchantId,
            String authorization,
            MultipartFile file,
            String docNumber,
            Long reversalAmountCents) {
        return reversalTransactionV2(initiativeId, transactionId, merchantId, authorization, file, docNumber, reversalAmountCents, null);
    }

    public long reversalTransactionV2(String initiativeId, String transactionId, String merchantId,
            String authorization, MultipartFile file, String docNumber, Long reversalAmountCents, ReversalType reversalType) {
        try {
            if (file != null) {
                Utilities.checkFileExtensionOrThrow(file);
            }

            Transaction transactionChecked = checkTransaction(
                    transactionId,
                    initiativeId,
                    merchantId);
            Long rewardCents = transactionChecked.getRewardCents();

            if (rewardCents == null || rewardCents <= 0) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "Transaction reward amount must be positive");
            }
            if (reversalAmountCents == null || reversalAmountCents <= 0) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "Reversal amount must be positive");
            }
            if (reversalAmountCents > rewardCents) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "Reversal amount cannot exceed the remaining reward amount");
            }

            boolean isPartialReversal = reversalAmountCents < rewardCents;

            if (reversalType != null && (reversalType == ReversalType.PARTIAL) != isPartialReversal) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "Reversal amount does not match the requested reversal type");
            }
            Long previousPartial = transactionChecked.getPartialReversalAmountCents();
            if (previousPartial != null && (isPartialReversal
                    || (reversalType == null && previousPartial.equals(reversalAmountCents)))) {
                throw new TransactionConflictException(ExceptionCode.TRANSACTION_CONFLICT,
                        "Partial reversal already performed; specify TOTAL to reverse the remaining reward");
            }

            if (!isPartialReversal && (file == null || file.isEmpty())) {
                throw new TransactionInvalidException(ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Credit note file is mandatory for total reversal");
            }
            if (!isPartialReversal && (docNumber == null || docNumber.isBlank())) {
                throw new TransactionInvalidException(ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Credit note document number is mandatory for total reversal");
            }

            BarcodeRewardPolicy policy = null;
            try {
                policy = barcodeRewardPolicyRepository.getPublishedPolicy(transactionChecked.getInitiativeId());
            } catch (IllegalStateException e) {
                if (isPartialReversal) {
                    throw new OperationNotAllowedException(ExceptionCode.PAYMENT_INVALID_REQUEST, "Partial reversal is not allowed for this initiative");
                }
            }
            boolean isMultiTransactionInitiative;
            if (policy != null) {
                isMultiTransactionInitiative = policy.isMultiTransactionInitiative();
            } else {
                InitiativeConfig initiativeConfig = rewardRuleRepository
                    .findById(transactionChecked.getInitiativeId())
                    .map(RewardRule::getInitiativeConfig)
                    .orElseThrow(() -> new InitiativeNotfoundException(
                            "Cannot find initiative with id [%s]".formatted(initiativeId)
                    ));
                isMultiTransactionInitiative = isMultiTransactionInitiative(initiativeConfig);
            }
            if (isPartialReversal && (!isMultiTransactionInitiative || policy == null
                    || policy.percentage().compareTo(BigDecimal.valueOf(100)) != 0)) {
                throw new OperationNotAllowedException(
                        ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Partial reversal is not allowed for this initiative");
            }

            checkRewardEligibility(transactionChecked, authorization);

            ReversalDestination reversalDestination =
                    isMultiTransactionInitiative
                            ? ReversalDestination.CITIZEN
                            : ReversalDestination.INITIATIVE;

            long netRewardCents = rewardCents - reversalAmountCents;

            ReversalExecutionCommand command = prepareReversal(
                    transactionChecked, file, docNumber, reversalAmountCents, netRewardCents,
                    reversalDestination, isPartialReversal);

            if (isPartialReversal) {
                return reversalExecutionService.executePartialReversal(command);
            }
            return reversalExecutionService.executeTotalReversal(command);

        } catch (RuntimeException e) {
            auditUtilities.logErrorReversalTransaction(transactionId, merchantId);
            throw e;
        }
    }

    @Transactional
    public long reversalTransaction(String initiativeId, String transactionId, String merchantId, MultipartFile file, String docNumber) {
        return reversalTransaction(initiativeId, transactionId, merchantId, null, file, docNumber);
    }

    private ReversalExecutionCommand prepareReversal(
            Transaction transaction,
            MultipartFile file,
            String docNumber,
            long reversalAmountCents,
            long netRewardCents,
            ReversalDestination destination,
            boolean isPartialReversal) {
        SyncTrxStatus finalStatus = isPartialReversal ? transaction.getStatus() : SyncTrxStatus.REFUNDED;
        TransactionEventType eventType = isPartialReversal
                ? TransactionEventType.TRANSACTION_PARTIAL_REVERSAL
                : TransactionEventType.TRANSACTION_REFUNDED;
        long expectedRevision = ObjectUtils.firstNonNull(transaction.getTransactionRevision(), 0L);
        InvoiceData creditNoteData = file == null ? null : InvoiceData.builder()
                .filename(file.getOriginalFilename())
                .docNumber(docNumber)
                .build();
        String creditNotePath = file == null ? null : StoragePathUtils.buildCreditNotePath(transaction, file.getOriginalFilename());
        RevertTransactionAuditDTO auditData = new RevertTransactionAuditDTO(
                transaction.getInitiativeId(),
                transaction.getId(),
                transaction.getTrxCode(),
                transaction.getUserId(),
                reversalAmountCents,
                creditNotePath,
                docNumber,
                transaction.getMerchantId(),
                transaction.getPointOfSaleId());

        return new ReversalExecutionCommand(transaction, expectedRevision, transaction.getStatus(),
                reversalAmountCents, netRewardCents, destination, finalStatus, eventType,
                creditNoteData, file, creditNotePath, auditData,
                LocalDateTime.now(ZoneId.of("Europe/Rome")));
    }

    private Transaction checkTransaction(
            String transactionId,
            String initiativeId,
            String merchantId
    ) {

        Transaction transaction = transactionRepository.findById(transactionId)
                .orElseThrow(() -> new TransactionNotFoundOrExpiredException("Cannot find transaction with transactionId [%s]".formatted(transactionId)));
        if (!Objects.equals(transaction.getInitiativeId(), initiativeId)) {
            throw new InitiativeNotfoundException(
                    "The initiative with id [%s] associated to the transaction is not equal to the initiative with id [%s]"
                            .formatted(transaction.getInitiativeId(), initiativeId));
        }

        if (!transaction.getMerchantId().equals(merchantId)) {
            throw new TransactionInvalidException(ExceptionCode.GENERIC_ERROR, "The merchant with id [%s] associated to the transaction is not equal to the merchant with id [%s]".formatted(transaction.getMerchantId(), merchantId));
        }
        boolean isInvoicedOrRewarded = SyncTrxStatus.INVOICED.equals(transaction.getStatus())
                || SyncTrxStatus.REWARDED.equals(transaction.getStatus());
        if (!(SyncTrxStatus.CAPTURED.equals(transaction.getStatus())
                || (isInvoicedOrRewarded && transaction.getInvoiceData() != null))) {
            throw new OperationNotAllowedException(
                    ExceptionCode.TRX_STATUS_NOT_VALID,
                    "Cannot reversal transaction with status [%s], must be CAPTURED, INVOICED or REWARDED"
                            .formatted(transaction.getStatus()));
        }
        return transaction;

    }

    private boolean isMultiTransactionInitiative(InitiativeConfig initiativeConfig) {
        if (initiativeConfig.getTrxRule() == null
                || initiativeConfig.getTrxRule().getTrxCount() == null
                || initiativeConfig.getTrxRule().getTrxCount().getTo() == null) {
            return true;
        }

        TrxCountDTO trxCount = initiativeConfig.getTrxRule().getTrxCount();

        long maxTrx = trxCount.isToIncluded()
                ? trxCount.getTo()
                : Math.max(0L, trxCount.getTo() -1);

        return maxTrx > 1;
    }

    private void checkRewardEligibility(
            Transaction transaction,
            String authorization
    ) {
        boolean isInvoicedOrRewarded = SyncTrxStatus.INVOICED.equals(transaction.getStatus())
                || SyncTrxStatus.REWARDED.equals(transaction.getStatus());

        if (isInvoicedOrRewarded) {
            rewardBatchEligibilityPreflightService.verifyEligibility(
                    transaction,
                    RewardBatchEligibilityOperation.INVOICED_REVERSAL,
                    authorization);
        }
    }

}
