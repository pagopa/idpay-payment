package it.gov.pagopa.payment.model;

import it.gov.pagopa.payment.model.BeneficiaryBudgetKey.BeneficiaryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;

/**
 * Payment-owned projection of the initiative rule Payment enforces, stored in
 * {@code payment_initiative_rule}. One document per initiative, keyed by {@code _id = initiativeId}.
 *
 * <p>The document is written only by the projection pipeline (Kafka consumer on
 * {@code idpay-rule-update} and the backfill), which validates every field at write
 * time. Readers ({@link it.gov.pagopa.payment.repository.BarcodeRewardPolicyRepository}) may still
 * re-validate defensively: a document that does not satisfy the contract is treated as unsupported,
 * never silently enforced.</p>
 *
 * <p>Field semantics mirror the {@link BarcodeRewardPolicy} slice that Payment evaluates:
 * flat {@code PERCENTAGE} reward on DISCOUNT initiatives, beneficiary type, validity period,
 * normalized {@code maxAuthorizations}, product caps, plus the voucher settings Payment uses
 * for issuance/expiry. {@code sourceUpdateDate} is the update date of the originating portal
 * event (or of the {@code reward_rule} document for backfilled initiatives) and feeds the
 * {@link BarcodeRewardPolicy.SnapshotId} together with the initiative id.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "payment_initiative_rule")
public class InitiativeRuleDocument {

    /** Only this projection version can be enforced; unknown versions fail explicitly at read time. */
    public static final int POLICY_VERSION = 1;

    public static final String BENEFICIARY_TYPE_PF = "PF";
    public static final String BENEFICIARY_TYPE_NF = "NF";

    /** Initiative id; also the document {@code _id}. */
    @Id
    private String id;

    /** Initiative name (informational; used in transaction records). */
    private String initiativeName;

    private int policyVersion;

    /** Flat reward percentage, 0-100 inclusive (DISCOUNT initiatives only). */
    private BigDecimal rewardPercentage;

    /** {@code PF} or {@code NF}. */
    private String beneficiaryType;

    private LocalDate startDate;

    private LocalDate endDate;

    /** Normalized upper bound of successful authorizations per beneficiary; {@code null} when unlimited. */
    private Long maxAuthorizations;

    /** Assigned beneficiary budget in cents, when the portal publishes one; {@code null} when absent. */
    private Long beneficiaryBudgetCents;

    /** Product type to cap cents. {@code null} means uncapped; an empty map allows no product types. */
    private Map<String, Long> productCaps;

    private Integer voucherDurationDays;

    private Boolean dynamicVoucherEnabled;

    /** BV-167 initiative setting: {@code false} forbids extended-voucher issuance (rejected by
     * {@code BarCodeCreationServiceImpl#createExtendedTransaction}); {@code null} or {@code true} allows it. */
    private Boolean extendedVoucherEnabled;

    private Integer authorizationExpirationMinutes;

    private String pdfVoucherTemplate;

    private String pdfLogoURL;

    private String organizationId;

    /** Update date of the source event/document this projection was built from; staleness and the ordering guard. */
    private OffsetDateTime sourceUpdateDate;

    /**
     * Maps the stored document to the enforced policy, re-validating the contract defensively.
     *
     * @throws IllegalArgumentException when the document cannot be represented as a policy
     *         (wrong version, unsupported beneficiary type, invalid period/percentage/caps, missing dates)
     */
    public BarcodeRewardPolicy toPolicy() {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("policy document id is required");
        }
        if (policyVersion != POLICY_VERSION) {
            throw new IllegalArgumentException("policyVersion must be " + POLICY_VERSION);
        }
        if (sourceUpdateDate == null) {
            throw new IllegalArgumentException("sourceUpdateDate is required");
        }
        BeneficiaryType type;
        if (BENEFICIARY_TYPE_PF.equals(beneficiaryType)) {
            type = BeneficiaryType.PF;
        } else if (BENEFICIARY_TYPE_NF.equals(beneficiaryType)) {
            type = BeneficiaryType.NF;
        } else {
            throw new IllegalArgumentException("beneficiaryType must be PF or NF");
        }
        return new BarcodeRewardPolicy(new BarcodeRewardPolicy.SnapshotId(id, sourceUpdateDate.toInstant()), type,
                startDate, endDate, rewardPercentage, productCaps, maxAuthorizations, organizationId);
    }
}
