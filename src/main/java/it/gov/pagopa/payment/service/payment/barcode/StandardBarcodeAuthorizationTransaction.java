package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import it.gov.pagopa.payment.repository.BarcodeSpendAllocationRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetPolicyService.OwnedPolicy;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Evaluation;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.LegacyVoucher;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.PerBarcodeVoucher;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import it.gov.pagopa.payment.utils.CommonPaymentUtilities;
import it.gov.pagopa.payment.utils.RewardConstants;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.VoucherMode.LEGACY;
import static it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl.CANNOT_OPERATE_ON_TRANSACTION_WITH_TRANSACTION_ID_AND_STATUS;

@Service
@RequiredArgsConstructor
class StandardBarcodeAuthorizationTransaction {

    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    private final EntityManager entityManager;
    private final BeneficiaryBudgetRepository budgets;
    private final BarcodeSpendAllocationRepository allocations;

    @Transactional(transactionManager = "transactionManager", isolation = Isolation.READ_COMMITTED)
    public AuthPaymentDTO authorize(Identity identity, Preparation preparation) {
        Transaction payment = lockPayment(identity.id(), identity.trxCode());
        if (!identity.equals(Identity.from(payment))) {
            throw notFound(identity.trxCode());
        }
        checkExpiry(payment, OffsetDateTime.now(ROME));
        if (payment.getStatus() == SyncTrxStatus.AUTHORIZED) {
            throw new TransactionAlreadyAuthorizedException(
                    "Transaction with transactionId [%s] is already authorized".formatted(payment.getId()));
        }
        if (!canAuthorize(payment)) {
            throw new OperationNotAllowedException(ExceptionCode.TRX_OPERATION_NOT_ALLOWED,
                    CANNOT_OPERATE_ON_TRANSACTION_WITH_TRANSACTION_ID_AND_STATUS.formatted(payment.getId(), payment.getStatus()));
        }
        if (preparation == null) {
            throw new OperationNotAllowedException(ExceptionCode.TRX_OPERATION_NOT_ALLOWED,
                    "Transaction with transactionId [%s] changed during authorization; retry".formatted(payment.getId()));
        }

        var enriched = preparation.enriched();
        var owned = preparation.owned();
        var expected = preparation.expected();
        BeneficiaryBudget budget = budgets.findByKeyForUpdate(preparation.key())
                .orElseThrow(StandardBarcodeBudgetService::missingBudget);
        OffsetDateTime now = OffsetDateTime.now(ROME);
        checkExpiry(payment, now);
        Evaluation live = evaluate(owned, payment, enriched, budget);

        boolean sameVersion = false;
        boolean legacy = usesLegacyVoucher(owned, payment);
        if (legacy) {
            if (expected.rejected() != null) {
                return reject(payment, enriched, now, rejectionReasons(expected.rejected(), true));
            }
            sameVersion = Objects.equals(expected.nextVersion(), Math.addExact(budget.budgetVersion(), 1));
            // Calculator distinguishes a zero-valued entry from a missing entry on re-evaluation.
            boolean hasReward = switch (live.outcome()) {
                case REWARDED, NO_REWARD, TRX_RULE_TRXCOUNT_FAIL -> true;
                default -> false;
            };
            if (!sameVersion && (!hasReward || !Objects.equals(expected.rewardCents(), live.rewardCents()))) {
                return reject(payment, enriched, now, List.of(ExceptionCode.PAYMENT_CANNOT_GUARANTEE_REWARD));
            }
        }
        if (live.outcome() != Outcome.REWARDED) {
            if (legacy && !sameVersion && live.outcome() == Outcome.TRX_RULE_TRXCOUNT_FAIL) {
                var committed = allocate(payment, budget, 0, live.countDelta(), 0);
                payment.setCounterVersion(committed.budgetVersion());
            }
            return reject(payment, enriched, now, rejectionReasons(live.outcome(), legacy));
        }

        boolean usesPreflightReward = sameVersion && Objects.equals(expected.rewardCents(), live.rewardCents());
        int countDelta = usesPreflightReward && live.rewardCents() == 0 ? 0 : live.countDelta();
        long provided = usesPreflightReward ? live.rewardCents()
                : BarcodeRewardEvaluator.calculateReward(owned.policy(), enriched.getAmountCents());
        long amountDelta = countDelta == 0 ? 0 : enriched.getEffectiveAmountCents();
        var committed = allocate(payment, budget, live.rewardCents(), countDelta, amountDelta);
        var counters = budgetCounters(committed);
        var reward = new Reward(payment.getInitiativeId(), owned.policy().organizationId(), provided, live.rewardCents());
        reward.setCounters(counters);
        payment.setRewards(Map.of(payment.getInitiativeId(), reward));
        payment.setCounterVersion(counters.getVersion());
        payment.setFamilyId(enriched.getFamilyId());
        transition(payment, enriched, now, SyncTrxStatus.AUTHORIZED, live.rewardCents(), List.of());
        return response(payment, enriched).id(payment.getId()).amountCents(payment.getAmountCents())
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
        } catch (EntityNotFoundException e) {
            throw notFound(trxCode);
        }
        if (!Objects.equals(trxCode, payment.getTrxCode())) {
            throw notFound(trxCode);
        }
        return payment;
    }

    static RewardCounters budgetCounters(BeneficiaryBudget budget) {
        return RewardCounters.builder()
                .initiativeBudgetCents(budget.initialAmountCents())
                .totalRewardCents(budget.allocatedSpendCents())
                .totalAmountCents(budget.totalAmountCents())
                .trxNumber(budget.transactionCount())
                .version(budget.budgetVersion())
                .exhaustedBudget(budget.allocatedSpendCents() == budget.initialAmountCents())
                .build();
    }

    static boolean canAuthorize(Transaction payment) {
        return payment.getUserId() != null
                && (payment.getStatus() == SyncTrxStatus.CREATED || payment.getStatus() == SyncTrxStatus.IDENTIFIED);
    }

    boolean hasAllocation(String id) {
        return allocations.findByTransactionId(id).isPresent();
    }

    static boolean usesLegacyVoucher(OwnedPolicy owned, Transaction payment) {
        return Boolean.TRUE.equals(payment.getExtendedAuthorization()) || owned.voucherMode() == LEGACY;
    }

    static Evaluation evaluate(OwnedPolicy owned, Transaction payment, Transaction enriched, BeneficiaryBudget budget) {
        return evaluate(owned, payment, enriched.getAmountCents(), enriched.getProductType(), budget, null);
    }

    static Evaluation evaluate(OwnedPolicy owned, Transaction payment, long amount, String productType,
                               BeneficiaryBudget budget, Long previousReward) {
        Long cap = payment.getVoucherAmountCents();
        Voucher voucher;
        if (usesLegacyVoucher(owned, payment)) {
            voucher = new LegacyVoucher(cap, previousReward);
        } else {
            if (cap == null || cap <= 0) {
                throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "The stored voucher amount must be positive");
            }
            voucher = new PerBarcodeVoucher(cap);
        }
        return BarcodeRewardEvaluator.evaluate(owned.policy(), amount, productType,
                StandardBarcodeBudgetService.toEvaluatorBudget(budget), voucher);
    }

    private BeneficiaryBudget allocate(Transaction payment, BeneficiaryBudget budget,
                                            long spend, int count, long amount) {
        var committed = budgets.applyAuthorization(budget, spend, count, amount);
        allocations.insert(payment.getId(), budget.key(), spend, count, amount);
        return committed;
    }

    private static void checkExpiry(Transaction payment, OffsetDateTime now) {
        if (payment.getStatus() == SyncTrxStatus.CANCELLED || payment.getTrxEndDate() == null
                || payment.getTrxEndDate().isBefore(now)) {
            throw notFound(payment.getTrxCode());
        }
    }

    private static TransactionNotFoundOrExpiredException notFound(String code) {
        return new TransactionNotFoundOrExpiredException("Cannot find transaction with trxCode [%s]".formatted(code));
    }

    private static List<String> rejectionReasons(Outcome outcome, boolean legacy) {
        return switch (outcome) {
            case REWARDED, NO_REWARD -> List.of();
            case BUDGET_EXHAUSTED -> legacy
                    ? List.of(RewardConstants.INITIATIVE_REJECTION_REASON_BUDGET_EXHAUSTED, "NO_ACTIVE_INITIATIVES")
                    : List.of(RewardConstants.INITIATIVE_REJECTION_REASON_BUDGET_EXHAUSTED);
            case INVALID_AMOUNT, TRX_RULE_TRXCOUNT_FAIL, TRANSACTION_PRODUCT_TYPE_NOT_VALID -> List.of(outcome.name());
        };
    }

    private static AuthPaymentDTO reject(Transaction payment, Transaction enriched, OffsetDateTime now, List<String> reasons) {
        payment.setRewards(null);
        transition(payment, enriched, now, SyncTrxStatus.REJECTED, 0, reasons);
        return response(payment, enriched).rewards(Map.of()).build();
    }

    private static void transition(Transaction payment, Transaction enriched, OffsetDateTime now, SyncTrxStatus status,
                                   long rewardCents, List<String> reasons) {
        payment.setStatus(status);
        payment.setRewardCents(rewardCents);
        payment.setRejectionReasons(reasons);
        payment.setInitiativeRejectionReasons(CommonPaymentUtilities.getInitiativeRejectionReason(payment.getInitiativeId(), reasons));
        payment.setTrxChargeDate(now);
        payment.setUpdateDate(now.toLocalDateTime());
        payment.setAmountCents(enriched.getAmountCents());
        payment.setEffectiveAmountCents(enriched.getEffectiveAmountCents());
        payment.setAmountCurrency(enriched.getAmountCurrency());
        payment.setIdTrxAcquirer(enriched.getIdTrxAcquirer());
        payment.setMerchantId(enriched.getMerchantId());
        payment.setBusinessName(enriched.getBusinessName());
        payment.setMerchantFiscalCode(enriched.getMerchantFiscalCode());
        payment.setVat(enriched.getVat());
        payment.setFranchiseName(enriched.getFranchiseName());
        payment.setPointOfSaleType(enriched.getPointOfSaleType());
        payment.setAcquirerId(enriched.getAcquirerId());
        payment.setPointOfSaleId(enriched.getPointOfSaleId());
        payment.setAdditionalProperties(enriched.getAdditionalProperties());
        payment.incrementTransactionRevision();
    }

    private static AuthPaymentDTO.AuthPaymentDTOBuilder<?, ?> response(Transaction payment, Transaction enriched) {
        return AuthPaymentDTO.builder()
                .trxCode(payment.getTrxCode())
                .trxDate(payment.getTrxDate())
                .initiativeId(payment.getInitiativeId())
                .initiativeName(payment.getInitiativeName())
                .businessName(enriched.getBusinessName())
                .status(payment.getStatus())
                .rewardCents(payment.getRewardCents())
                .rejectionReasons(payment.getRejectionReasons())
                .additionalProperties(enriched.getAdditionalProperties());
    }

    record Identity(String id, String initiativeId, String trxCode, String userId, String channel,
                    Boolean extended, Long voucherCap) {
        static Identity from(Transaction payment) {
            return new Identity(payment.getId(), payment.getInitiativeId(), payment.getTrxCode(), payment.getUserId(),
                    payment.getChannel(), payment.getExtendedAuthorization(), payment.getVoucherAmountCents());
        }
    }

    record LegacyExpectation(Long nextVersion, Long rewardCents, Outcome rejected) {
    }

    record Preparation(Transaction enriched, OwnedPolicy owned, BeneficiaryBudgetKey key, LegacyExpectation expected) {
    }
}
