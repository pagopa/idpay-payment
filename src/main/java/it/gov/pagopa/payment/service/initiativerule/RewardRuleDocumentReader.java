package it.gov.pagopa.payment.service.initiativerule;

import lombok.RequiredArgsConstructor;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only access to the shared {@code reward_rule} collection (written by
 * {@code idpay-reward-calculator}) as raw BSON documents, queried by collection name —
 * Payment keeps no typed model of the shared document. Transition tool: used only by the
 * one-shot backfill, to be removed together with {@code reward_rule}; the steady-state
 * barcode read path never touches this collection.
 */
@Component
@RequiredArgsConstructor
public class RewardRuleDocumentReader {

    private static final String REWARD_RULE_COLLECTION = "reward_rule";

    private final MongoOperations mongoOperations;

    /** All shared rule documents, as raw BSON. The collection holds one document per initiative. */
    public List<Document> findAll() {
        return mongoOperations.execute(REWARD_RULE_COLLECTION,
                collection -> collection.find().into(new ArrayList<>()));
    }

    /** The initiative id of a raw rule document, or {@code null} when the id is not a string/ObjectId. */
    public static String initiativeIdOf(Document rule) {
        if (rule == null) {
            return null;
        }
        return switch (rule.get("_id")) {
            case String id -> id;
            case ObjectId objectId -> objectId.toHexString();
            case null -> null;
            default -> null;
        };
    }
}
