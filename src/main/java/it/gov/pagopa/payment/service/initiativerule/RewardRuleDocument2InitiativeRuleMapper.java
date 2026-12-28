package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps a shared {@code reward_rule} document (written by {@code idpay-reward-calculator}) to a
 * {@link InitiativeRuleDocument} for the backfill.
 *
 * <p>This is the only place in the new pipeline that reads the shared document shape, and it is
 * deliberately kept outside the steady-state read path: it enforces the same representable
 * contract as {@link RuleUpdate2InitiativeRuleMapper} (semantic checks, no whitelist of allowed
 * field names, no reference to the calculator's DTO class names). Unknown extra fields in the
 * shared document are ignored, exactly as the live projection ignores unknown portal fields.</p>
 *
 * <p>Numeric fields are coerced from any BSON number representation (int32, int64, decimal,
 * double): the exact representation depends on the writer's Java types and must not be a
 * rejection reason. Dates stay strict ({@link Date}): Spring Data writes the calculator's
 * {@code LocalDateTime}/{@code LocalDate} fields as BSON datetimes, verified against the
 * documents it produces.</p>
 */
@Component
public class RewardRuleDocument2InitiativeRuleMapper {

    private static final List<String> THRESHOLD_FLAGS =
            List.of("dailyThreshold", "weeklyThreshold", "monthlyThreshold", "yearlyThreshold");

    public InitiativeRuleDocument map(Document rule) {
        if (rule == null) {
            throw new InitiativeRuleNotRepresentedException("reward_rule document is required");
        }
        String initiativeId = requireInitiativeId(rule.get("_id"));
        Document config = requiredDocument(rule, "initiativeConfig");
        Object rewardType = config.get("initiativeRewardType");
        if (!RuleUpdate2InitiativeRuleMapper.REWARD_TYPE_DISCOUNT.equals(rewardType)) {
            throw new InitiativeRuleNotRepresentedException("initiativeRewardType must be DISCOUNT");
        }
        Object configInitiativeId = config.get("initiativeId");
        if (!initiativeId.equals(configInitiativeId)) {
            throw new InitiativeRuleNotRepresentedException("initiativeConfig must match the stored initiative id");
        }
        for (String flag : THRESHOLD_FLAGS) {
            if (config.containsKey(flag) && !Boolean.FALSE.equals(config.get(flag))) {
                throw new InitiativeRuleNotRepresentedException(flag + " must be inactive");
            }
        }
        String beneficiaryType = requireString(config, "beneficiaryType");
        if (!InitiativeRuleDocument.BENEFICIARY_TYPE_PF.equals(beneficiaryType)
                && !InitiativeRuleDocument.BENEFICIARY_TYPE_NF.equals(beneficiaryType)) {
            throw new InitiativeRuleNotRepresentedException("beneficiaryType must be PF or NF");
        }
        LocalDate startDate = requireDate(config, "startDate").toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        LocalDate endDate = requireDate(config, "endDate").toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        if (startDate.isAfter(endDate)) {
            throw new InitiativeRuleNotRepresentedException("startDate must not be after endDate");
        }
        BigDecimal percentage = mapPercentage(requiredDocument(config, "rewardRule"));
        return InitiativeRuleDocument.builder()
                .id(initiativeId)
                .initiativeName(optionalString(config, "initiativeName"))
                .policyVersion(InitiativeRuleDocument.POLICY_VERSION)
                .rewardPercentage(percentage)
                .beneficiaryType(beneficiaryType)
                .startDate(startDate)
                .endDate(endDate)
                .maxAuthorizations(mapMaxAuthorizations(config.get("trxRule")))
                .beneficiaryBudgetCents(optionalLong(config, "beneficiaryBudgetCents"))
                .productCaps(mapProductCaps(config.get("productTypeBudgetCents")))
                .voucherDurationDays(optionalInteger(config, "voucherDurationDays"))
                .dynamicVoucherEnabled(optionalBoolean(config, "dynamicVoucherEnabled"))
                .extendedVoucherEnabled(optionalBoolean(config, "extendedVoucherEnabled"))
                .authorizationExpirationMinutes(optionalInteger(config, "authorizationExpirationMinutes"))
                .pdfVoucherTemplate(optionalString(config, "pdfVoucherTemplate"))
                .pdfLogoURL(optionalString(config, "pdfLogoURL"))
                .organizationId(optionalString(config, "organizationId"))
                .sourceUpdateDate(requireDate(rule, "updateDate").toInstant().atOffset(ZoneOffset.UTC))
                .build();
    }

    /** {@code true} when the document is a REFUND initiative, which the initiative rule store never projects. */
    public static boolean isRefund(Document rule) {
        Object config = rule == null ? null : rule.get("initiativeConfig");
        return config instanceof Document document
                && "REFUND".equals(document.get("initiativeRewardType"));
    }

    private static String requireInitiativeId(Object rawId) {
        String initiativeId = switch (rawId) {
            case String id -> id;
            case ObjectId objectId -> objectId.toHexString();
            default -> null;
        };
        if (initiativeId == null || initiativeId.isBlank()) {
            throw new InitiativeRuleNotRepresentedException("reward_rule _id must be a string or ObjectId");
        }
        return initiativeId;
    }

    private static BigDecimal mapPercentage(Document rewardRule) {
        if (!RuleUpdate2InitiativeRuleMapper.REWARD_VALUE_TYPE_PERCENTAGE.equals(rewardRule.get("rewardValueType"))) {
            throw new InitiativeRuleNotRepresentedException("rewardRule must be a flat PERCENTAGE reward");
        }
        BigDecimal value = toBigDecimal(rewardRule.get("rewardValue"), "rewardValue");
        RuleUpdate2InitiativeRuleMapper.requirePercentageRange(value);
        return value;
    }

    private static Long mapMaxAuthorizations(Object rawTrxRule) {
        if (rawTrxRule == null) {
            return null;
        }
        Document trxRule = asDocument(rawTrxRule, "trxRule");
        for (String predicate : List.of("daysOfWeek", "threshold", "mccFilter")) {
            if (trxRule.get(predicate) != null) {
                throw new InitiativeRuleNotRepresentedException("Unsupported trxRule predicate: " + predicate);
            }
        }
        Object rawLimits = trxRule.get("rewardLimits");
        if (rawLimits != null) {
            if (!(rawLimits instanceof List<?> limits)) {
                throw new InitiativeRuleNotRepresentedException("rewardLimits must be a list");
            }
            if (!limits.isEmpty()) {
                throw new InitiativeRuleNotRepresentedException("Unsupported trxRule predicate: rewardLimits");
            }
        }
        Object rawCount = trxRule.get("trxCount");
        if (rawCount == null) {
            return null;
        }
        Document count = asDocument(rawCount, "trxCount");
        optionalLong(count, "from");
        requiredBoolean(count, "fromIncluded");
        Long to = toLong(count.get("to"), "to");
        Boolean toIncluded = requiredBoolean(count, "toIncluded");
        return TrxCountNormalizer.maxAuthorizations(to, toIncluded);
    }

    private static Map<String, Long> mapProductCaps(Object rawCaps) {
        if (rawCaps == null) {
            return null;
        }
        Document caps = asDocument(rawCaps, "productTypeBudgetCents");
        Map<String, Long> productCaps = new HashMap<>();
        caps.forEach((key, value) -> productCaps.put(key, toLong(value, "productTypeBudgetCents values")));
        return RuleUpdate2InitiativeRuleMapper.mapProductCaps(productCaps);
    }

    private static Document requiredDocument(Document parent, String field) {
        Object value = parent.get(field);
        if (value == null) {
            throw new InitiativeRuleNotRepresentedException(field + " is required");
        }
        return asDocument(value, field);
    }

    private static Document asDocument(Object value, String field) {
        if (!(value instanceof Document document)) {
            throw new InitiativeRuleNotRepresentedException(field + " must be a BSON document");
        }
        return document;
    }

    private static Date requireDate(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Date date)) {
            throw new InitiativeRuleNotRepresentedException(field + " must be a BSON date");
        }
        return date;
    }

    private static String requireString(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof String string) || string.isBlank()) {
            throw new InitiativeRuleNotRepresentedException(field + " must be a nonblank string");
        }
        return string;
    }

    private static Long optionalLong(Document parent, String field) {
        Object value = parent.get(field);
        return value == null ? null : toLong(value, field);
    }

    private static Integer optionalInteger(Document parent, String field) {
        Object value = parent.get(field);
        return value == null ? null : toInteger(value, field);
    }

    private static Boolean requiredBoolean(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Boolean bool)) {
            throw new InitiativeRuleNotRepresentedException(field + " must be a boolean");
        }
        return bool;
    }

    private static Boolean optionalBoolean(Document parent, String field) {
        Object value = parent.get(field);
        return value == null ? null : requiredBoolean(parent, field);
    }

    private static String optionalString(Document parent, String field) {
        Object value = parent.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String string)) {
            throw new InitiativeRuleNotRepresentedException(field + " must be a string");
        }
        return string;
    }

    /** Coerces any BSON number representation to a {@link BigDecimal}; the writer's Java type is not a contract. */
    private static BigDecimal toBigDecimal(Object raw, String field) {
        return switch (raw) {
            case null -> throw new InitiativeRuleNotRepresentedException(field + " is required");
            case BigDecimal decimal -> decimal;
            case Decimal128 decimal -> toFiniteDecimal(decimal, field);
            case Integer number -> BigDecimal.valueOf(number.longValue());
            case Long number -> BigDecimal.valueOf(number);
            case Short number -> BigDecimal.valueOf(number.longValue());
            case Byte number -> BigDecimal.valueOf(number.longValue());
            case Double number -> finiteDouble(number, field);
            case Float number -> finiteDouble(number.doubleValue(), field);
            default -> throw new InitiativeRuleNotRepresentedException(field + " must be a number");
        };
    }

    /** Coerces any BSON number representation to an exact {@link Long}. */
    private static Long toLong(Object raw, String field) {
        BigDecimal value = toBigDecimal(raw, field);
        try {
            return value.longValueExact();
        } catch (ArithmeticException e) {
            throw new InitiativeRuleNotRepresentedException(field + " must be an integer value", e);
        }
    }

    /** Coerces any BSON number representation to an exact {@link Integer}. */
    private static Integer toInteger(Object raw, String field) {
        BigDecimal value = toBigDecimal(raw, field);
        try {
            return value.intValueExact();
        } catch (ArithmeticException e) {
            throw new InitiativeRuleNotRepresentedException(field + " must be an integer value", e);
        }
    }

    private static BigDecimal toFiniteDecimal(Decimal128 decimal, String field) {
        try {
            return decimal.bigDecimalValue();
        } catch (ArithmeticException e) {
            throw new InitiativeRuleNotRepresentedException(field + " must be finite", e);
        }
    }

    private static BigDecimal finiteDouble(double value, String field) {
        if (!Double.isFinite(value)) {
            throw new InitiativeRuleNotRepresentedException(field + " must be finite");
        }
        return BigDecimal.valueOf(value);
    }
}
