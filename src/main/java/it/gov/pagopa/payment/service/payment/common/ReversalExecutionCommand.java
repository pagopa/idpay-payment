package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.dto.RevertTransactionAuditDTO;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.model.InvoiceData;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.Objects;

record ReversalExecutionCommand(
        Transaction transaction,
        long expectedRevision,
        SyncTrxStatus expectedStatus,
        long reversalAmountCents,
        long netRewardCents,
        ReversalDestination destination,
        SyncTrxStatus finalStatus,
        TransactionEventType eventType,
        InvoiceData creditNoteData,
        MultipartFile file,
        String creditNotePath,
        RevertTransactionAuditDTO auditData,
        LocalDateTime updateDate
) {
    ReversalExecutionCommand {
        Objects.requireNonNull(transaction);
        Objects.requireNonNull(expectedStatus);
        Objects.requireNonNull(destination);
        Objects.requireNonNull(finalStatus);
        Objects.requireNonNull(eventType);
        Objects.requireNonNull(auditData);
        Objects.requireNonNull(updateDate);

        if (expectedRevision < 0 || reversalAmountCents <= 0 || netRewardCents < 0) {
            throw new IllegalArgumentException("Invalid reversal revision or amount");
        }
        if (transaction.getRewardCents() == null
                || reversalAmountCents > transaction.getRewardCents()
                || netRewardCents != transaction.getRewardCents() - reversalAmountCents) {
            throw new IllegalArgumentException("Reversal amounts do not match the transaction reward");
        }
        boolean validClassification = switch (eventType) {
            case TRANSACTION_PARTIAL_REVERSAL -> netRewardCents > 0
                    && finalStatus == expectedStatus && destination == ReversalDestination.CITIZEN;
            case TRANSACTION_REFUNDED -> netRewardCents == 0 && finalStatus == SyncTrxStatus.REFUNDED;
            default -> false;
        };
        if (!validClassification) {
            throw new IllegalArgumentException("Invalid reversal event, status or destination");
        }
    }
}
