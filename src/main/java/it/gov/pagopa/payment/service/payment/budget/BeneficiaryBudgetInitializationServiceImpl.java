package it.gov.pagopa.payment.service.payment.budget;

import it.gov.pagopa.common.performancelogger.PerformanceLog;
import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.payment.exception.custom.BeneficiaryBudgetAmountConflictException;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey;
import it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository;
import it.gov.pagopa.payment.repository.BeneficiaryBudgetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;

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
            throw new ClientExceptionWithBody(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE",
                    "Published barcode reward policy is missing or unsupported", e);
        }
        BeneficiaryBudgetKey key;
        try {
            key = BeneficiaryBudgetKey.resolve(initiativeId, policy.beneficiaryType(), userId, familyId);
        } catch (IllegalArgumentException e) {
            throw new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST, e.getMessage());
        }
        try {
            budgets.initialize(key, initialAmountCents);
        } catch (BeneficiaryBudgetAmountConflictException e) {
            throw new ClientExceptionWithBody(HttpStatus.CONFLICT, "PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT", e.getMessage());
        }
    }
}
