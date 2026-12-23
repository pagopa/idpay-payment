package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.model.InvoiceData;

import java.time.LocalDateTime;
import java.util.Objects;

public record TotalReversalCommand(String transactionId, String initiativeId, String merchantId,
                                   SyncTrxStatus expectedStatus, long expectedRevision, long reversalAmountCents,
                                   ReversalDestination destination, InvoiceData creditNoteData,
                                   Reward updatedReward, LocalDateTime updateDate) {
    public TotalReversalCommand {
        Objects.requireNonNull(destination);
        Objects.requireNonNull(updatedReward);
        Objects.requireNonNull(updateDate);
        if (expectedRevision < 0 || reversalAmountCents <= 0 || !Long.valueOf(0L).equals(updatedReward.getAccruedRewardCents())
                || !initiativeId.equals(updatedReward.getInitiativeId())
                || (expectedStatus != SyncTrxStatus.CAPTURED && expectedStatus != SyncTrxStatus.INVOICED
                    && expectedStatus != SyncTrxStatus.REWARDED)) {
            throw new IllegalArgumentException("Invalid total reversal command");
        }
    }
}
