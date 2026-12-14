package it.gov.pagopa.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record BeneficiaryBudgetInitializationRequest(
        @NotBlank String initiativeId,
        @NotBlank String userId,
        String familyId,
        @NotNull JsonNode beneficiaryBudgetCents) {
}
