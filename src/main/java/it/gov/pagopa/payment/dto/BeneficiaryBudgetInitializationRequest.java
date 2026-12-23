package it.gov.pagopa.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;
import java.time.OffsetDateTime;

public record BeneficiaryBudgetInitializationRequest(
        @NotBlank String initiativeId,
        @NotBlank String userId,
        String familyId,
        @NotNull JsonNode beneficiaryBudgetCents,
        OffsetDateTime onboardingAttemptAt) {
    public BeneficiaryBudgetInitializationRequest(String initiativeId, String userId, String familyId, JsonNode beneficiaryBudgetCents) {
        this(initiativeId, userId, familyId, beneficiaryBudgetCents, null);
    }
}
