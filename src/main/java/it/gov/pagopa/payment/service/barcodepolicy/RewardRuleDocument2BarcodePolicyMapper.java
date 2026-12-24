package it.gov.pagopa.payment.service.barcodepolicy;

import it.gov.pagopa.payment.model.BarcodePolicyDocument;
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
 * {@link BarcodePolicyDocument} for the pre-cutover backfill and the reconciliation comparison.
 *
 * <p>This is the only place in the new pipeline that reads the shared document shape, and it is
 * deliberately kept outside the steady-state read path: it enforces the same representable
 * contract as {@link RuleUpdate2BarcodePolicyMapper} (semantic checks, no whitelist of allowed
 * field names, no reference to the calculator's DTO class names). Unknown extra fields in the
 * shared document are ignored, exactly as the live projection ignores unknown portal fields.</p>
 */
@Component
public class RewardRuleDocument2BarcodePolicyMapper {

    private static final List<String> THRESHOLD_FLAGS =
            List.of("dailyThreshold", "weeklyThreshold", "monthlyThreshold", "yearlyThreshold");

    public BarcodePolicyDocument map(Document rule) {
        if (rule == null) {
            throw new BarcodePolicyNotRepresentedException("reward_rule document is required");
        }
        String initiativeId = requireInitiativeId(rule.get("_id"));
        Document config = requiredDocument(rule, "initiativeConfig");
        Object rewardType = config.get("initiativeRewardType");
        if (!RuleUpdate2BarcodePolicyMapper.REWARD_TYPE_DISCOUNT.equals(rewardType)) {
            throw new BarcodePolicyNotRepresentedException("initiativeRewardType must be DISCOUNT");
        }
        Object configInitiativeId = config.get("initiativeId");
        if (!initiativeId.equals(configInitiativeId)) {
            throw new BarcodePolicyNotRepresentedException("initiativeConfig must match the stored initiative id");
        }
        for (String flag : THRESHOLD_FLAGS) {
            if (config.containsKey(flag) && !Boolean.FALSE.equals(config.get(flag))) {
                throw new BarcodePolicyNotRepresentedException(flag + " must be inactive");
            }
        }
        String beneficiaryType = requireString(config, "beneficiaryType");
        if (!BarcodePolicyDocument.BENEFICIARY_TYPE_PF.equals(beneficiaryType)
                && !BarcodePolicyDocument.BENEFICIARY_TYPE_NF.equals(beneficiaryType)) {
            throw new BarcodePolicyNotRepresentedException("beneficiaryType must be PF or NF");
        }
        LocalDate startDate = requireDate(config, "startDate").toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        LocalDate endDate = requireDate(config, "endDate").toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        if (startDate.isAfter(endDate)) {
            throw new BarcodePolicyNotRepresentedException("startDate must not be after endDate");
        }
        BigDecimal percentage = mapPercentage(requiredDocument(config, "rewardRule"));
        return BarcodePolicyDocument.builder()
                .id(initiativeId)
                .policyVersion(BarcodePolicyDocument.POLICY_VERSION)
                .rewardPercentage(percentage)
                .beneficiaryType(beneficiaryType)
                .startDate(startDate)
                .endDate(endDate)
                .maxAuthorizations(mapMaxAuthorizations(config.get("trxRule")))
                .beneficiaryBudgetCents(optionalLong(config, "beneficiaryBudgetCents"))
                .productCaps(mapProductCaps(config.get("productTypeBudgetCents")))
                .voucherDurationDays(optionalInteger(config, "voucherDurationDays"))
                .dynamicVoucherEnabled(optionalBoolean(config, "dynamicVoucherEnabled"))
                .authorizationExpirationMinutes(optionalInteger(config, "authorizationExpirationMinutes"))
                .pdfVoucherTemplate(optionalString(config, "pdfVoucherTemplate"))
                .pdfLogoURL(optionalString(config, "pdfLogoURL"))
                .organizationId(optionalString(config, "organizationId"))
                .sourceUpdateDate(requireDate(rule, "updateDate").toInstant().atOffset(ZoneOffset.UTC))
                .build();
    }

    /** {@code true} when the document is a REFUND initiative, which the barcode policy never projects. */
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
            throw new BarcodePolicyNotRepresentedException("reward_rule _id must be a string or ObjectId");
        }
        return initiativeId;
    }

    private static BigDecimal mapPercentage(Document rewardRule) {
        if (!RuleUpdate2BarcodePolicyMapper.REWARD_VALUE_TYPE_PERCENTAGE.equals(rewardRule.get("rewardValueType"))) {
            throw new BarcodePolicyNotRepresentedException("rewardRule must be a flat PERCENTAGE reward");
        }
        Object rawValue = rewardRule.get("rewardValue");
        if (!(rawValue instanceof Decimal128 decimal)) {
            throw new BarcodePolicyNotRepresentedException("rewardValue must be a BSON decimal");
        }
        if (!decimal.isFinite()) {
            throw new BarcodePolicyNotRepresentedException("rewardValue must be finite");
        }
        BigDecimal value;
        try {
            value = decimal.bigDecimalValue();
        } catch (ArithmeticException e) {
            throw new BarcodePolicyNotRepresentedException("rewardValue must be representable as a decimal", e);
        }
        RuleUpdate2BarcodePolicyMapper.requirePercentageRange(value);
        return value;
    }

    private static Long mapMaxAuthorizations(Object rawTrxRule) {
        if (rawTrxRule == null) {
            return null;
        }
        Document trxRule = asDocument(rawTrxRule, "trxRule");
        for (String predicate : List.of("daysOfWeek", "threshold", "mccFilter")) {
            if (trxRule.get(predicate) != null) {
                throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: " + predicate);
            }
        }
        Object rawLimits = trxRule.get("rewardLimits");
        if (rawLimits != null) {
            if (!(rawLimits instanceof List<?> limits)) {
                throw new BarcodePolicyNotRepresentedException("rewardLimits must be a list");
            }
            if (!limits.isEmpty()) {
                throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: rewardLimits");
            }
        }
        Object rawCount = trxRule.get("trxCount");
        if (rawCount == null) {
            return null;
        }
        Document count = asDocument(rawCount, "trxCount");
        optionalLong(count, "from");
        requiredBoolean(count, "fromIncluded");
        Long to = requiredLong(count, "to");
        Boolean toIncluded = requiredBoolean(count, "toIncluded");
        return TrxCountNormalizer.maxAuthorizations(to, toIncluded);
    }

    private static Map<String, Long> mapProductCaps(Object rawCaps) {
        if (rawCaps == null) {
            return null;
        }
        Document caps = asDocument(rawCaps, "productTypeBudgetCents");
        Map<String, Long> productCaps = new HashMap<>();
        caps.forEach((key, value) -> {
            if (!(value instanceof Long cents)) {
                throw new BarcodePolicyNotRepresentedException("productTypeBudgetCents values must be BSON int64");
            }
            productCaps.put(key, cents);
        });
        return RuleUpdate2BarcodePolicyMapper.mapProductCaps(productCaps);
    }

    private static Document requiredDocument(Document parent, String field) {
        Object value = parent.get(field);
        if (value == null) {
            throw new BarcodePolicyNotRepresentedException(field + " is required");
        }
        return asDocument(value, field);
    }

    private static Document asDocument(Object value, String field) {
        if (!(value instanceof Document document)) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a BSON document");
        }
        return document;
    }

    private static Date requireDate(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Date date)) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a BSON date");
        }
        return date;
    }

    private static String requireString(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof String string) || string.isBlank()) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a nonblank string");
        }
        return string;
    }

    private static Long requiredLong(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Long number)) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a BSON int64");
        }
        return number;
    }

    private static Boolean requiredBoolean(Document parent, String field) {
        Object value = parent.get(field);
        if (!(value instanceof Boolean bool)) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a boolean");
        }
        return bool;
    }

    private static Long optionalLong(Document parent, String field) {
        Object value = parent.get(field);
        return value == null ? null : requiredLong(parent, field);
    }

    private static Integer optionalInteger(Document parent, String field) {
        Object value = parent.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Integer number)) {
            throw new BarcodePolicyNotRepresentedException(field + " must be a BSON int32");
        }
        return number;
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
            throw new BarcodePolicyNotRepresentedException(field + " must be a string");
        }
        return string;
    }
}
