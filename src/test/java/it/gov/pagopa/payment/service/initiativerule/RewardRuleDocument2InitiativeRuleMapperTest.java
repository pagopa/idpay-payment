package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Backfill mapper parity against the representative initiative fixtures of
 * {@code idpay-functional-testing/be/settings.yaml}: {@code bonus_elettrodomestici} (NF, 30%,
 * no trx predicates), {@code bonus_decoder} (NF, 70%, trxCount 1..2 exclusive, product caps)
 * and {@code voucher_dinamico} (PF, 30%, dynamic voucher settings). The documents mirror the
 * shape {@code idpay-reward-calculator} writes to the shared {@code reward_rule} collection.
 */
class RewardRuleDocument2InitiativeRuleMapperTest {

    private static final String ELETTRO_ID = "68dd003ccce8c534d1da22bc";
    private static final String DECODER_ID = "69e0fa95e21efa516c7b8dec";
    private static final String VOUCHER_ID = "voucher_dinamico";
    private static final LocalDate START = LocalDate.of(2026, 5, 27);
    private static final LocalDate END = LocalDate.of(2027, 8, 31);
    private static final Date UPDATE = Date.from(START.atStartOfDay(ZoneId.of("UTC")).toInstant());

    private final RewardRuleDocument2InitiativeRuleMapper mapper = new RewardRuleDocument2InitiativeRuleMapper();

    @Test
    void mapsBonusElettrodomesticiFixture() {
        InitiativeRuleDocument document = mapper.map(rule(ELETTRO_ID, config(ELETTRO_ID)
                .append("beneficiaryBudgetCents", 20000L)
                .append("rewardRule", reward("30"))
                .append("trxRule", new Document())));

        assertEquals(ELETTRO_ID, document.getId());
        assertEquals("Fixture", document.getInitiativeName());
        assertEquals(InitiativeRuleDocument.POLICY_VERSION, document.getPolicyVersion());
        assertEquals(new BigDecimal("30"), document.getRewardPercentage());
        assertEquals("NF", document.getBeneficiaryType());
        assertEquals(START, document.getStartDate());
        assertEquals(END, document.getEndDate());
        assertEquals(20000L, document.getBeneficiaryBudgetCents());
        assertNull(document.getProductCaps());
        assertNull(document.getMaxAuthorizations());
        assertEquals(UPDATE.toInstant(), document.getSourceUpdateDate().toInstant());
    }

    @Test
    void mapsBonusDecoderFixtureWithTrxCountAndProductCaps() {
        InitiativeRuleDocument document = mapper.map(rule(DECODER_ID, config(DECODER_ID)
                .append("beneficiaryBudgetCents", 7000L)
                .append("productTypeBudgetCents", new Document("GTIN_30", 3000L).append("GTIN_70", 7000L))
                .append("rewardRule", reward("70"))
                .append("trxRule", new Document()
                        .append("rewardLimits", List.of())
                        .append("trxCount", new Document("from", 1L).append("fromIncluded", true)
                                .append("to", 2L).append("toIncluded", false)))));

        assertEquals(new BigDecimal("70"), document.getRewardPercentage());
        assertEquals("NF", document.getBeneficiaryType());
        assertEquals(1L, document.getMaxAuthorizations());
        assertEquals(Map.of("GTIN_30", 3000L, "GTIN_70", 7000L), document.getProductCaps());
        assertEquals(7000L, document.getBeneficiaryBudgetCents());
    }

    @Test
    void mapsVoucherDinamicoFixtureWithDynamicVoucherSettings() {
        InitiativeRuleDocument document = mapper.map(rule(VOUCHER_ID, config(VOUCHER_ID)
                .append("beneficiaryType", "PF")
                .append("beneficiaryBudgetCents", 4000L)
                .append("rewardRule", reward("30"))
                .append("trxRule", new Document())
                .append("dynamicVoucherEnabled", true)
                .append("authorizationExpirationMinutes", 12)
                .append("voucherDurationDays", 30)));

        assertEquals("PF", document.getBeneficiaryType());
        assertEquals(new BigDecimal("30"), document.getRewardPercentage());
        assertEquals(true, document.getDynamicVoucherEnabled());
        assertEquals(12, document.getAuthorizationExpirationMinutes());
        assertEquals(30, document.getVoucherDurationDays());
        assertNull(document.getMaxAuthorizations());
    }

    @Test
    void mapsExtendedVoucherEnabledWhenTheCalculatorPublishesIt() {
        // BV-167: the portal setting travels initiative -> reward_rule -> this projection. The
        // fixtures above predate the field (absent -> null = allowed); when the calculator
        // publishes it, the backfill must carry it through unchanged.
        InitiativeRuleDocument document = mapper.map(rule(ELETTRO_ID, config(ELETTRO_ID)
                .append("rewardRule", reward("30"))
                .append("trxRule", new Document())
                .append("extendedVoucherEnabled", false)));

        assertEquals(false, document.getExtendedVoucherEnabled());
    }

