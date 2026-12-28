package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.connector.rest.merchant.dto.PointOfSaleDTO;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.utils.CommonPaymentUtilities;
import it.gov.pagopa.payment.utils.RewardConstants;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl.CANNOT_OPERATE_ON_TRANSACTION_WITH_TRANSACTION_ID_AND_STATUS;

@Service
class BarcodeAuthorizationTransaction {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    private final EntityManager entityManager;
    private final BeneficiaryBudgetRepository budgets;
    private final BarcodeSpendAllocationRepository allocations;
    // Lazy self-reference: transactional methods called from this class must still go through
    // the Spring proxy so their annotation semantics are honored.
    private final BarcodeAuthorizationTransaction self;

    BarcodeAuthorizationTransaction(EntityManager entityManager, BeneficiaryBudgetRepository budgets,
                                    BarcodeSpendAllocationRepository allocations,
                                    @Lazy BarcodeAuthorizationTransaction self) {
        this.entityManager = entityManager;
        this.budgets = budgets;
        this.allocations = allocations;
        this.self = self;
    }

    // Row locks acquired here are held until the enclosing transaction completes.
    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public AuthPaymentDTO authorize(ExpectedTransaction expectedTransaction, Preparation preparation) {
        Transaction payment = self.lockPayment(expectedTransaction.id(), expectedTransaction.trxCode());
        if (!expectedTransaction.equals(ExpectedTransaction.from(payment))) {
            throw notFound(expectedTransaction.trxCode());
        }
        OffsetDateTime now = OffsetDateTime.now(ROME);
        // Fail fast before contending on the shared beneficiary budget.
        checkExpiry(payment, now);
        checkStatus(payment);
        var policy = preparation.policy();
        if (!policy.isActiveOn(now.toLocalDate())) {
            return reject(payment, preparation, now, List.of());
        }
        var budget = budgets.findByKeyForUpdate(preparation.key())
                .orElseThrow(BarcodeBudgetService::missingBudget);
        // The budget lock may wait; recheck time-based eligibility before applying the spend.
        now = OffsetDateTime.now(ROME);
        checkExpiry(payment, now);
        if (!policy.isActiveOn(now.toLocalDate())) {
            return reject(payment, preparation, now, List.of());
        }
        var live = BarcodeBudgetService.evaluateReward(policy, preparation.transactionAmountCents(),
                preparation.additionalProperties().get(BarcodeBudgetService.PRODUCT_TYPE_KEY),
                budget, payment.getVoucherAmountCents());
        if (live.outcome() != Outcome.REWARDED) {
            return reject(payment, preparation, now, rejectionReasons(live.outcome()));
        }

        var committed = budgets.applyAuthorization(budget, live.rewardCents(), preparation.transactionAmountCents());
        allocations.insert(payment.getId(), budget.key(), live.rewardCents(), preparation.transactionAmountCents());
        var counters = budgetCounters(committed);
        var reward = new Reward(payment.getInitiativeId(), policy.organizationId(),
                live.providedRewardCents(), live.rewardCents());
        reward.setCounters(counters);
        payment.setRewards(Map.of(payment.getInitiativeId(), reward));
        payment.setCounterVersion(counters.getVersion());
        payment.setFamilyId(preparation.familyId());
        transition(payment, preparation, now, SyncTrxStatus.AUTHORIZED, live.rewardCents(), List.of());
        return response(payment).id(payment.getId()).amountCents(payment.getAmountCents())
                .counterVersion(counters.getVersion()).counters(counters).rewards(payment.getRewards()).build();
    }

    @Transactional(transactionManager = "transactionManager", propagation = Propagation.MANDATORY)
    public Transaction lockPayment(String id, String trxCode) {
        Transaction payment = entityManager.find(Transaction.class, id);
        if (payment == null) {
            throw notFound(trxCode);
        }
        try {
            // The request's earlier lookup may have populated the same persistence context.
            entityManager.refresh(payment, LockModeType.PESSIMISTIC_WRITE);
        } catch (EntityNotFoundException _) {
            throw notFound(trxCode);
        }
        if (!Objects.equals(trxCode, payment.getTrxCode())) {
            throw notFound(trxCode);
        }
        return payment;
    }

    static void checkStatus(Transaction payment) {
        if (payment.getStatus() == SyncTrxStatus.AUTHORIZED) {
            throw new TransactionAlreadyAuthorizedException(
                    "Transaction with transactionId [%s] is already authorized".formatted(payment.getId()));
        }
        if (payment.getUserId() == null
                || (payment.getStatus() != SyncTrxStatus.CREATED && payment.getStatus() != SyncTrxStatus.IDENTIFIED)) {
            throw new OperationNotAllowedException(ExceptionCode.TRX_OPERATION_NOT_ALLOWED,
                    CANNOT_OPERATE_ON_TRANSACTION_WITH_TRANSACTION_ID_AND_STATUS.formatted(payment.getId(), payment.getStatus()));
        }
    }

