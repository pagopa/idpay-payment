package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.performancelogger.PerformanceLog;
import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties;
import it.gov.pagopa.payment.configuration.BarcodeBudgetOwnershipProperties.Owner;
import it.gov.pagopa.payment.exception.custom.BeneficiarySpendBudgetGrantConflictException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiarySpendBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiarySpendBudgetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.bar-code.budget-ownership.enabled", havingValue = "true")
public class BarcodeBudgetInitializationServiceImpl implements BarcodeBudgetInitializationService {

    private final BarcodeBudgetOwnershipProperties ownership;
    private final BarcodeRewardPolicyRepository policies;
    private final BeneficiarySpendBudgetRepository budgets;

    @Override
    @PerformanceLog("INITIALIZE_BARCODE_BUDGET")
    public void initialize(String initiativeId, String userId, String familyId, long beneficiaryBudgetCents) {
        var initiative = ownership.initiatives().get(initiativeId);
        if (initiative == null) {
            throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_OWNER_UNKNOWN",
                    "Initiative budget ownership is not configured");
        }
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
        BeneficiarySpendBudgetKey key;
        try {
            key = BeneficiarySpendBudgetKey.resolve(initiativeId, policy.beneficiaryType(), userId, familyId);
        } catch (IllegalArgumentException e) {
            throw new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST, e.getMessage());
        }
        try {
            budgets.initialize(key, beneficiaryBudgetCents);
        } catch (BeneficiarySpendBudgetGrantConflictException e) {
            throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BARCODE_BUDGET_GRANT_CONFLICT", e.getMessage());
        }
    }

    private ClientExceptionWithBody policyUnavailable(Throwable cause) {
        return new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BARCODE_BUDGET_POLICY_UNAVAILABLE",
                "Published barcode reward policy is not available at the configured revision", cause);
    }
}
