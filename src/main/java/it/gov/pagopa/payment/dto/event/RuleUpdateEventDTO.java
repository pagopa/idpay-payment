package it.gov.pagopa.payment.dto.event;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Payment-owned view of the portal {@code RuleUpdate} event published on {@code idpay-rule-update}.
 * The modeled fields follow the portal's live event contract: the portal asyncapi {@code RuleUpdate}
 * schema covers the core shape, but it lags the payload on the voucher/product-cap fields
 * ({@code productTypeBudgetCents}, {@code dynamicVoucherEnabled}, {@code authorizationExpirationMinutes},
 * {@code pdfVoucherTemplate}, {@code pdfLogoURL}), which are evidenced by live initiative payloads
 * (e.g. the {@code voucher_dinamico} payload in {@code idpay-functional-testing/be/settings.yaml}).
 * Only the fields Payment needs to project the initiative rule are modeled; every other portal field
 * is ignored on purpose — the shared {@code JsonConfig} mapper disables
 * {@code FAIL_ON_UNKNOWN_PROPERTIES} for all consumers.
 *
 * <p>The projection validates the modeled contract at write time (see
 * {@code RuleUpdate2InitiativeRuleMapper}); fields that are not modeled cannot affect the
 * enforced policy.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class RuleUpdateEventDTO {

    private String initiativeId;
    private String initiativeName;
    private String organizationId;

    /** Portal update date of the initiative rule; feeds {@code sourceUpdateDate} and ordering guards.
     * The portal publishes a {@code LocalDateTime} (no offset); {@link PortalDateTimeDeserializer}
     * also accepts offset-bearing values, interpreting offset-less ones in Europe/Rome. */
    @JsonDeserialize(using = PortalDateTimeDeserializer.class)
    private OffsetDateTime updateDate;

    /** Initiative lifecycle status (e.g. {@code PUBLISHED}); informational for the projection. */
    private String status;

    /** {@code false} when the initiative was removed before publication; deactivates the policy. */
    private Boolean enabled;

    /** {@code DISCOUNT} or {@code REFUND}; only DISCOUNT initiatives are projected. */
    private String initiativeRewardType;

    private General general;

    private RewardRulePayload rewardRule;

    private TrxRulePayload trxRule;

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class General {
        private String beneficiaryType;
        private Long beneficiaryBudgetCents;
        private Map<String, Long> productTypeBudgetCents;
        private LocalDate startDate;
        private LocalDate endDate;
        private Integer voucherDurationDays;
        private Boolean dynamicVoucherEnabled;
        /** BV-167 initiative setting: {@code false} forbids extended-voucher issuance; {@code null}
         * (setting absent, the portal default) or {@code true} allows it. */
        private Boolean extendedVoucherEnabled;
        private Integer authorizationExpirationMinutes;
        private String pdfVoucherTemplate;
        private String pdfLogoURL;
    }

    /** Flat reward value variant; the reward-groups variant is detected by missing fields and rejected. */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class RewardRulePayload {
        @JsonProperty("_type")
        private String type;
        /** {@code PERCENTAGE} or {@code ABSOLUTE}; only {@code PERCENTAGE} is representable. */
        private String rewardValueType;
        private BigDecimal rewardValue;
    }

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class TrxRulePayload {
        private TrxCount trxCount;
        /** Presence of any of these predicates makes the initiative non-representable. */
        private Object daysOfWeek;
        private Object threshold;
        private Object mccFilter;
        private List<RewardLimitPayload> rewardLimits;
    }

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class TrxCount {
        private Long from;
        private Boolean fromIncluded;
        private Long to;
        private Boolean toIncluded;
    }

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class RewardLimitPayload {
        private String frequency;
        private Long rewardLimitCents;
    }
}
