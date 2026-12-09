package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Budget;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Evaluation;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Outcome;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;

@Service
@RequiredArgsConstructor
class BarcodeBudgetService {

    static final String PRODUCT_TYPE_KEY = "productType";

    private final BarcodeBudgetPolicyService policies;
    private final BeneficiaryBudgetRepository budgets;

    boolean appliesTo(String channel) {
        return TRX_CHANNEL_BARCODE.equals(channel);
    }

    BarcodeRewardPolicy requirePolicy(String initiativeId) {
        return policies.requirePaymentPolicy(initiativeId);
    }

    BeneficiaryBudgetKey resolveBudgetKey(BarcodeRewardPolicy policy, String userId, String familyId) {
        String initiativeId = policy.snapshotId().initiativeId();
        return resolveBudgetKey(initiativeId, policy.beneficiaryType(), userId, familyId);
    }

    BeneficiaryBudgetKey resolveBudgetKey(
            String initiativeId, BeneficiaryType beneficiaryType, String userId, String familyId) {
        requireBeneficiaryType(beneficiaryType);
        try {
            return BeneficiaryBudgetKey.resolve(initiativeId, beneficiaryType, userId, familyId);
        } catch (IllegalArgumentException e) {
            throw new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_BENEFICIARY_UNAVAILABLE",
                    "Cannot resolve beneficiary identity for the initiative budget", e);
        }
    }

    static BeneficiaryType requireBeneficiaryType(BeneficiaryType beneficiaryType) {
        if (beneficiaryType == null) {
            throw BarcodeBudgetPolicyService.policyUnavailable(
                    new IllegalArgumentException("beneficiaryType is required"));
        }
        return beneficiaryType;
    }

    BeneficiaryBudget readBudget(BeneficiaryBudgetKey key) {
        return budgets.findByKey(key).orElseThrow(BarcodeBudgetService::missingBudget);
    }

    static ClientExceptionWithBody missingBudget() {
        return new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED",
                "The beneficiary budget has not been initialized");
    }

    static Budget toEvaluatorBudget(BeneficiaryBudget budget) {
        return new Budget(budget.initialAmountCents(), budget.allocatedSpendCents(), budget.transactionCount());
    }

    static Evaluation evaluateReward(BarcodeRewardPolicy policy, long amountCents, String productType,
                                     BeneficiaryBudget budget, Long voucherCap, boolean extendedAuthorization) {
        if (voucherCap != null && voucherCap <= 0) {
            throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "The stored voucher amount must be positive");
        }
        if (voucherCap == null && !extendedAuthorization) {
            throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "The stored voucher amount must be positive");
        }
        var evaluatorBudget = toEvaluatorBudget(budget);
        if (voucherCap == null) {
            long availableCents = evaluatorBudget.availableCents();
            if (availableCents == 0) {
                return new Evaluation(Outcome.BUDGET_EXHAUSTED, 0, 0);
            }
            voucherCap = availableCents;
        }
        return BarcodeRewardEvaluator.evaluate(
                policy, amountCents, productType, evaluatorBudget, new Voucher(voucherCap));
    }
}
