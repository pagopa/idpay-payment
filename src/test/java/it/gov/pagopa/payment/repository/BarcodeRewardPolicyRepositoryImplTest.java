package it.gov.pagopa.payment.repository;

import it.gov.pagopa.common.mongo.MongoTest;
import it.gov.pagopa.payment.configuration.AppConfigurationProperties;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.model.RewardRule;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static org.junit.jupiter.api.Assertions.*;

@MongoTest
@Import(BarcodeRewardPolicyRepositoryImpl.class)
class BarcodeRewardPolicyRepositoryImplTest {

    private static final ObjectId ID = new ObjectId();
    private static final String INITIATIVE_ID = ID.toHexString();
    private static final Instant UPDATE_DATE = Instant.parse("2026-04-10T01:02:03Z");
    private static final LocalDate START_DATE = LocalDate.of(2026, 4, 1);
    private static final LocalDate END_DATE = LocalDate.of(2026, 4, 30);

    @Autowired
    private MongoOperations mongo;
    @Autowired
    private BarcodeRewardPolicyRepository policies;
    @Autowired
    private RewardRuleRepository legacyRules;

    @MockitoBean
    private AppConfigurationProperties.ExtendedTransactions extendedTransactions;

    @AfterEach
    void removeFixture() {
        mongo.getCollection(mongo.getCollectionName(RewardRule.class)).deleteOne(new Document("_id", ID));
    }

    @Test
    void readsPublishedBsonAlongsideLegacyRepositoryAndIdentifiesSnapshotByUpdateDate() {
        Document rule = published();
        config(rule).append("organizationId", "organization")
                .append("productTypeBudgetCents", new Document("type-a", 3000L).append("type-b", 7000L))
                .append("trxRule", new Document("trxCount", new Document("from", 2L).append("fromIncluded", true)
                        .append("to", 5L).append("toIncluded", false)).append("rewardLimits", List.of()));
        store(rule);

        assertEquals(new BarcodeRewardPolicy(new SnapshotId(INITIATIVE_ID, UPDATE_DATE), NF, START_DATE, END_DATE,
                new BigDecimal("30.1250"), Map.of("type-a", 3000L, "type-b", 7000L),
                4L, "organization"), policies.getPublishedPolicy(INITIATIVE_ID));
        var initiative = legacyRules.findById(INITIATIVE_ID).orElseThrow().getInitiativeConfig();
        assertEquals("Fixture", initiative.getInitiativeName());
        assertEquals(NF, initiative.getBeneficiaryType());
        assertEquals(START_DATE, initiative.getStartDate());
        assertEquals(END_DATE, initiative.getEndDate());
        assertEquals("Fixture", legacyRules.findPublishedRule(INITIATIVE_ID, UPDATE_DATE)
                .orElseThrow().getInitiativeConfig().getInitiativeName());

        Instant nextUpdate = UPDATE_DATE.plusSeconds(1);
        mongo.getCollection(mongo.getCollectionName(RewardRule.class)).updateOne(new Document("_id", ID),
                new Document("$set", new Document("updateDate", Date.from(nextUpdate))));
        assertEquals(new SnapshotId(INITIATIVE_ID, nextUpdate), policies.getPublishedPolicy(INITIATIVE_ID).snapshotId());
        assertTrue(legacyRules.findPublishedRule(INITIATIVE_ID, UPDATE_DATE).isEmpty());
    }

    @Test
    void readsUncappedIndividualPolicyAndFailsClearlyWhenNoDocumentExists() {
        assertTrue(assertThrows(IllegalStateException.class, () -> policies.getPublishedPolicy(INITIATIVE_ID))
                .getMessage().contains("missing"));
        Document rule = published();
        config(rule).put("beneficiaryType", "PF");
        store(rule);
        BarcodeRewardPolicy policy = policies.getPublishedPolicy(INITIATIVE_ID);
        assertEquals(PF, policy.beneficiaryType());
        assertNull(policy.productCapsCents());
        assertNull(policy.maxAuthorizations());
    }

    @Test
    void rejectsMissingOrBlankInitiativeIdBeforeReadingMongo() {
        assertThrows(IllegalArgumentException.class, () -> policies.getPublishedPolicy(null));
        assertThrows(IllegalArgumentException.class, () -> policies.getPublishedPolicy(" "));
    }

