package it.gov.pagopa.payment.service.barcodepolicy;

import it.gov.pagopa.payment.dto.event.RuleUpdateEventDTO;
import it.gov.pagopa.payment.model.BarcodePolicyDocument;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Maps a portal {@code RuleUpdate} event to a {@link BarcodePolicyDocument}, enforcing the
 * representable contract at write time: DISCOUNT initiatives with a flat {@code PERCENTAGE}
 * reward, {@code PF}/{@code NF} beneficiary, ordered validity dates, and no transaction
 * predicates other than an optional {@code trxCount} upper bound.
 *
 * <p>Anything else raises {@link BarcodePolicyNotRepresentedException}; the projection turns it
 * into a publish-time rejection (alert + removal of any stale policy), never a spend-time 503.</p>
 */
@Component
public class RuleUpdate2BarcodePolicyMapper {

    static final String REWARD_TYPE_DISCOUNT = "DISCOUNT";
    static final String REWARD_VALUE_TYPE_PERCENTAGE = "PERCENTAGE";

    public BarcodePolicyDocument map(RuleUpdateEventDTO event) {
        if (event == null) {
            throw new BarcodePolicyNotRepresentedException("rule update event is required");
        }
        if (!REWARD_TYPE_DISCOUNT.equals(event.getInitiativeRewardType())) {
            throw new BarcodePolicyNotRepresentedException("initiativeRewardType must be DISCOUNT");
        }
        RuleUpdateEventDTO.General general = event.getGeneral();
        if (general == null) {
            throw new BarcodePolicyNotRepresentedException("general is required");
        }
        if (!BarcodePolicyDocument.BENEFICIARY_TYPE_PF.equals(general.getBeneficiaryType())
                && !BarcodePolicyDocument.BENEFICIARY_TYPE_NF.equals(general.getBeneficiaryType())) {
            throw new BarcodePolicyNotRepresentedException("beneficiaryType must be PF or NF");
        }
        if (general.getStartDate() == null || general.getEndDate() == null) {
            throw new BarcodePolicyNotRepresentedException("general must define startDate and endDate");
        }
        if (general.getStartDate().isAfter(general.getEndDate())) {
            throw new BarcodePolicyNotRepresentedException("general startDate must not be after endDate");
        }
        BigDecimal percentage = mapPercentage(event.getRewardRule());
        return BarcodePolicyDocument.builder()
                .id(event.getInitiativeId())
                .policyVersion(BarcodePolicyDocument.POLICY_VERSION)
                .rewardPercentage(percentage)
                .beneficiaryType(general.getBeneficiaryType())
                .startDate(general.getStartDate())
                .endDate(general.getEndDate())
                .maxAuthorizations(mapMaxAuthorizations(event.getTrxRule()))
                .beneficiaryBudgetCents(general.getBeneficiaryBudgetCents())
                .productCaps(mapProductCaps(general.getProductTypeBudgetCents()))
                .voucherDurationDays(general.getVoucherDurationDays())
                .dynamicVoucherEnabled(general.getDynamicVoucherEnabled())
                .authorizationExpirationMinutes(general.getAuthorizationExpirationMinutes())
                .pdfVoucherTemplate(general.getPdfVoucherTemplate())
                .pdfLogoURL(general.getPdfLogoURL())
                .organizationId(event.getOrganizationId())
                .sourceUpdateDate(event.getUpdateDate())
                .build();
    }

    private static BigDecimal mapPercentage(RuleUpdateEventDTO.RewardRulePayload rewardRule) {
        if (rewardRule == null) {
            throw new BarcodePolicyNotRepresentedException("rewardRule is required");
        }
        if (!REWARD_VALUE_TYPE_PERCENTAGE.equals(rewardRule.getRewardValueType())) {
            throw new BarcodePolicyNotRepresentedException("rewardRule must be a flat PERCENTAGE reward");
        }
        BigDecimal value = rewardRule.getRewardValue();
        if (value == null) {
            throw new BarcodePolicyNotRepresentedException("rewardRule must define rewardValue");
        }
        requirePercentageRange(value);
        return value;
    }

    static void requirePercentageRange(BigDecimal value) {
        if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new BarcodePolicyNotRepresentedException("rewardValue must be a percentage between 0 and 100");
        }
    }

    static Map<String, Long> mapProductCaps(Map<String, Long> productTypeBudgetCents) {
        if (productTypeBudgetCents == null) {
            return null;
        }
        productTypeBudgetCents.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || value < 0) {
                throw new BarcodePolicyNotRepresentedException(
                        "productTypeBudgetCents must map product types to nonnegative cents");
            }
        });
        return Map.copyOf(productTypeBudgetCents);
    }

    static Long mapMaxAuthorizations(RuleUpdateEventDTO.TrxRulePayload trxRule) {
        if (trxRule == null) {
            return null;
        }
        requireNoPredicates(trxRule);
        RuleUpdateEventDTO.TrxCount trxCount = trxRule.getTrxCount();
        if (trxCount == null) {
            return null;
        }
        if (trxCount.getFromIncluded() == null) {
            throw new BarcodePolicyNotRepresentedException("Barcode trxCount must define fromIncluded");
        }
        return TrxCountNormalizer.maxAuthorizations(trxCount.getTo(), trxCount.getToIncluded());
    }

    static void requireNoPredicates(RuleUpdateEventDTO.TrxRulePayload trxRule) {
        if (trxRule.getDaysOfWeek() != null) {
            throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: daysOfWeek");
        }
        if (trxRule.getThreshold() != null) {
            throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: threshold");
        }
        if (trxRule.getMccFilter() != null) {
            throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: mccFilter");
        }
        List<RuleUpdateEventDTO.RewardLimitPayload> rewardLimits = trxRule.getRewardLimits();
        if (rewardLimits != null && !rewardLimits.isEmpty()) {
            throw new BarcodePolicyNotRepresentedException("Unsupported trxRule predicate: rewardLimits");
        }
    }
}
