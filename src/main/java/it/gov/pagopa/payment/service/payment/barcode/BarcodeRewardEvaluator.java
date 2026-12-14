package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class BarcodeRewardEvaluator {

    private BarcodeRewardEvaluator() {
    }

    public record Budget(long initialAmountCents, long allocatedSpendCents, long previousCount) {
        public Budget {
            if (initialAmountCents < 0 || allocatedSpendCents < 0 || allocatedSpendCents > initialAmountCents
                    || previousCount < 0) {
                throw new IllegalArgumentException("Invalid beneficiary budget or count");
            }
        }

        public long availableCents() {
            return initialAmountCents - allocatedSpendCents;
        }
    }

    public record Voucher(long capCents) {
        public Voucher {
            if (capCents <= 0) {
                throw new IllegalArgumentException("Stored voucher cap must be positive");
            }
        }

        public static Voucher atIssuance(Long selectedCapCents, Budget budget) {
            long available = budget.availableCents();
            if (available == 0) {
                throw new IllegalArgumentException("Cannot set a voucher cap on an exhausted budget");
            }
            if (selectedCapCents != null && (selectedCapCents <= 0 || selectedCapCents > available)) {
                throw new IllegalArgumentException("Selected voucher cap must be positive and within the available budget");
            }
            return new Voucher(selectedCapCents == null ? available : selectedCapCents);
        }
    }

    public enum Outcome {
        REWARDED,
        NO_REWARD,
        INVALID_AMOUNT,
        BUDGET_EXHAUSTED,
        TRX_RULE_TRXCOUNT_FAIL,
        TRANSACTION_PRODUCT_TYPE_NOT_VALID
    }

    public record Evaluation(Outcome outcome, long rewardCents, long availableAfterCents, int countDelta) {
    }

    /**
     * Evaluates against the supplied snapshot without reserving anything. The delta describes the
     * policy's counter outcome, not permission to persist a rejection, refund, or replay.
     */
    public static Evaluation evaluate(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                      Budget budget, Voucher voucher, Long previousRewardCents) {
        Objects.requireNonNull(voucher, "voucher is required");
        return evaluateSpend(policy, eligibleAmountCents, productType, budget, voucher.capCents(), previousRewardCents);
    }

    static Evaluation evaluateWithoutStoredCap(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                               Budget budget, Long previousRewardCents) {
        return evaluateSpend(policy, eligibleAmountCents, productType, budget, null, previousRewardCents);
    }

    private static Evaluation evaluateSpend(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                            Budget budget, Long storedCapCents, Long previousRewardCents) {
        Objects.requireNonNull(policy, "policy is required");
        Objects.requireNonNull(budget, "budget is required");
        long available = budget.availableCents();
        if (eligibleAmountCents <= 0) {
            return new Evaluation(Outcome.INVALID_AMOUNT, 0, available, 0);
        }
        if (available == 0) {
            return new Evaluation(Outcome.BUDGET_EXHAUSTED, 0, 0, 0);
        }

        if (policy.countRange() != null && !policy.countRange().allowsNext(budget.previousCount())) {
            return new Evaluation(Outcome.TRX_RULE_TRXCOUNT_FAIL, 0, available, 1);
        }

        long calculatedRewardCents = calculateReward(policy, eligibleAmountCents);
        if (calculatedRewardCents == 0) {
            return new Evaluation(Outcome.NO_REWARD, 0, available, 0);
        }

        Long productCap = null;
        if (policy.productCapsCents() != null) {
            productCap = productType == null ? null : policy.productCapsCents().get(productType);
            if (productCap == null) {
                return new Evaluation(Outcome.TRANSACTION_PRODUCT_TYPE_NOT_VALID, 0, available, 0);
            }
        }
        return applyConfiguredCaps(storedCapCents, Math.min(calculatedRewardCents, available), available, productCap,
                previousRewardCents);
    }

    private static Evaluation applyConfiguredCaps(Long voucherCapCents, long reward, long available, Long productCap,
                                                  Long previousRewardCents) {
        long cappedReward = applyCap(reward, productCap, previousRewardCents);
        cappedReward = applyCap(cappedReward, voucherCapCents, previousRewardCents);
        int countDelta = previousRewardCents == null ? 1 : 0;
        return new Evaluation(Outcome.REWARDED, cappedReward, available - cappedReward, countDelta);
    }

    static long calculateReward(BarcodeRewardPolicy policy, long amountCents) {
        BigDecimal factor = policy.percentage().setScale(4, RoundingMode.HALF_DOWN)
                .movePointLeft(2).setScale(4, RoundingMode.HALF_DOWN);
        return factor.multiply(BigDecimal.valueOf(amountCents)).setScale(0, RoundingMode.HALF_DOWN).longValueExact();
    }

    private static long applyCap(long reward, Long cap, Long previousReward) {
        if (cap == null) {
            return reward;
        }
        long used = previousReward == null ? 0 : Math.max(0, previousReward);
        return Math.clamp(cap - used, 0, reward);
    }
}
