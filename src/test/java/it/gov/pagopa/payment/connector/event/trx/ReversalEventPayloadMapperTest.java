package it.gov.pagopa.payment.connector.event.trx;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.enums.TransactionEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReversalEventPayloadMapperTest {

    @ParameterizedTest
    @EnumSource(ReversalDestination.class)
    void buildsTotalReversalPayloadWithExplicitDestination(ReversalDestination destination) {
        Transaction transaction = Transaction.builder()
                .id("transaction-id")
                .initiativeId("initiative-id")
                .initiatives(List.of("initiative-id"))
                .status(SyncTrxStatus.REFUNDED)
                .rewardCents(0L)
                .transactionRevision(4L)
                .build();
        ReversalEventPayloadMapper mapper = new ReversalEventPayloadMapper(
                new ObjectMapper(), new RewardTransactionMapper());

        ObjectNode payload = mapper.buildTotalReversalPayload(transaction, 6_000L, destination);

        assertEquals(SyncTrxStatus.REFUNDED.name(), payload.get("status").asText());
        assertEquals(0L, payload.get("rewardCents").asLong());
        assertEquals(6_000L, payload.get("reversalAmountCents").asLong());
        assertEquals(TransactionEventType.TRANSACTION_REFUNDED.name(), payload.get("eventType").asText());
        assertEquals(destination.name(), payload.get("reversalDestination").asText());
    }

    @Test
    void buildsPayloadPreservingTransactionStatusAndNetReward() {
        Transaction transaction = Transaction.builder()
                .id("transaction-id")
                .initiativeId("initiative-id")
                .initiatives(List.of("initiative-id"))
                .userId("user-id")
                .status(SyncTrxStatus.INVOICED)
                .rewardCents(6_000L)
                .partialReversalAmountCents(4_000L)
                .transactionRevision(3L)
                .build();
        ReversalEventPayloadMapper mapper = new ReversalEventPayloadMapper(
                new ObjectMapper(), new RewardTransactionMapper());

        ObjectNode payload = mapper.buildPartialReversalPayload(
                transaction, 4_000L, ReversalDestination.CITIZEN);

        assertEquals("transaction-id", payload.get("id").asText());
        assertEquals(SyncTrxStatus.INVOICED.name(), payload.get("status").asText());
        assertEquals(6_000L, payload.get("rewardCents").asLong());
        assertEquals(4_000L, payload.get("reversalAmountCents").asLong());
        assertEquals(4_000L, payload.get("partialReversalAmountCents").asLong());
        assertEquals(3L, payload.get("transactionRevision").asLong());
        assertEquals(TransactionEventType.TRANSACTION_PARTIAL_REVERSAL.name(),
                payload.get("eventType").asText());
        assertEquals(ReversalDestination.CITIZEN.name(),
                payload.get("reversalDestination").asText());
    }
}
