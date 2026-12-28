package it.gov.pagopa.payment.repository;

import it.gov.pagopa.common.mongo.MongoTest;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleRepository;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoOperations;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.NF;
import static it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType.PF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Read path of the barcode reward policy: a plain typed read of {@code payment_initiative_rule}. The error
 * semantics must stay identical to the previous reward_rule-based reader (missing -&gt; "missing", unusable -&gt;
 * "Unsupported ...", both {@link IllegalStateException} mapped by callers to
 * {@code 503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE}) and the snapshot identity keeps
 * {@code (initiativeId, updateDate)} from {@code sourceUpdateDate}.
 */
@MongoTest
@Import({BarcodeRewardPolicyRepositoryImpl.class, InitiativeRuleRepository.class})
class BarcodeRewardPolicyRepositoryImplTest {

    private static final String INITIATIVE_ID = "661626073785876cb5aa7601";
    private static final Instant UPDATE_DATE = Instant.parse("2026-04-10T01:02:03Z");
    private static final LocalDate START_DATE = LocalDate.of(2026, 4, 1);
    private static final LocalDate END_DATE = LocalDate.of(2026, 4, 30);

    @Autowired
    private MongoOperations mongo;
    @Autowired
    private BarcodeRewardPolicyRepository policies;

    @AfterEach
    void removeFixture() {
        mongo.getCollection(mongo.getCollectionName(InitiativeRuleDocument.class)).drop();
    }

    @Test
    void readsTheProjectedPolicyAndIdentifiesTheSnapshotBySourceUpdateDate() {
        store(policy().build());

        BarcodeRewardPolicy policy = policies.getPublishedPolicy(INITIATIVE_ID);

        assertEquals(new BarcodeRewardPolicy(new SnapshotId(INITIATIVE_ID, UPDATE_DATE), NF, START_DATE, END_DATE,
                new BigDecimal("30.1250"), Map.of("type-a", 3000L, "type-b", 7000L), 4L, "organization"), policy);
    }

    @Test
    void readsUncappedIndividualPolicyAndFailsClearlyWhenNoDocumentExists() {
        assertTrue(assertThrows(IllegalStateException.class, () -> policies.getPublishedPolicy(INITIATIVE_ID))
                .getMessage().contains("missing"));

        store(policy().beneficiaryType("PF").productCaps(null).maxAuthorizations(null).build());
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
    void failsClearlyWhenAStoredFieldCannotBeConverted() {
        // The typed read converts the stored document inside the store read, before toPolicy():
        // an unconvertible stored field surfaces as a ConversionFailedException from findById -
        // it must be mapped to the unsupported-policy error (503 to callers), never leak raw.
        // The raw fixture uses a non-ObjectId-shaped id so the typed read finds it (a raw
        // ObjectId-shaped _id does not match the typed read's id conversion).
        String badDocumentId = "unconvertible-document-id";
        mongo.getCollection(mongo.getCollectionName(InitiativeRuleDocument.class))
                .insertOne(new Document("_id", badDocumentId)
                        .append("policyVersion", InitiativeRuleDocument.POLICY_VERSION)
                        .append("startDate", "not-a-date"));

        assertTrue(assertThrows(IllegalStateException.class, () -> policies.getPublishedPolicy(badDocumentId))
                .getMessage().startsWith("Unsupported published barcode reward policy:"));
    }

    @ParameterizedTest
    @MethodSource("unusableDocuments")
    void rejectsUnusableDocumentsInsteadOfFallingBack(
            Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder> change) {
        var builder = policy();
        change.accept(builder);
        store(builder.build());

        assertTrue(assertThrows(IllegalStateException.class, () -> policies.getPublishedPolicy(INITIATIVE_ID))
                .getMessage().startsWith("Unsupported published barcode reward policy:"));
    }

    private static Stream<Arguments> unusableDocuments() {
        return Stream.of(
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.policyVersion(2)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.beneficiaryType("other")),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.beneficiaryType(null)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.startDate(null)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.endDate(null)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.startDate(END_DATE.plusDays(1))),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.rewardPercentage(new BigDecimal("100.01"))),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.rewardPercentage(new BigDecimal("-1"))),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.rewardPercentage(null)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.maxAuthorizations(-1L)),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.productCaps(Map.of("type-a", -1L))),
                Arguments.of((Consumer<InitiativeRuleDocument.InitiativeRuleDocumentBuilder>) builder -> builder.sourceUpdateDate(null)));
    }

    private void store(InitiativeRuleDocument document) {
        mongo.insert(document);
    }

    private static InitiativeRuleDocument.InitiativeRuleDocumentBuilder policy() {
        return InitiativeRuleDocument.builder()
                .id(INITIATIVE_ID)
                .policyVersion(InitiativeRuleDocument.POLICY_VERSION)
                .rewardPercentage(new BigDecimal("30.1250"))
                .beneficiaryType("NF")
                .startDate(START_DATE)
                .endDate(END_DATE)
                .maxAuthorizations(4L)
                .productCaps(Map.of("type-a", 3000L, "type-b", 7000L))
                .organizationId("organization")
                .sourceUpdateDate(UPDATE_DATE.atOffset(ZoneOffset.UTC));
    }
}
