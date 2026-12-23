package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.model.InvoiceData;

import java.time.LocalDateTime;
import java.util.Objects;

public record PartialReversalCommand(
        String transactionId,
        String initiativeId,
        String merchantId,
        SyncTrxStatus expectedStatus,
        long expectedRevision,
        long expectedRewardCents,
        long reversalAmountCents,
        InvoiceData creditNoteData,
        Reward updatedReward,
        LocalDateTime updateDate
) {
    public PartialReversalCommand {
        Objects.requireNonNull(transactionId);
        Objects.requireNonNull(initiativeId);
        Objects.requireNonNull(merchantId);
        Objects.requireNonNull(expectedStatus);
        Objects.requireNonNull(updatedReward);
        Objects.requireNonNull(updateDate);

        if (expectedStatus != SyncTrxStatus.CAPTURED
                && expectedStatus != SyncTrxStatus.INVOICED
                && expectedStatus != SyncTrxStatus.REWARDED) {
            throw new IllegalArgumentException("Invalid status for a partial reversal");
        }
        if (expectedRevision < 0 || reversalAmountCents <= 0
                || reversalAmountCents >= expectedRewardCents) {
            throw new IllegalArgumentException("Invalid revision or partial reversal amount");
        }
        if (!initiativeId.equals(updatedReward.getInitiativeId())
                || !Long.valueOf(expectedRewardCents - reversalAmountCents).equals(updatedReward.getAccruedRewardCents())
                || updatedReward.getCounters() == null) {
            throw new IllegalArgumentException("The updated reward and counters must correspond to the reversal");
        }
    }

    public long netRewardCents() {
        return expectedRewardCents - reversalAmountCents;
    }
}
