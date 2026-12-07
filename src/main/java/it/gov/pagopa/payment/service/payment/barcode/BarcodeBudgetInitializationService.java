package it.gov.pagopa.payment.service.payment.barcode;

public interface BarcodeBudgetInitializationService {

    void initialize(String initiativeId, String userId, String familyId, long beneficiaryBudgetCents);
}
