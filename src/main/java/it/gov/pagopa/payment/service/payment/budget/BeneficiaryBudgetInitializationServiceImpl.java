package it.gov.pagopa.payment.service.payment.budget;

import it.gov.pagopa.common.performancelogger.PerformanceLog;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetInitializationInvalidException;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class BeneficiaryBudgetInitializationServiceImpl implements BeneficiaryBudgetInitializationService {

    private final BarcodeRewardPolicyRepository policies;
    private final BeneficiaryBudgetRepository budgets;

    @Override
    @PerformanceLog("INITIALIZE_BENEFICIARY_BUDGET")
    public void initialize(String initiativeId, String userId, String familyId, long initialAmountCents) {
        initialize(initiativeId, userId, familyId, initialAmountCents, null);
    }

    @Override
    public void initialize(String initiativeId, String userId, String familyId, long initialAmountCents, OffsetDateTime onboardingAttemptAt) {
        if (onboardingAttemptAt != null && onboardingAttemptAt.isAfter(OffsetDateTime.now())) {
            throw new BeneficiaryBudgetInitializationInvalidException("onboardingAttemptAt cannot be in the future", null);
        }
        BarcodeRewardPolicy policy;
        try {
            policy = policies.getPublishedPolicy(initiativeId);
        } catch (IllegalStateException e) {
            throw new BeneficiaryBudgetPolicyUnavailableException(e);
        }
        BeneficiaryBudgetKey key;
        try {
            key = BeneficiaryBudgetKey.resolve(initiativeId, policy.beneficiaryType(), userId, familyId);
        } catch (IllegalArgumentException e) {
            throw new BeneficiaryBudgetInitializationInvalidException(e.getMessage(), e);
        }
        if (onboardingAttemptAt != null && Long.valueOf(1L).equals(policy.maxAuthorizations())) {
            budgets.initialize(key, initialAmountCents, onboardingAttemptAt);
        } else {
            budgets.initialize(key, initialAmountCents);
        }
    }
}
