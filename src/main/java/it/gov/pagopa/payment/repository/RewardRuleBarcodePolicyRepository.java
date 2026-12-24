package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.model.BarcodeRewardPolicy;
import it.gov.pagopa.payment.model.BarcodeRewardPolicy.SnapshotId;
import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.core.convert.ConversionException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.convert.MongoConverter;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pre-cutover read path: whitelist-decodes the shared {@code reward_rule} document written by
 * {@code idpay-reward-calculator}. Kept only as the rollback source for the
 * {@code app.barcode-policy.read-source} flag until the {@code payment_barcode_policy} cutover is
 * complete; it must not gain new behavior and is scheduled for removal after the cutover.
 *
 * <p>Do not copy this defensive decoding into new code: the shared document is a Drools-oriented
 * model and any calculator schema change would fail barcode authorization with
 * {@code 503 PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE} on the money path.</p>
 */
@Deprecated
public class RewardRuleBarcodePolicyRepository implements BarcodeRewardPolicyRepository {

    private static final String REWARD_VALUE_CLASS = "it.gov.pagopa.reward.dto.rule.reward.RewardValueDTO";
    private static final String INITIATIVE_CONFIG = "initiativeConfig";
    private static final String REWARD_RULE = "rewardRule";
    private static final String TRX_RULE = "trxRule";
    private static final String TRX_COUNT = "trxCount";
    private static final String REWARD_LIMITS = "rewardLimits";
    private static final Set<String> CONFIG_FIELDS = Set.of(
            "initiativeId", "initiativeName", "organizationId", "beneficiaryBudgetCents", "productTypeBudgetCents",
            "startDate", "endDate", "dailyThreshold", "weeklyThreshold", "monthlyThreshold", "yearlyThreshold",
            REWARD_RULE, TRX_RULE, "initiativeRewardType", "beneficiaryType", "voucherDurationDays",
            "dynamicVoucherEnabled", "authorizationExpirationMinutes", "pdfVoucherTemplate", "logoURL", "pdfLogoURL");
    private static final Set<String> TRX_FIELDS = Set.of(TRX_COUNT, "daysOfWeek", "threshold", "mccFilter", REWARD_LIMITS);

    private final MongoOperations mongoOperations;
    private final MongoConverter mongoConverter;

    public RewardRuleBarcodePolicyRepository(MongoOperations mongoOperations, MongoConverter mongoConverter) {
        this.mongoOperations = mongoOperations;
        this.mongoConverter = mongoConverter;
    }

    @Override
    public BarcodeRewardPolicy getPublishedPolicy(String initiativeId) {
        if (initiativeId == null || initiativeId.isBlank()) {
            throw new IllegalArgumentException("initiativeId is required");
        }
        Query query = Query.query(Criteria.where("_id").is(initiativeId));
        query.fields().include(INITIATIVE_CONFIG, "updateDate");
        Document publishedRule = mongoOperations.query(RewardRule.class).as(Document.class).matching(query).oneValue();
        if (publishedRule == null) {
            throw new IllegalStateException("Published barcode reward policy is missing");
        }
        try {
            return decode(initiativeId, publishedRule);
        } catch (IllegalArgumentException | ConversionException | MappingException e) {
            throw new IllegalStateException("Unsupported published barcode reward policy: " + e.getMessage(), e);
        }
    }

