package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Budget;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;

@Service
@RequiredArgsConstructor
class StandardBarcodeBudgetService {

    private final BarcodeBudgetPolicyService policies;
    private final BeneficiaryBudgetRepository budgets;
    private final CommonAuthServiceImpl commonAuth;

    boolean appliesTo(String channel, Boolean extendedAuthorization) {
        return policies.isEnabled() && TRX_CHANNEL_BARCODE.equals(channel) && !Boolean.TRUE.equals(extendedAuthorization);
    }

    BarcodeRewardPolicy requirePolicy(String initiativeId) {
        return policies.requirePaymentPolicy(initiativeId);
    }

    BeneficiaryBudgetKey resolveEligibleKey(BarcodeRewardPolicy policy, String userId) {
        return resolveEligibility(policy, userId).key();
    }

    EligibleBeneficiary resolveEligibility(BarcodeRewardPolicy policy, String userId) {
        String initiativeId = policy.snapshotId().initiativeId();
        WalletDTO wallet = commonAuth.checkWalletStatusAndReturn(initiativeId, userId);
        try {
            return new EligibleBeneficiary(
                    BeneficiaryBudgetKey.resolve(initiativeId, policy.beneficiaryType(), userId, wallet.getFamilyId()),
                    wallet.getFamilyId());
        } catch (IllegalArgumentException e) {
            throw new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_BENEFICIARY_UNAVAILABLE",
                    "Cannot resolve beneficiary identity for the initiative budget", e);
        }
    }

    BeneficiaryBudget readBudget(BeneficiaryBudgetKey key) {
        return budgets.findByKey(key).orElseThrow(StandardBarcodeBudgetService::missingBudget);
    }

    static ClientExceptionWithBody missingBudget() {
        return new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_NOT_INITIALIZED",
                "The beneficiary budget has not been initialized");
    }

    static Budget toEvaluatorBudget(BeneficiaryBudget budget) {
        return new Budget(budget.initialAmountCents(), budget.allocatedSpendCents(), budget.transactionCount());
    }

    record EligibleBeneficiary(BeneficiaryBudgetKey key, String familyId) {
    }
}
