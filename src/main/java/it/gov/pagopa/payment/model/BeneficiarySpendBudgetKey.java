package it.gov.pagopa.payment.model;

import java.util.Objects;

public record BeneficiarySpendBudgetKey(
        String initiativeId,
        BeneficiaryType beneficiaryType,
        String beneficiaryId) {

    public enum BeneficiaryType {
        INDIVIDUAL,
        HOUSEHOLD
    }

    public BeneficiarySpendBudgetKey {
        requireId(initiativeId, "initiativeId");
        Objects.requireNonNull(beneficiaryType, "beneficiaryType is required");
        requireId(beneficiaryId, "beneficiaryId");
    }

    public static BeneficiarySpendBudgetKey resolve(
            String initiativeId, BeneficiaryType beneficiaryType, String userId, String familyId) {
        Objects.requireNonNull(beneficiaryType, "beneficiaryType is required");
        String beneficiaryId = switch (beneficiaryType) {
            case INDIVIDUAL -> requireId(userId, "userId");
            case HOUSEHOLD -> requireId(familyId, "familyId");
        };
        return new BeneficiarySpendBudgetKey(initiativeId, beneficiaryType, beneficiaryId);
    }

    private static String requireId(String id, String name) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return id;
    }
}