    static RewardCounters budgetCounters(BeneficiaryBudget budget) {
        return RewardCounters.builder()
                .initiativeBudgetCents(budget.initialAmountCents())
                .totalRewardCents(budget.allocatedSpendCents())
                .totalAmountCents(budget.totalAmountCents())
                .trxNumber(budget.transactionCount())
                .version(budget.budgetVersion())
                .exhaustedBudget(budget.availableCents() == 0)
                .availableCents(budget.availableCents())
                .capturedCents(budget.capturedSpendCents())
                .releasedCents(budget.releasedCents())
                .build();
    }

    private static void checkExpiry(Transaction payment, OffsetDateTime now) {
        if (payment.getStatus() == SyncTrxStatus.CANCELLED || !isWithinExpiry(payment, now)) {
            throw notFound(payment.getTrxCode());
        }
    }

    static boolean isWithinExpiry(Transaction payment, OffsetDateTime now) {
        return payment.getTrxEndDate() != null && !payment.getTrxEndDate().isBefore(now);
    }

    private static TransactionNotFoundOrExpiredException notFound(String code) {
        return new TransactionNotFoundOrExpiredException("Cannot find transaction with trxCode [%s]".formatted(code));
    }

    private static List<String> rejectionReasons(Outcome outcome) {
        return switch (outcome) {
            case REWARDED, NO_REWARD -> List.of();
            case BUDGET_EXHAUSTED -> List.of(RewardConstants.INITIATIVE_REJECTION_REASON_BUDGET_EXHAUSTED);
            case INVALID_AMOUNT, TRX_RULE_TRXCOUNT_FAIL, TRANSACTION_PRODUCT_TYPE_NOT_VALID -> List.of(outcome.name());
        };
    }

    private static AuthPaymentDTO reject(Transaction payment, Preparation preparation, OffsetDateTime now, List<String> reasons) {
        payment.setRewards(null);
        payment.setCounterVersion(null);
        transition(payment, preparation, now, SyncTrxStatus.REJECTED, 0, reasons);
        return response(payment).rewards(Map.of()).build();
    }

    private static void transition(Transaction payment, Preparation preparation, OffsetDateTime now, SyncTrxStatus status,
                                   long rewardCents, List<String> reasons) {
        payment.setStatus(status);
        payment.setRewardCents(rewardCents);
        payment.setRejectionReasons(reasons);
        payment.setInitiativeRejectionReasons(CommonPaymentUtilities.getInitiativeRejectionReason(payment.getInitiativeId(), reasons));
        payment.setTrxChargeDate(now);
        payment.setUpdateDate(now.toLocalDateTime());
        setTransactionFields(payment, preparation.transactionAmountCents(), preparation.idTrxAcquirer(),
                preparation.merchantId(), preparation.pointOfSale(), preparation.acquirerId(), preparation.pointOfSaleId());
        payment.setAdditionalProperties(preparation.additionalProperties());
        payment.setProductType(preparation.additionalProperties().get(BarcodeBudgetService.PRODUCT_TYPE_KEY));
        payment.incrementTransactionRevision();
    }

    static void setTransactionFields(Transaction payment, long transactionAmountCents, String idTrxAcquirer,
                                     String merchantId, PointOfSaleDTO pointOfSale, String acquirerId,
                                     String pointOfSaleId) {
        payment.setAmountCents(transactionAmountCents);
        payment.setEffectiveAmountCents(transactionAmountCents);
        payment.setIdTrxAcquirer(idTrxAcquirer);
        payment.setMerchantId(merchantId);
        payment.setBusinessName(pointOfSale.getBusinessName());
        payment.setMerchantFiscalCode(pointOfSale.getFiscalCode());
        payment.setVat(pointOfSale.getVatNumber());
        payment.setFranchiseName(pointOfSale.getFranchiseName());
        payment.setPointOfSaleType(pointOfSale.getType().name());
        payment.setAcquirerId(acquirerId);
        payment.setAmountCurrency(PaymentConstants.CURRENCY_EUR);
        payment.setPointOfSaleId(pointOfSaleId);
    }

    private static AuthPaymentDTO.AuthPaymentDTOBuilder<?, ?> response(Transaction payment) {
        return AuthPaymentDTO.builder()
                .trxCode(payment.getTrxCode())
                .trxDate(payment.getTrxDate())
                .initiativeId(payment.getInitiativeId())
                .initiativeName(payment.getInitiativeName())
                .businessName(payment.getBusinessName())
                .status(payment.getStatus())
                .rewardCents(payment.getRewardCents())
                .rejectionReasons(payment.getRejectionReasons())
                .additionalProperties(payment.getAdditionalProperties());
    }

    // Keep the pre-lock values separate from the mutable JPA entity, which refresh() can update.
    record ExpectedTransaction(String id, String initiativeId, String trxCode, String userId, String channel,
                               Boolean extended, Long voucherCap) {
        static ExpectedTransaction from(Transaction payment) {
            return new ExpectedTransaction(payment.getId(), payment.getInitiativeId(), payment.getTrxCode(), payment.getUserId(),
                    payment.getChannel(), payment.getExtendedAuthorization(), payment.getVoucherAmountCents());
        }
    }

    record Preparation(BarcodeRewardPolicy policy, BeneficiaryBudgetKey key, long transactionAmountCents, String idTrxAcquirer,
                       String merchantId, String pointOfSaleId, String acquirerId, PointOfSaleDTO pointOfSale,
                       String familyId, Map<String, String> additionalProperties) {
    }
}
