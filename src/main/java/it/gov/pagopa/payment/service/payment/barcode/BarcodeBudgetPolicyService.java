package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.Owner;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.VoucherMode;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class BarcodeBudgetPolicyService {

    private final BarcodeBudgetOwnershipProperties ownership;
    private final BarcodeRewardPolicyRepository policies;

    boolean isEnabled() {
        return ownership.enabled();
    }

    private BarcodeBudgetOwnershipProperties.Initiative requireOwnership(String initiativeId) {
        var initiative = ownership.initiatives().get(initiativeId);
        if (initiative == null) {
            throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_OWNER_UNKNOWN",
                    "Initiative budget ownership is not configured");
        }
        return initiative;
    }

    boolean isPaymentOwned(String initiativeId) {
        return requireOwnership(initiativeId).owner() == Owner.PAYMENT;
    }

    OwnedPolicy requirePaymentPolicy(String initiativeId) {
        var initiative = requireOwnership(initiativeId);
        if (initiative.owner() != Owner.PAYMENT) {
            throw new ClientExceptionWithBody(HttpStatus.FORBIDDEN, "PAYMENT_BARCODE_BUDGET_NOT_OWNED",
                    "Payment does not own the initiative budget");
        }
        BarcodeRewardPolicy policy;
        try {
            policy = policies.getPublishedPolicy(initiativeId);
        } catch (IllegalStateException e) {
            throw policyUnavailable(e);
        }
        if (!policy.snapshotId().equals(new BarcodeRewardPolicy.SnapshotId(initiativeId, initiative.policyUpdateDate()))) {
            throw policyUnavailable(null);
        }
        return new OwnedPolicy(policy, initiative.voucherMode());
    }

    static ClientExceptionWithBody policyUnavailable(Throwable cause) {
        return new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE",
                "Published barcode reward policy is not available at the configured revision", cause);
    }

    record OwnedPolicy(BarcodeRewardPolicy policy, VoucherMode voucherMode) {
    }
}
