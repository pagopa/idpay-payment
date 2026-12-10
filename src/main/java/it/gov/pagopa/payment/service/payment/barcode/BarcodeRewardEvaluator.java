package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class BarcodeRewardEvaluator {

    private BarcodeRewardEvaluator() {
    }

    public record Budget(long grantCents, long allocatedSpendCents, long previousCount) {
        public Budget {
            if (grantCents < 0 || allocatedSpendCents < 0 || allocatedSpendCents > grantCents || previousCount < 0) {
                throw new IllegalArgumentException("Invalid beneficiary budget or count");
            }
        }

        public long availableCents() {
            return grantCents - allocatedSpendCents;
        }
    }

    // The caller must obtain the mode from a verified policy/ownership contract, not from the request.
    public sealed interface Voucher permits LegacyVoucher, PerBarcodeVoucher {
    }

    public record LegacyVoucher(Long capCents, Long previousRewardCents) implements Voucher {
        public LegacyVoucher {
            if (capCents != null && capCents < 0) {
                throw new IllegalArgumentException("Legacy voucher cap must be nonnegative");
            }
        }
    }

    public record PerBarcodeVoucher(long capCents) implements Voucher {
        public PerBarcodeVoucher {
            if (capCents <= 0) {
                throw new IllegalArgumentException("Stored per-barcode cap must be positive");
            }
        }

        public static PerBarcodeVoucher atIssuance(Long selectedCapCents, Budget budget) {
            long available = budget.availableCents();
            if (available == 0) {
                throw new IllegalArgumentException("Cannot set a per-barcode cap on an exhausted budget");
            }
            if (selectedCapCents != null && (selectedCapCents <= 0 || selectedCapCents > available)) {
                throw new IllegalArgumentException("Selected per-barcode cap must be positive and within the available budget");
            }
            return new PerBarcodeVoucher(selectedCapCents == null ? available : selectedCapCents);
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
                                      Budget budget, Voucher voucher) {
        Objects.requireNonNull(policy, "policy is required");
        Objects.requireNonNull(budget, "budget is required");
        Objects.requireNonNull(voucher, "voucher mode is required");
        boolean independent = voucher instanceof PerBarcodeVoucher;
        if (independent && (policy.productCapsCents() != null || policy.countRange() != null)) {
            throw new IllegalArgumentException("Per-barcode vouchers require a policy without product or count limits");
        }

        long available = budget.availableCents();
        if (eligibleAmountCents <= 0) {
            return new Evaluation(Outcome.INVALID_AMOUNT, 0, available, 0);
        }
        if (available == 0) {
            return new Evaluation(Outcome.BUDGET_EXHAUSTED, 0, 0, 0);
        }

        boolean countRejected = policy.countRange() != null && !policy.countRange().allowsNext(budget.previousCount());
        long rounded = countRejected ? 0 : calculateReward(policy, eligibleAmountCents);
        if (!countRejected && rounded == 0) {
            return new Evaluation(Outcome.NO_REWARD, 0, available, 0);
        }

        Long productCap = null;
        if (policy.productCapsCents() != null) {
            productCap = productType == null ? null : policy.productCapsCents().get(productType);
            if (productCap == null) {
                return new Evaluation(Outcome.TRANSACTION_PRODUCT_TYPE_NOT_VALID, 0, available, 0);
            }
        }
        if (countRejected) {
            return new Evaluation(Outcome.TRX_RULE_TRXCOUNT_FAIL, 0, available, 1);
        }

        return applyVoucherCaps(voucher, Math.min(rounded, available), available, productCap);
    }

    private static Evaluation applyVoucherCaps(Voucher voucher, long reward, long available, Long productCap) {
        return switch (voucher) {
            case PerBarcodeVoucher(long capCents) -> {
                long cappedReward = Math.min(reward, capCents);
                yield new Evaluation(Outcome.REWARDED, cappedReward, available - cappedReward, 1);
            }
            case LegacyVoucher(Long capCents, Long previousRewardCents) -> {
                long cappedReward = applyLegacyCap(reward, productCap, previousRewardCents);
                cappedReward = applyLegacyCap(cappedReward, capCents, previousRewardCents);
                // Positive pre-cap reward reaches Calculator's update gate, even if capped to zero.
                int countDelta = previousRewardCents == null ? 1 : 0;
                yield new Evaluation(Outcome.REWARDED, cappedReward, available - cappedReward, countDelta);
            }
        };
    }

    private static long calculateReward(BarcodeRewardPolicy policy, long amountCents) {
        BigDecimal factor = policy.percentage().setScale(4, RoundingMode.HALF_DOWN)
                .movePointLeft(2).setScale(4, RoundingMode.HALF_DOWN);
        return factor.multiply(BigDecimal.valueOf(amountCents)).setScale(0, RoundingMode.HALF_DOWN).longValueExact();
    }

    private static long applyLegacyCap(long reward, Long cap, Long previousReward) {
        if (cap == null) {
            return reward;
        }
        long used = previousReward == null ? 0 : Math.max(0, previousReward);
        return Math.clamp(cap - used, 0, reward);
    }
}
