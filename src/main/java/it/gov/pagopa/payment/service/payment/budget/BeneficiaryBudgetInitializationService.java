package it.gov.pagopa.payment.service.payment.budget;

import java.time.OffsetDateTime;

public interface BeneficiaryBudgetInitializationService {

    void initialize(String initiativeId, String userId, String familyId, long initialAmountCents);
    void initialize(String initiativeId, String userId, String familyId, long initialAmountCents, OffsetDateTime onboardingAttemptAt);
}