    @Test
    void coercesAnyBsonNumberRepresentation() {
        // The exact BSON number representation depends on the writer's Java types (int32 vs int64
        // vs decimal vs double) and must not be a rejection reason; the semantic contract is
        // enforced by the shared representability checks, not by the wire type.
        InitiativeRuleDocument document = mapper.map(rule(ELETTRO_ID, config(ELETTRO_ID)
                .append("beneficiaryBudgetCents", 20000)
                .append("productTypeBudgetCents", new Document("GTIN_30", 3000))
                .append("rewardRule", new Document("_class", "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO")
                        .append("rewardValueType", "PERCENTAGE")
                        .append("rewardValue", 27.5))
                .append("trxRule", new Document("trxCount", new Document("from", 1)
                        .append("fromIncluded", true).append("to", 3).append("toIncluded", true)))
                .append("voucherDurationDays", 30L)));

        assertEquals(new BigDecimal("27.5"), document.getRewardPercentage());
        assertEquals(20000L, document.getBeneficiaryBudgetCents());
        assertEquals(Map.of("GTIN_30", 3000L), document.getProductCaps());
        assertEquals(3L, document.getMaxAuthorizations());
        assertEquals(30, document.getVoucherDurationDays());
    }

    @Test
    void mapsAnObjectIdKeyedDocument() {
        ObjectId objectId = new ObjectId();
        InitiativeRuleDocument document = mapper.map(rule(config(objectId.toHexString())
                .append("rewardRule", reward("30")), null, objectId));

        assertEquals(objectId.toHexString(), document.getId());
    }

    @Test
    void ignoresUnknownSharedDocumentFields() {
        // Parity decision: the projection enforces the semantic contract, not a whitelist of field
        // names; unknown calculator/portal additions must not block the backfill.
        InitiativeRuleDocument document = mapper.map(rule(
                config(ELETTRO_ID)
                        .append("rewardRule", reward("30"))
                        .append("trxRule", new Document())
                        .append("futureCalculatorField", "whatever"),
                new Document("rule", "package x;").append("ruleVersion", "20230404").append("name", "n"),
                ELETTRO_ID));

        assertEquals(new BigDecimal("30"), document.getRewardPercentage());
    }

    @Test
    void rejectsNullDocument() {
        InitiativeRuleNotRepresentedException exception =
                assertThrows(InitiativeRuleNotRepresentedException.class, () -> mapper.map(null));

        assertTrue(exception.getMessage().contains("reward_rule document is required"));
    }

    @Test
    void rejectsDocumentsWithoutAUsableId() {
        Document missingId = new Document("updateDate", UPDATE).append("initiativeConfig", config(ELETTRO_ID));
        Document integerId = new Document("_id", 42).append("updateDate", UPDATE)
                .append("initiativeConfig", config(ELETTRO_ID));

        for (Document rule : List.of(missingId, integerId)) {
            InitiativeRuleNotRepresentedException exception =
                    assertThrows(InitiativeRuleNotRepresentedException.class, () -> mapper.map(rule));
            assertTrue(exception.getMessage().contains("must be a string or ObjectId"));
        }
    }

    @Test
    void identifiesRefundInitiativesForSilentSkip() {
        assertTrue(RewardRuleDocument2InitiativeRuleMapper.isRefund(
                rule("refund-id", config("refund-id").append("initiativeRewardType", "REFUND")
                        .append("rewardRule", reward("30")))));
        assertFalse(RewardRuleDocument2InitiativeRuleMapper.isRefund(
                rule(ELETTRO_ID, config(ELETTRO_ID).append("rewardRule", reward("30")))));
        assertFalse(RewardRuleDocument2InitiativeRuleMapper.isRefund(null));
    }

    @ParameterizedTest
    @MethodSource("rejectedRules")
    void rejectsNonRepresentableSharedDocuments(Consumer<Document> change, String expectedReason) {
        Document rule = rule(ELETTRO_ID, config(ELETTRO_ID)
                .append("rewardRule", reward("30"))
                .append("trxRule", new Document()));
        change.accept(rule);

        InitiativeRuleNotRepresentedException exception =
                assertThrows(InitiativeRuleNotRepresentedException.class, () -> mapper.map(rule));
        assertTrue(exception.getMessage().contains(expectedReason),
                "expected reason containing '%s' but got '%s'".formatted(expectedReason, exception.getMessage()));
    }

