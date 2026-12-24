package it.gov.pagopa.payment.service.barcodepolicy;

import it.gov.pagopa.payment.model.RewardRule;
import lombok.RequiredArgsConstructor;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Read-only access to the shared {@code reward_rule} collection (written by
 * {@code idpay-reward-calculator}) as raw BSON documents. Used only by the pre-cutover backfill
 * and the reconciliation guard; the steady-state barcode read path never touches this collection.
 */
@Component
@RequiredArgsConstructor
public class RewardRuleDocumentReader {

    private final MongoOperations mongoOperations;

    /** All shared rule documents, as raw BSON. The collection holds one document per initiative. */
    public List<Document> findAll() {
        return mongoOperations.query(RewardRule.class).as(Document.class).all();
    }

    /** The initiative id of a raw rule document, or {@code null} when the id is not a string/ObjectId. */
    public static String initiativeIdOf(Document rule) {
        if (rule == null) {
            return null;
        }
        return switch (rule.get("_id")) {
            case String id -> id;
            case ObjectId objectId -> objectId.toHexString();
            default -> null;
        };
    }
}
