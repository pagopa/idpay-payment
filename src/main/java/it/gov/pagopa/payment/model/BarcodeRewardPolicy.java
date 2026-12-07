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
        CountRange countRange,
        String organizationId) {

    public BarcodeRewardPolicy(SnapshotId snapshotId, BeneficiaryType beneficiaryType, LocalDate startDate,
                               LocalDate endDate, BigDecimal percentage, Map<String, Long> productCapsCents,
                               CountRange countRange) {
        this(snapshotId, beneficiaryType, startDate, endDate, percentage, productCapsCents, countRange, null);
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

    public record CountRange(Long from, boolean fromIncluded, Long to, boolean toIncluded) {
        public CountRange {
            if ((from == null && to == null) || (from != null && from < 0) || (to != null && to < 0)) {
                throw new IllegalArgumentException("trxCount requires at least one nonnegative bound");
            }
            if (from != null && from == Long.MAX_VALUE && !fromIncluded) {
                throw new IllegalArgumentException("trxCount has no valid transaction ordinal");
            }
            long first = from == null ? 1 : Math.max(1, fromIncluded ? from : from + 1);
            long last = to == null ? Long.MAX_VALUE : toIncluded ? to : to - 1;
            if (first > last) {
                throw new IllegalArgumentException("trxCount has no valid transaction ordinal");
            }
        }

        public boolean allowsNext(long previousCount) {
            // Calculator compares the old counter to each configured bound minus one.
            return (from == null || (fromIncluded ? previousCount >= from - 1 : previousCount > from - 1))
                    && (to == null || (toIncluded ? previousCount <= to - 1 : previousCount < to - 1));
        }
    }
}
