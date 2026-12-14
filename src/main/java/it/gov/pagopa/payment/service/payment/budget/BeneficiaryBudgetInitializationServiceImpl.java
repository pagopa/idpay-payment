package it.gov.pagopa.payment.service.payment.budget;

import it.gov.pagopa.common.performancelogger.PerformanceLog;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetInitializationInvalidException;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.beneficiary-budget.initialization.enabled", havingValue = "true")
public class BeneficiaryBudgetInitializationServiceImpl implements BeneficiaryBudgetInitializationService {

    private final BarcodeRewardPolicyRepository policies;
    private final BeneficiaryBudgetRepository budgets;

    @Override
    @PerformanceLog("INITIALIZE_BENEFICIARY_BUDGET")
    public void initialize(String initiativeId, String userId, String familyId, long initialAmountCents) {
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
        budgets.initialize(key, initialAmountCents);
    }
}
