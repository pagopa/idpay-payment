package it.gov.pagopa.payment.model;

import java.util.Objects;

public record BeneficiaryBudgetKey(
        String initiativeId,
        BeneficiaryType beneficiaryType,
        String beneficiaryId) {

    public enum BeneficiaryType {
        PF,
        NF
    }

    public BeneficiaryBudgetKey {
        requireId(initiativeId, "initiativeId");
        Objects.requireNonNull(beneficiaryType, "beneficiaryType is required");
        requireId(beneficiaryId, "beneficiaryId");
    }

    public static BeneficiaryBudgetKey resolve(
            String initiativeId, BeneficiaryType beneficiaryType, String userId, String familyId) {
        Objects.requireNonNull(beneficiaryType, "beneficiaryType is required");
        String beneficiaryId = switch (beneficiaryType) {
            case PF -> requireId(userId, "userId");
            case NF -> requireId(familyId, "familyId");
        };
        return new BeneficiaryBudgetKey(initiativeId, beneficiaryType, beneficiaryId);
    }

    private static String requireId(String id, String name) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return id;
    }
}
