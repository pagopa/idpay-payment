package it.gov.pagopa.payment.service.payment.budget;

public interface BeneficiaryBudgetInitializationService {

    void initialize(String initiativeId, String userId, String familyId, long initialAmountCents);
}
