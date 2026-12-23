package it.gov.pagopa.payment.connector.event.trx;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.ReversalDestination;
import it.gov.pagopa.payment.enums.TransactionEventType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class ReversalEventPayloadMapper {

    private final ObjectMapper objectMapper;
    private final RewardTransactionMapper rewardTransactionMapper;

    ReversalEventPayloadMapper(ObjectMapper objectMapper, RewardTransactionMapper rewardTransactionMapper) {
        this.objectMapper = objectMapper;
        this.rewardTransactionMapper = rewardTransactionMapper;
    }

    public ObjectNode buildPartialReversalPayload(
            Transaction updatedTransaction,
            long reversalAmountCents,
            ReversalDestination reversalDestination) {
        return buildReversalPayload(updatedTransaction, reversalAmountCents, reversalDestination,
                TransactionEventType.TRANSACTION_PARTIAL_REVERSAL);
    }

    public ObjectNode buildTotalReversalPayload(
            Transaction updatedTransaction,
            long reversalAmountCents,
            ReversalDestination reversalDestination) {
        return buildReversalPayload(updatedTransaction, reversalAmountCents, reversalDestination,
                TransactionEventType.TRANSACTION_REFUNDED);
    }

    private ObjectNode buildReversalPayload(
            Transaction updatedTransaction,
            long reversalAmountCents,
            ReversalDestination reversalDestination,
            TransactionEventType eventType) {
        ObjectNode payload = objectMapper.valueToTree(
                rewardTransactionMapper.transactionToRewardTransaction(updatedTransaction));
        payload.put("eventType", eventType.name());
        payload.put("reversalAmountCents", reversalAmountCents);
        payload.put("reversalDestination", reversalDestination.name());
        return payload;
    }
}
