package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class BarcodeRewardEvaluator {

    private BarcodeRewardEvaluator() {
    }

    public record Budget(long initialAmountCents, long allocatedSpendCents, long authorizationCount) {
        public Budget {
            if (initialAmountCents < 0 || allocatedSpendCents < 0 || allocatedSpendCents > initialAmountCents
                    || authorizationCount < 0) {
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

    public record Evaluation(Outcome outcome, long rewardCents, long providedRewardCents) {
        private Evaluation(Outcome rejection) {
            this(rejection, 0, 0);
        }
    }

    /**
     * Evaluates against the supplied snapshot without reserving anything.
     * The calculated reward is capped by the available budget, optional product cap, and voucher cap.
     * For example, 20% of 10,000 cents calculates 2,000; with 1,500 available, a 1,200 product cap,
     * and a 1,000 voucher cap, the awarded reward is 1,000 while providedRewardCents remains 2,000.
     */
    public static Evaluation evaluate(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                      Budget budget, Voucher voucher) {
        Objects.requireNonNull(policy, "policy is required");
        Objects.requireNonNull(budget, "budget is required");
        Objects.requireNonNull(voucher, "voucher is required");

        long availableBudgetCents = budget.availableCents();
        if (eligibleAmountCents <= 0) {
            return new Evaluation(Outcome.INVALID_AMOUNT);
        }
        if (availableBudgetCents == 0) {
            return new Evaluation(Outcome.BUDGET_EXHAUSTED);
        }

        if (policy.maxAuthorizations() != null && budget.authorizationCount() >= policy.maxAuthorizations()) {
            return new Evaluation(Outcome.TRX_RULE_TRXCOUNT_FAIL);
        }

        long calculatedRewardCents = calculateReward(policy, eligibleAmountCents);
        if (calculatedRewardCents == 0) {
            return new Evaluation(Outcome.NO_REWARD);
        }

        Long productCapCents = null;
        if (policy.productCapsCents() != null) {
            productCapCents = productType == null ? null : policy.productCapsCents().get(productType);
            if (productCapCents == null) {
                return new Evaluation(Outcome.TRANSACTION_PRODUCT_TYPE_NOT_VALID);
            }
        }
        long cappedRewardCents = Math.min(calculatedRewardCents, availableBudgetCents);
        if (productCapCents != null) {
            cappedRewardCents = Math.min(cappedRewardCents, productCapCents);
        }
        cappedRewardCents = Math.min(cappedRewardCents, voucher.capCents());
        return new Evaluation(Outcome.REWARDED, cappedRewardCents, calculatedRewardCents);
    }

    private static long calculateReward(BarcodeRewardPolicy policy, long amountCents) {
        BigDecimal factor = policy.percentage().setScale(4, RoundingMode.HALF_DOWN)
                .movePointLeft(2).setScale(4, RoundingMode.HALF_DOWN);
        return factor.multiply(BigDecimal.valueOf(amountCents)).setScale(0, RoundingMode.HALF_DOWN).longValueExact();
    }
}
