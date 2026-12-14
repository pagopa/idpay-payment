package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.CountRange;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Budget;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Evaluation;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BarcodeRewardEvaluatorTest {

    private static final Budget FULL_BUDGET = new Budget(10_000, 0, 0);
    private static final Voucher FULL_BUDGET_VOUCHER = Voucher.atIssuance(null, FULL_BUDGET);
    private static final BarcodeRewardPolicy FLAT = policy("30", null, null);
    private static final Map<String, Long> PRODUCT_CAPS = Map.of("type-a", 3_000L, "type-b", 7_000L);

    @ParameterizedTest
    @CsvSource({"30,15,4", "30,16,5", "30.00504,10000,3000", "30.00506,10000,3001"})
    void matchesCalculatorPercentageAndWholeCentRounding(String percentage, long amount, long reward) {
        assertEquals(new Evaluation(REWARDED, reward, 10_000 - reward, 1),
                evaluate(policy(percentage, null, null), amount, null, FULL_BUDGET, FULL_BUDGET_VOUCHER));
    }

    @Test
    void distinguishesInvalidAmountNoRewardAndExhaustion() {
        assertEquals(new Evaluation(INVALID_AMOUNT, 0, 10_000, 0),
                evaluate(FLAT, 0, null, FULL_BUDGET, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(NO_REWARD, 0, 10_000, 0),
                evaluate(FLAT, 1, null, FULL_BUDGET, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(NO_REWARD, 0, 10_000, 0),
                evaluate(policy("0", null, null), 100, null, FULL_BUDGET, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(REWARDED, 500, 0, 1),
                evaluate(FLAT, 10_000, null, new Budget(10_000, 9_500, 1), FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(BUDGET_EXHAUSTED, 0, 0, 0),
                evaluate(FLAT, 10_000, null, new Budget(10_000, 10_000, 2), FULL_BUDGET_VOUCHER));
    }

    @Test
    void budgetRejectsNegativeValuesAndAllocatedSpendAboveInitialAmount() {
        assertThrows(IllegalArgumentException.class, () -> new Budget(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Budget(1, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Budget(1, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> new Budget(1, 0, -1));
    }

    @Test
    void voucherRejectsNonPositiveStoredCap() {
        assertThrows(IllegalArgumentException.class, () -> new Voucher(0));
    }

    @Test
    void decoderUsesEnrichedProductTypeAndDoesNotSubtractAggregateSpendFromProductOrVoucherLimits() {
        var decoder = policy("100", PRODUCT_CAPS, null);
        var budget = new Budget(15_000, 4_000, 1);
        assertEquals(new Evaluation(REWARDED, 3_000, 8_000, 1),
                evaluate(decoder, 8_000, "type-a", budget, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(REWARDED, 7_000, 4_000, 1),
                evaluate(decoder, 8_000, "type-b", budget, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(REWARDED, 2_500, 8_500, 0),
                evaluate(decoder, 8_000, "type-a", budget, new Voucher(8_000), 500L));
        assertEquals(new Evaluation(REWARDED, 4_500, 6_500, 0),
                evaluate(decoder, 8_000, "type-b", budget, new Voucher(5_000), 500L));
        for (String unknown : new String[]{null, "unknown"}) {
            assertEquals(new Evaluation(TRANSACTION_PRODUCT_TYPE_NOT_VALID, 0, 11_000, 0),
                    evaluate(decoder, 8_000, unknown, budget, FULL_BUDGET_VOUCHER));
        }
    }

    @Test
    void countRuleFailurePrecedesProductTypeFailureAndRoundedZeroReward() {
        var oneSpend = policy("30", PRODUCT_CAPS, new CountRange(null, false, 1L, true));
        assertEquals(new Evaluation(REWARDED, 30, 9_970, 1),
                evaluate(oneSpend, 100, "type-a", FULL_BUDGET, FULL_BUDGET_VOUCHER));
        var after = new Budget(10_000, 30, 1);
        assertEquals(new Evaluation(TRX_RULE_TRXCOUNT_FAIL, 0, 9_970, 1),
                evaluate(oneSpend, 100, "type-a", after, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(TRX_RULE_TRXCOUNT_FAIL, 0, 9_970, 1),
                evaluate(oneSpend, 100, "unknown", after, FULL_BUDGET_VOUCHER));
        assertEquals(new Evaluation(NO_REWARD, 0, 10_000, 0),
                evaluate(oneSpend, 1, "type-a", FULL_BUDGET, FULL_BUDGET_VOUCHER));
        var zeroProductCap = policy("30", Map.of("type-a", 0L), null);
        assertEquals(new Evaluation(REWARDED, 0, 10_000, 1),
                evaluate(zeroProductCap, 100, "type-a", FULL_BUDGET, FULL_BUDGET_VOUCHER));
    }

    @ParameterizedTest
    @CsvSource({"0,false", "1,true", "3,true", "4,false"})
    void countUsesTheCurrentAttemptWithInclusiveAndExclusiveBounds(long previousCount, boolean rewarded) {
        var policy = policy("30", null, new CountRange(2L, true, 5L, false));
        Budget budget = new Budget(10_000, 0, previousCount);
        assertEquals(rewarded ? REWARDED : TRX_RULE_TRXCOUNT_FAIL,
                evaluate(policy, 100, null, budget, FULL_BUDGET_VOUCHER).outcome());
    }

    @Test
    void voucherCapDefaultsAtIssuanceAndIsNotRevalidatedAgainstLaterBalance() {
        assertEquals(10_000, Voucher.atIssuance(null, FULL_BUDGET).capCents());
        assertEquals(10_000, Voucher.atIssuance(10_000L, FULL_BUDGET).capCents());
        for (long invalid : new long[]{0, -1, 10_001}) {
            assertThrows(IllegalArgumentException.class, () -> Voucher.atIssuance(invalid, FULL_BUDGET));
        }
        var exhausted = new Budget(0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> Voucher.atIssuance(null, exhausted));

        var first = new Budget(700, 0, 0);
        var second = new Budget(700, 500, 1);
        var voucher = Voucher.atIssuance(500L, first);
        assertEquals(new Evaluation(REWARDED, 500, 200, 1), evaluate(FLAT, 2_000, null, first, voucher));
        assertEquals(new Evaluation(REWARDED, 200, 0, 1), evaluate(FLAT, 2_000, null, second, voucher));
        assertEquals(new Evaluation(BUDGET_EXHAUSTED, 0, 0, 0),
                evaluate(FLAT, 2_000, null, new Budget(700, 700, 2), voucher));
        var afterVoid = new Budget(700, 200, 1);
        assertEquals(new Evaluation(REWARDED, 500, 0, 1), evaluate(FLAT, 2_000, null, afterVoid, voucher));
    }

    @Test
    void appliesConfiguredProductAndCountRulesWithAnyVoucherCap() {
        var voucher = Voucher.atIssuance(100L, FULL_BUDGET);
        var productPolicy = policy("30", PRODUCT_CAPS, null);
        var countPolicy = policy("30", null, new CountRange(null, false, 1L, true));
        assertEquals(new Evaluation(REWARDED, 100, 9_900, 1),
                evaluate(productPolicy, 1_000, "type-a", FULL_BUDGET, voucher));
        assertEquals(new Evaluation(TRX_RULE_TRXCOUNT_FAIL, 0, 9_970, 1),
                evaluate(countPolicy, 1_000, null, new Budget(10_000, 30, 1), voucher));
    }

    private static Evaluation evaluate(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                       Budget budget, Voucher voucher) {
        return evaluate(policy, eligibleAmountCents, productType, budget, voucher, null);
    }

    private static Evaluation evaluate(BarcodeRewardPolicy policy, long eligibleAmountCents, String productType,
                                       Budget budget, Voucher voucher, Long previousRewardCents) {
        return BarcodeRewardEvaluator.evaluate(policy, eligibleAmountCents, productType, budget, voucher,
                previousRewardCents);
    }

    private static BarcodeRewardPolicy policy(String percentage, Map<String, Long> productCaps, CountRange count) {
        return new BarcodeRewardPolicy(new SnapshotId("initiative", Instant.EPOCH), NF,
                new BigDecimal(percentage), productCaps, count);
    }
}
