package it.gov.pagopa.payment.model;

import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;

public record BarcodeRewardPolicy(
        SnapshotId snapshotId,
        BeneficiaryType beneficiaryType,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal percentage,
        Map<String, Long> productCapsCents,
        Long maxAuthorizations,
        String organizationId) {

    public BarcodeRewardPolicy(SnapshotId snapshotId, BeneficiaryType beneficiaryType, LocalDate startDate,
                               LocalDate endDate, BigDecimal percentage, Map<String, Long> productCapsCents,
                               Long maxAuthorizations) {
        this(snapshotId, beneficiaryType, startDate, endDate, percentage, productCapsCents, maxAuthorizations, null);
    }

    public BarcodeRewardPolicy {
        Objects.requireNonNull(snapshotId, "snapshotId is required");
        Objects.requireNonNull(beneficiaryType, "beneficiaryType is required");
        if (startDate == null || endDate == null || startDate.isAfter(endDate)) {
            throw new IllegalArgumentException("initiative validity period must have ordered start and end dates");
        }
        if (percentage == null || percentage.signum() < 0 || percentage.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("rewardValue must be a percentage between 0 and 100");
        }
        if (maxAuthorizations != null && maxAuthorizations < 0) {
            throw new IllegalArgumentException("Maximum barcode authorizations must be nonnegative");
        }
        // An absent map is uncapped; an empty published map allows no product types.
        if (productCapsCents != null) {
            productCapsCents.forEach((key, value) -> {
                if (key == null || key.isBlank() || value == null || value < 0) {
                    throw new IllegalArgumentException("productTypeBudgetCents must map product types to nonnegative cents");
                }
            });
            productCapsCents = Map.copyOf(productCapsCents);
        }
    }

    public boolean isMultiTransactionInitiative() {
        return maxAuthorizations == null || maxAuthorizations > 1;
    }

    public boolean isActiveOn(LocalDate date) {
        Objects.requireNonNull(date, "date is required");
        return !date.isBefore(startDate) && !date.isAfter(endDate);
    }

    public record SnapshotId(String initiativeId, Instant updateDate) {
        public SnapshotId {
            if (initiativeId == null || initiativeId.isBlank()) {
                throw new IllegalArgumentException("initiativeId is required");
            }
            Objects.requireNonNull(updateDate, "updateDate is required");
        }
    }
}