    @Test
    void treatsTrxRuleWithoutCountAsHavingNoAuthorizationLimit() {
        Document rule = published();
        config(rule).put("trxRule", new Document("rewardLimits", List.of()));
        store(rule);

        assertNull(policies.getPublishedPolicy(INITIATIVE_ID).maxAuthorizations());
    }

    @ParameterizedTest
    @MethodSource("unsupportedPolicyShapes")
    void rejectsUnsupportedDocumentsInsteadOfFallingBack(Consumer<Document> change) {
        Document rule = published();
        change.accept(rule);
        store(rule);
        assertTrue(assertThrows(IllegalStateException.class, () -> policies.getPublishedPolicy(INITIATIVE_ID))
                .getMessage().startsWith("Unsupported published barcode reward policy:"));
    }

    private static Stream<Consumer<Document>> unsupportedPolicyShapes() {
        return Stream.of(
                rule -> rule.remove("updateDate"),
                rule -> config(rule).put("initiativeId", "different-initiative"),
                rule -> config(rule).put("initiativeRewardType", "CASHBACK"),
                rule -> config(rule).remove("startDate"),
                rule -> config(rule).remove("endDate"),
                rule -> config(rule).put("startDate", true),
                rule -> {
                    config(rule).put("startDate", bsonDate(END_DATE));
                    config(rule).put("endDate", bsonDate(START_DATE));
                },
                rule -> config(rule).remove("rewardRule"),
                rule -> reward(rule).put("rewardValueType", "ABSOLUTE"),
                rule -> reward(rule).put("_class", "it.gov.pagopa.reward.dto.rule.reward.RewardGroupsDTO"),
                rule -> reward(rule).put("rewardValue", "30"),
                rule -> reward(rule).put("rewardValue", Decimal128.NaN),
                rule -> reward(rule).put("rewardValue", Decimal128.NEGATIVE_ZERO),
                rule -> reward(rule).put("rewardValue", Decimal128.parse("100.01")),
                rule -> config(rule).put("beneficiaryType", "other"),
                rule -> config(rule).put("productTypeBudgetCents", new Document("type-a", -1L)),
                rule -> config(rule).put("weeklyThreshold", true),
                rule -> config(rule).put("futurePredicate", true),
                rule -> config(rule).put("trxRule", new Document("newPredicate", new Document())),
                rule -> config(rule).put("trxRule", new Document("mccFilter", new Document())),
                rule -> config(rule).put("trxRule", new Document("threshold", new Document())),
                rule -> config(rule).put("trxRule", new Document("daysOfWeek", new Document())),
                rule -> config(rule).put("trxRule", new Document("rewardLimits", List.of(new Document("frequency", "WEEKLY")))),
                rule -> config(rule).put("trxRule", new Document("rewardLimits", "not-a-list")),
                rule -> config(rule).put("trxRule", new Document("trxCount",
                        new Document("from", 2L).append("fromIncluded", true).append("to", 0L).append("toIncluded", false))));
    }

    private void store(Document rule) {
        mongo.getCollection(mongo.getCollectionName(RewardRule.class)).insertOne(rule);
    }

    private static Document published() {
        return new Document("_id", ID)
                .append("ruleVersion", "20230404")
                .append("updateDate", Date.from(UPDATE_DATE))
                .append("initiativeConfig", new Document("initiativeId", INITIATIVE_ID)
                        .append("initiativeName", "Fixture")
                        .append("initiativeRewardType", "DISCOUNT")
                        .append("beneficiaryType", "NF")
                        .append("startDate", bsonDate(START_DATE))
                        .append("endDate", bsonDate(END_DATE))
                        .append("weeklyThreshold", false)
                        .append("extendedVoucherEnabled", false)
                        .append("logoURL", "https://example.test/logo.png")
                        .append("pdfLogoURL", "https://example.test/logo.png")
                        .append("rewardRule", new Document("_class", "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO")
                                .append("rewardValueType", "PERCENTAGE")
                                .append("rewardValue", Decimal128.parse("30.1250"))));
    }

    private static Date bsonDate(LocalDate date) {
        return Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
    }

    private static Document config(Document rule) {
        return rule.get("initiativeConfig", Document.class);
    }

    private static Document reward(Document rule) {
        return config(rule).get("rewardRule", Document.class);
    }
}
