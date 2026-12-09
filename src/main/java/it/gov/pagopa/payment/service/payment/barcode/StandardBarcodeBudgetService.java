package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.VoucherMode;
import it.gov.pagopa.payment.connector.rest.wallet.dto.WalletDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.model.BeneficiaryBudget;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetPolicyService.OwnedPolicy;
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

    boolean appliesToStandardIssuance(String channel) {
        return TRX_CHANNEL_BARCODE.equals(channel) && policies.isEnabled();
    }

    boolean appliesToSpend(Transaction payment) {
        if (!TRX_CHANNEL_BARCODE.equals(payment.getChannel()) || !policies.isEnabled()) {
            return false;
        }
        if (Boolean.TRUE.equals(payment.getExtendedAuthorization())) {
            return policies.isPaymentOwned(payment.getInitiativeId());
        }
        return Boolean.FALSE.equals(payment.getExtendedAuthorization());
    }

    OwnedPolicy requirePolicy(String initiativeId, boolean extended) {
        OwnedPolicy owned = policies.requirePaymentPolicy(initiativeId);
        if (!extended && owned.voucherMode() == VoucherMode.PER_BARCODE
                && (owned.policy().productCapsCents() != null || owned.policy().countRange() != null)) {
            throw new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE",
                    "Published barcode reward policy does not support the configured voucher mode");
        }
        return owned;
    }

    BeneficiaryBudgetKey resolveEligibleKey(OwnedPolicy owned, String userId) {
        return resolveEligibility(owned, userId).key();
    }

    EligibleBeneficiary resolveEligibility(OwnedPolicy owned, String userId) {
        String initiativeId = owned.policy().snapshotId().initiativeId();
        WalletDTO wallet = commonAuth.checkWalletStatusAndReturn(initiativeId, userId);
        try {
            return new EligibleBeneficiary(
                    BeneficiaryBudgetKey.resolve(initiativeId, owned.policy().beneficiaryType(), userId, wallet.getFamilyId()),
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
