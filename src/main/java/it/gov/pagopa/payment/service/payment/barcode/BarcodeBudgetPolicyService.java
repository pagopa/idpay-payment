package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class BarcodeBudgetPolicyService {

    private final BarcodeRewardPolicyRepository policies;
    private final boolean enabled;

    public BarcodeBudgetPolicyService(BarcodeRewardPolicyRepository policies,
                                      @Value("${app.bar-code.budget-ownership.enabled:false}") boolean enabled) {
        this.policies = policies;
        this.enabled = enabled;
    }

    boolean isEnabled() {
        return enabled;
    }

    BarcodeRewardPolicy requirePaymentPolicy(String initiativeId) {
        try {
            return policies.getPublishedPolicy(initiativeId);
        } catch (IllegalStateException e) {
            throw policyUnavailable(e);
        }
    }

    static ClientExceptionWithBody policyUnavailable(Throwable cause) {
        return new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE",
                "Published barcode reward policy is missing or unsupported", cause);
    }
}