    private static Stream<Arguments> rejectedRules() {
        return Stream.of(
                Arguments.of((Consumer<Document>) rule -> rule.remove("updateDate"), "updateDate"),
                Arguments.of((Consumer<Document>) rule -> rule.remove("initiativeConfig"), "initiativeConfig"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("initiativeId", "different"),
                        "must match the stored initiative id"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("initiativeRewardType", "REFUND"),
                        "DISCOUNT"),
                Arguments.of((Consumer<Document>) rule -> config(rule).remove("initiativeRewardType"), "DISCOUNT"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("beneficiaryType", "PG"),
                        "beneficiaryType must be PF or NF"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("beneficiaryType", "other"),
                        "beneficiaryType must be PF or NF"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("beneficiaryType", ""),
                        "must be a nonblank string"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("beneficiaryType", 42),
                        "must be a nonblank string"),
                Arguments.of((Consumer<Document>) rule -> config(rule).remove("startDate"), "startDate"),
                Arguments.of((Consumer<Document>) rule -> config(rule).remove("endDate"), "endDate"),
                Arguments.of((Consumer<Document>) rule -> {
                    config(rule).put("startDate", bsonDate(END));
                    config(rule).put("endDate", bsonDate(START));
                }, "must not be after endDate"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("dailyThreshold", true),
                        "dailyThreshold must be inactive"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("yearlyThreshold", "true"),
                        "yearlyThreshold must be inactive"),
                Arguments.of((Consumer<Document>) rule -> config(rule).remove("rewardRule"), "rewardRule"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValueType", "ABSOLUTE"),
                        "flat PERCENTAGE"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValue", "30"), "must be a number"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValue", Decimal128.NaN), "finite"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValue", Decimal128.parse("100.01")),
                        "between 0 and 100"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("productTypeBudgetCents",
                        new Document("GTIN_30", -1)), "nonnegative"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule",
                        new Document("daysOfWeek", new Document())), "daysOfWeek"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule",
                        new Document("threshold", new Document())), "threshold"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule",
                        new Document("mccFilter", new Document())), "mccFilter"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule",
                        new Document("rewardLimits", List.of(new Document("frequency", "DAILY")))), "rewardLimits"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule",
                        new Document("rewardLimits", "not-a-list")), "rewardLimits must be a list"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule", new Document("trxCount",
                        new Document("from", 1L).append("fromIncluded", true).append("to", 0L)
                                .append("toIncluded", false))), "nonnegative maximum"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule", new Document("trxCount",
                        new Document("from", 1L).append("fromIncluded", true).append("toIncluded", false))),
                        "to is required"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule", new Document("trxCount",
                        new Document("from", 1L).append("fromIncluded", true).append("to", 2L))), "toIncluded"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("trxRule", new Document("trxCount",
                        new Document("from", 1L).append("to", 2L).append("toIncluded", false))), "fromIncluded"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("voucherDurationDays", "30"),
                        "voucherDurationDays"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("dynamicVoucherEnabled", "true"),
                        "dynamicVoucherEnabled"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("extendedVoucherEnabled", "false"),
                        "extendedVoucherEnabled"),
                // Wrong BSON shapes and lossy numbers must be rejected, never silently coerced.
                Arguments.of((Consumer<Document>) rule -> config(rule).put("rewardRule", "not-a-document"),
                        "must be a BSON document"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("startDate", "2026-05-27"),
                        "must be a BSON date"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("organizationId", 42),
                        "must be a string"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValue", null),
                        "rewardValue is required"),
                Arguments.of((Consumer<Document>) rule -> reward(rule).put("rewardValue", Double.POSITIVE_INFINITY),
                        "must be finite"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("beneficiaryBudgetCents", 20000.5),
                        "must be an integer value"),
                Arguments.of((Consumer<Document>) rule -> config(rule).put("voucherDurationDays", 30.5),
                        "must be an integer value"));
    }

    private static Document rule(String initiativeId, Document config) {
        return rule(config, null, initiativeId);
    }

    private static Document rule(Document config, Document topLevelOverrides, Object id) {
        Document rule = new Document("_id", id)
                .append("updateDate", UPDATE);
        if (topLevelOverrides != null) {
            topLevelOverrides.forEach(rule::append);
        }
        rule.append("initiativeConfig", config);
        return rule;
    }

    private static Document config(Document rule) {
        return rule.get("initiativeConfig", Document.class);
    }

    private static Document config(String initiativeId) {
        return new Document("initiativeId", initiativeId)
                .append("initiativeName", "Fixture")
                .append("initiativeRewardType", "DISCOUNT")
                .append("beneficiaryType", "NF")
                .append("startDate", bsonDate(START))
                .append("endDate", bsonDate(END))
                .append("dailyThreshold", false)
                .append("weeklyThreshold", false)
                .append("monthlyThreshold", false)
                .append("yearlyThreshold", false);
    }

    private static Document reward(String value) {
        return new Document("_class", "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO")
                .append("rewardValueType", "PERCENTAGE")
                .append("rewardValue", Decimal128.parse(value));
    }

    private static Document reward(Document rule) {
        return config(rule).get("rewardRule", Document.class);
    }

    private static Date bsonDate(LocalDate date) {
        return Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
    }
}
