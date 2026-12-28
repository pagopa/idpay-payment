package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.mongo.MongoTest;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoOperations;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MongoTest
@Import(RewardRuleDocumentReader.class)
class RewardRuleDocumentReaderTest {

    @Autowired
    private RewardRuleDocumentReader reader;
    @Autowired
    private MongoOperations mongo;

    @AfterEach
    void removeFixture() {
        mongo.getCollection("reward_rule").drop();
    }

    @Test
    void findAllReturnsTheRawRuleDocumentsOfTheSharedCollection() {
        // The reader queries the shared collection by name: no typed model, raw BSON out.
        mongo.getCollection("reward_rule").insertMany(List.of(
                new Document("_id", "68dd003ccce8c534d1da22bc").append("updateDate", new Date()),
                new Document("_id", new ObjectId()).append("updateDate", new Date())));

        List<Document> rules = reader.findAll();

        assertEquals(2, rules.size());
        assertTrue(rules.stream().allMatch(rule -> RewardRuleDocumentReader.initiativeIdOf(rule) != null));
    }

    @Test
    void initiativeIdOfExtractsStringsAndObjectIdsAndRejectsTheRest() {
        ObjectId objectId = new ObjectId();

        assertEquals("68dd003ccce8c534d1da22bc",
                RewardRuleDocumentReader.initiativeIdOf(new Document("_id", "68dd003ccce8c534d1da22bc")));
        assertEquals(objectId.toHexString(),
                RewardRuleDocumentReader.initiativeIdOf(new Document("_id", objectId)));
        assertNull(RewardRuleDocumentReader.initiativeIdOf(null));
        assertNull(RewardRuleDocumentReader.initiativeIdOf(new Document("_id", 42)));
        assertNull(RewardRuleDocumentReader.initiativeIdOf(new Document("updateDate", new Date())));
    }
}