    private BarcodeRewardPolicy decode(String initiativeId, Document publishedRule) {
        Instant updateDate = mongoConverter.getConversionService()
                .convert(required(publishedRule, "updateDate", Object.class), OffsetDateTime.class).toInstant();
        Document config = required(publishedRule, INITIATIVE_CONFIG, Document.class);
        requireOnly(config, CONFIG_FIELDS, INITIATIVE_CONFIG);
        if (!initiativeId.equals(config.get("initiativeId")) || !"DISCOUNT".equals(config.get("initiativeRewardType"))) {
            throw new IllegalArgumentException("initiativeConfig must match the requested DISCOUNT initiative");
        }
        InitiativeConfig initiativeConfig = mongoConverter.read(InitiativeConfig.class, config);
        if (initiativeConfig.getStartDate() == null || initiativeConfig.getEndDate() == null) {
            throw new IllegalArgumentException("initiativeConfig must define startDate and endDate");
        }
        if (initiativeConfig.getStartDate().isAfter(initiativeConfig.getEndDate())) {
            throw new IllegalArgumentException("initiativeConfig startDate must not be after endDate");
        }
        for (String flag : List.of("dailyThreshold", "weeklyThreshold", "monthlyThreshold", "yearlyThreshold")) {
            if (config.containsKey(flag) && !Boolean.FALSE.equals(config.get(flag))) {
                throw new IllegalArgumentException(flag + " must be inactive");
            }
        }
        BeneficiaryType beneficiaryType = switch (required(config, "beneficiaryType", String.class)) {
            case "PF" -> BeneficiaryType.PF;
            case "NF" -> BeneficiaryType.NF;
            default -> throw new IllegalArgumentException("beneficiaryType must be PF or NF");
        };

        Document reward = required(config, REWARD_RULE, Document.class);
        requireOnly(reward, Set.of("_class", "rewardValueType", "rewardValue"), REWARD_RULE);
        if (!REWARD_VALUE_CLASS.equals(reward.get("_class")) || !"PERCENTAGE".equals(reward.get("rewardValueType"))) {
            throw new IllegalArgumentException("rewardRule must be a flat PERCENTAGE RewardValueDTO");
        }
        Decimal128 percentage = required(reward, "rewardValue", Decimal128.class);
        if (!percentage.isFinite()) {
            throw new IllegalArgumentException("rewardValue must be finite");
        }
        BigDecimal value;
        try {
            value = percentage.bigDecimalValue();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("rewardValue must be representable as a decimal", e);
        }
        Document productCaps = optional(config, "productTypeBudgetCents", Document.class);
        return new BarcodeRewardPolicy(new SnapshotId(initiativeId, updateDate), beneficiaryType,
                initiativeConfig.getStartDate(), initiativeConfig.getEndDate(), value,
                productCaps == null ? null : decodeProductCaps(productCaps), maxAuthorizations(config),
                optional(config, "organizationId", String.class));
    }

    private static Map<String, Long> decodeProductCaps(Document productCaps) {
        Map<String, Long> caps = new HashMap<>();
        productCaps.keySet().forEach(key -> caps.put(key, required(productCaps, key, Long.class)));
        return caps;
    }

    private static Long maxAuthorizations(Document config) {
        Document trxRule = optional(config, TRX_RULE, Document.class);
        if (trxRule == null) {
            return null;
        }
        requireOnly(trxRule, TRX_FIELDS, TRX_RULE);
        for (String field : List.of("daysOfWeek", "threshold", "mccFilter", REWARD_LIMITS)) {
            Object value = trxRule.get(field);
            if (value != null && !(REWARD_LIMITS.equals(field) && value instanceof List<?> limits && limits.isEmpty())) {
                throw new IllegalArgumentException("Unsupported trxRule predicate: " + field);
            }
        }
        Document count = optional(trxRule, TRX_COUNT, Document.class);
        if (count == null) {
            return null;
        }
        requireOnly(count, Set.of("from", "fromIncluded", "to", "toIncluded"), TRX_COUNT);
        optional(count, "from", Long.class);
        required(count, "fromIncluded", Boolean.class);
        long to = required(count, "to", Long.class);
        boolean toIncluded = required(count, "toIncluded", Boolean.class);
        if (to < (toIncluded ? 0 : 1)) {
            throw new IllegalArgumentException("Barcode trxCount must define a nonnegative maximum");
        }
        return toIncluded ? to : to - 1;
    }

    private static void requireOnly(Document document, Set<String> fields, String name) {
        if (!fields.containsAll(document.keySet())) {
            throw new IllegalArgumentException(name + " contains unsupported fields");
        }
    }

    private static <T> T optional(Document document, String field, Class<T> type) {
        return document.get(field) == null ? null : required(document, field, type);
    }

    private static <T> T required(Document document, String field, Class<T> type) {
        Object value = document.get(field);
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException(field + " must be a BSON value of type " + type.getSimpleName());
        }
        return type.cast(value);
    }
}
