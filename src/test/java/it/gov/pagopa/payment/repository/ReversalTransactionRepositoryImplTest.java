package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.connector.event.trx.ReversalEventPayloadMapper;
import it.gov.pagopa.payment.dto.Reward;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import it.gov.pagopa.payment.exception.custom.TransactionConflictException;
import it.gov.pagopa.payment.model.InvoiceData;
import it.gov.pagopa.payment.model.counters.RewardCounters;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReversalTransactionRepositoryImplTest {

    @Mock
    private EntityManager entityManager;
    @Mock
    private ReversalEventPayloadMapper reversalEventPayloadMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void updatesRewardAndWritesEventWithoutChangingTransactionStatus() {
        PartialReversalCommand command = command(4_000L);
        Query update = mock(Query.class);
        Query metadata = mock(Query.class);
        Query insert = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(update, metadata, insert);
        when(update.setParameter(anyString(), any())).thenReturn(update);
        when(update.executeUpdate()).thenReturn(1);
        when(metadata.getSingleResult()).thenReturn(new Object[]{42L, Instant.parse("2026-01-01T10:00:00Z")});
        when(insert.setParameter(anyString(), any())).thenReturn(insert);

        Transaction updated = Transaction.builder()
                .id(command.transactionId())
                .userId("user")
                .status(SyncTrxStatus.INVOICED)
                .rewardCents(command.netRewardCents())
                .transactionRevision(command.expectedRevision() + 1)
                .build();
        when(entityManager.find(Transaction.class, command.transactionId())).thenReturn(updated);
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("eventType", TransactionEventType.TRANSACTION_PARTIAL_REVERSAL.name());
        when(reversalEventPayloadMapper.buildPartialReversalPayload(
                updated, 4_000L, ReversalDestination.CITIZEN)).thenReturn(payload);

        Transaction result = repository().updatePartialReversalAndCreateEvent(command);

        assertSame(updated, result);
        assertEquals(SyncTrxStatus.INVOICED, result.getStatus());
        assertEquals(6_000L, result.getRewardCents());
        verify(update).setParameter("netRewardCents", 6_000L);
        verify(update).setParameter("reversalAmountCents", 4_000L);
        verify(update).setParameter("expectedRewardCents", 10_000L);
        verify(update).setParameter("expectedRevision", 2L);
        verify(update).setParameter("expectedStatus", "INVOICED");
        verify(update).setParameter("counterVersion", 8L);
        verify(insert).setParameter("eventType", TransactionEventType.TRANSACTION_PARTIAL_REVERSAL.name());
        verify(insert).setParameter("transactionRevision", 3L);
        verify(insert).executeUpdate();
        assertEquals("42", payload.get("eventId").asText());
        assertEquals("42", payload.get("reversalId").asText());
        assertEquals(1, payload.get("schemaVersion").asInt());
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(entityManager, times(3)).createNativeQuery(sqlCaptor.capture());
        List<String> sql = sqlCaptor.getAllValues();
        assertTrue(sql.getFirst().contains("\"transactionRevision\" = :expectedRevision"));
        assertTrue(sql.getFirst().contains("AND \"rewardCents\" = :expectedRewardCents"));
        assertTrue(sql.getFirst().contains("AND \"partialReversalAmountCents\" IS NULL"));
        assertFalse(sql.getFirst().contains("SET status"));
        assertTrue(sql.getLast().contains("transaction_outbox"));
    }

    @Test
    void outdatedRevisionDoesNotWriteAnEvent() {
        PartialReversalCommand command = command(4_000L);
        Query update = mock(Query.class);
        when(entityManager.createNativeQuery(anyString())).thenReturn(update);
        when(update.setParameter(anyString(), any())).thenReturn(update);
        when(update.executeUpdate()).thenReturn(0);

        assertThrows(TransactionConflictException.class,
                () -> repository().updatePartialReversalAndCreateEvent(command));

        verify(entityManager).createNativeQuery(anyString());
        verify(entityManager, never()).find(any(), any());
        verifyNoInteractions(reversalEventPayloadMapper);
    }

    @Test
    void rejectsTotalReversalInPartialCommand() {
        assertThrows(IllegalArgumentException.class, () -> command(10_000L));
    }

    private ReversalTransactionRepositoryImpl repository() {
        return new ReversalTransactionRepositoryImpl(entityManager, objectMapper, reversalEventPayloadMapper);
    }

    private PartialReversalCommand command(long reversalAmountCents) {
        Reward reward = Reward.builder()
                .initiativeId("initiative")
                .accruedRewardCents(10_000L - reversalAmountCents)
                .counters(RewardCounters.builder().version(8L).totalRewardCents(6_000L).build())
                .build();
        return new PartialReversalCommand("transaction", "initiative", "merchant",
                SyncTrxStatus.INVOICED, 2L, 10_000L, reversalAmountCents,
                InvoiceData.builder().filename("credit-note.pdf").build(), reward,
                LocalDateTime.of(2026, 1, 1, 10, 0));
    }
}
