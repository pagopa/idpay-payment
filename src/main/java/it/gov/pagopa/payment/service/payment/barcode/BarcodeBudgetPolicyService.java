package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetPolicyUnavailableException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import org.springframework.stereotype.Service;

@Service
public class BarcodeBudgetPolicyService {

    private final BarcodeRewardPolicyRepository policies;

    public BarcodeBudgetPolicyService(BarcodeRewardPolicyRepository policies) {
        this.policies = policies;
    }

    BarcodeRewardPolicy requirePaymentPolicy(String initiativeId) {
        try {
            return policies.getPublishedPolicy(initiativeId);
        } catch (IllegalStateException e) {
            throw policyUnavailable(e);
        }
    }

    static BeneficiaryBudgetPolicyUnavailableException policyUnavailable(Throwable cause) {
        return new BeneficiaryBudgetPolicyUnavailableException(cause);
    }
}
