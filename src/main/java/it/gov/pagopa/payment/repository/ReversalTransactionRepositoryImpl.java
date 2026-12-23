package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.connector.event.trx.ReversalEventPayloadMapper;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class ReversalTransactionRepositoryImpl implements ReversalTransactionRepository {

    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final ReversalEventPayloadMapper reversalEventPayloadMapper;

    @Override
    @Transactional
    public Transaction updateTotalReversalAndCreateEvent(TotalReversalCommand command) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("transactionId", command.transactionId());
        metadata.put("transactionRevision", command.expectedRevision() + 1);
        metadata.put("reversalAmountCents", command.reversalAmountCents());
        metadata.put("reversalDestination", command.destination().name());
        entityManager.createNativeQuery("SELECT set_config('idpay.reversal_metadata', :metadata, true)")
                .setParameter("metadata", objectMapper.writeValueAsString(metadata)).getSingleResult();

        int updatedRows = entityManager.createNativeQuery("""
                        UPDATE "idpay-pagamenti".transaction
                        SET status = 'REFUNDED', "rewardCents" = 0,
                            rewards = CAST(:rewards AS jsonb),
                            "counterVersion" = COALESCE(CAST(:counterVersion AS bigint), "counterVersion"),
                            "creditNoteData" = COALESCE(CAST(:creditNoteData AS jsonb), "creditNoteData"),
                            "updateDate" = :updateDate,
                            "transactionRevision" = "transactionRevision" + 1
                        WHERE id = :transactionId AND "initiativeId" = :initiativeId
                          AND "merchantId" = :merchantId
                          AND status = :expectedStatus AND "transactionRevision" = :expectedRevision
                          AND "rewardCents" = :expectedRewardCents
                        """)
                .setParameter("rewards", objectMapper.writeValueAsString(Map.of(command.initiativeId(), command.updatedReward())))
                .setParameter("counterVersion", command.updatedReward().getCounters() == null ? null : command.updatedReward().getCounters().getVersion())
                .setParameter("creditNoteData", command.creditNoteData() == null ? null : objectMapper.writeValueAsString(command.creditNoteData()))
                .setParameter("updateDate", command.updateDate())
                .setParameter("transactionId", command.transactionId())
                .setParameter("initiativeId", command.initiativeId())
                .setParameter("merchantId", command.merchantId())
                .setParameter("expectedStatus", command.expectedStatus().name())
                .setParameter("expectedRevision", command.expectedRevision())
                .setParameter("expectedRewardCents", command.reversalAmountCents())
                .executeUpdate();
        if (updatedRows != 1) {
            throw new TransactionConflictException(ExceptionCode.TRANSACTION_CONFLICT,
                    "Transaction [%s] changed while the total reversal was in progress".formatted(command.transactionId()));
        }
        entityManager.createNativeQuery("SELECT set_config('idpay.reversal_metadata', '', true)").getSingleResult();
        Transaction updated = entityManager.find(Transaction.class, command.transactionId());
        entityManager.refresh(updated);
        return updated;
    }

    @Override
    @Transactional
    public Transaction updatePartialReversalAndCreateEvent(PartialReversalCommand command) {
        int updatedRows = entityManager.createNativeQuery("""
                        UPDATE "idpay-pagamenti".transaction
                        SET "rewardCents" = :netRewardCents,
                            "partialReversalAmountCents" = :reversalAmountCents,
                            rewards = CAST(:rewards AS jsonb),
                            "counterVersion" = :counterVersion,
                            "creditNoteData" = COALESCE(CAST(:creditNoteData AS jsonb), "creditNoteData"),
                            "updateDate" = :updateDate,
                            "transactionRevision" = "transactionRevision" + 1
                        WHERE id = :transactionId
                          AND "initiativeId" = :initiativeId
                          AND "merchantId" = :merchantId
                          AND jsonb_typeof(initiatives) = 'array'
                          AND jsonb_array_length(initiatives) = 1
                          AND initiatives ->> 0 = :initiativeId
                          AND status = :expectedStatus
                          AND "transactionRevision" = :expectedRevision
                          AND "rewardCents" = :expectedRewardCents
                          AND "partialReversalAmountCents" IS NULL
                        """)
                .setParameter("netRewardCents", command.netRewardCents())
                .setParameter("reversalAmountCents", command.reversalAmountCents())
                .setParameter("rewards", objectMapper.writeValueAsString(
                        Map.of(command.initiativeId(), command.updatedReward())))
                .setParameter("counterVersion", command.updatedReward().getCounters().getVersion())
                .setParameter("creditNoteData", command.creditNoteData() == null ? null : objectMapper.writeValueAsString(command.creditNoteData()))
                .setParameter("updateDate", command.updateDate())
                .setParameter("transactionId", command.transactionId())
                .setParameter("initiativeId", command.initiativeId())
                .setParameter("merchantId", command.merchantId())
                .setParameter("expectedStatus", command.expectedStatus().name())
                .setParameter("expectedRevision", command.expectedRevision())
                .setParameter("expectedRewardCents", command.expectedRewardCents())
                .executeUpdate();

        if (updatedRows != 1) {
            throw new TransactionConflictException(
                    ExceptionCode.TRANSACTION_CONFLICT,
                    "Transaction [%s] changed while the partial reversal was in progress"
                            .formatted(command.transactionId()));
        }

        Transaction updatedTransaction = entityManager.find(Transaction.class, command.transactionId());
        entityManager.refresh(updatedTransaction);
        appendPartialReversalEvent(updatedTransaction, command.reversalAmountCents());
        return updatedTransaction;
    }

    private void appendPartialReversalEvent(Transaction updatedTransaction, long reversalAmountCents) {
        Object[] metadata = (Object[]) entityManager.createNativeQuery("""
                        SELECT nextval(pg_get_serial_sequence(
                            '"idpay-pagamenti".transaction_outbox', 'id')), clock_timestamp()
                        """)
                .getSingleResult();
        long eventId = ((Number) metadata[0]).longValue();
        OffsetDateTime occurredAt = ((Instant) metadata[1]).atOffset(ZoneOffset.UTC);

        ObjectNode payload = reversalEventPayloadMapper.buildPartialReversalPayload(
                updatedTransaction, reversalAmountCents, ReversalDestination.CITIZEN);
        payload.put("eventId", Long.toString(eventId));
        payload.put("reversalId", Long.toString(eventId));
        payload.put("schemaVersion", 1);
        payload.put("occurredAt", occurredAt.toString());

        entityManager.createNativeQuery("""
                        INSERT INTO "idpay-pagamenti".transaction_outbox (
                            id, transaction_id, user_id, event_type, payload, created_at,
                            transaction_revision, schema_version, occurred_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            :eventId, :transactionId, :userId, :eventType, CAST(:payload AS jsonb),
                            :occurredAt, :transactionRevision, 1, :occurredAt
                        )
                        """)
                .setParameter("eventId", eventId)
                .setParameter("transactionId", updatedTransaction.getId())
                .setParameter("userId", updatedTransaction.getUserId())
                .setParameter("eventType", TransactionEventType.TRANSACTION_PARTIAL_REVERSAL.name())
                .setParameter("payload", objectMapper.writeValueAsString(payload))
                .setParameter("occurredAt", occurredAt)
                .setParameter("transactionRevision", updatedTransaction.getTransactionRevision())
                .executeUpdate();
    }
}
