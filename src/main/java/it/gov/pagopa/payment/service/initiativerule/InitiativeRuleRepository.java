package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Write/read access to the {@code payment_initiative_rule} collection.
 *
 * <p>Upserts are keyed by {@code _id = initiativeId} and guarded by {@code sourceUpdateDate}:
 * an incoming document is applied only when the stored one is strictly older, so replays,
 * duplicates and out-of-order deliveries never corrupt or roll back a projection. Concurrent
 * writers for the same initiative narrow to a last-writer-wins race.
 */
@Repository
@RequiredArgsConstructor
public class InitiativeRuleRepository {

    /** Outcome of an order-safe upsert. */
    public enum WriteOutcome {
        /** The stored document was older and has been replaced (or inserted when absent). */
        APPLIED,
        /** The stored document is as new or newer, or an identical replay raced the insert: nothing changed. */
        IGNORED
    }

    private final MongoOperations mongoOperations;

    public Optional<InitiativeRuleDocument> findById(String initiativeId) {
        return Optional.ofNullable(mongoOperations.findById(initiativeId, InitiativeRuleDocument.class));
    }

    public List<InitiativeRuleDocument> findAll() {
        return mongoOperations.findAll(InitiativeRuleDocument.class);
    }

    /**
     * Applies {@code incoming} when absent or strictly older than the stored document.
     *
     * @throws IllegalArgumentException when the document has no id or no source update date
     */
    public WriteOutcome upsertOrderSafe(InitiativeRuleDocument incoming) {
        Objects.requireNonNull(incoming, "incoming policy document is required");
        if (incoming.getId() == null || incoming.getId().isBlank()) {
            throw new IllegalArgumentException("policy document id is required");
        }
        if (incoming.getSourceUpdateDate() == null) {
            throw new IllegalArgumentException("sourceUpdateDate is required");
        }
        Query older = Query.query(Criteria.where("_id").is(incoming.getId())
                .and("sourceUpdateDate").lt(incoming.getSourceUpdateDate()));
        var result = mongoOperations.updateFirst(older, fullSetUpdate(incoming), InitiativeRuleDocument.class);
        if (result.wasAcknowledged() && result.getMatchedCount() > 0) {
            return WriteOutcome.APPLIED;
        }
        // Absent, identical replay (same sourceUpdateDate) or already-newer stored document: insert once.
        try {
            mongoOperations.insert(incoming);
            return WriteOutcome.APPLIED;
        } catch (DuplicateKeyException _) {
            // Lost the insert race: a concurrent writer inserted first. If it was older than the
            // incoming document, the conditional update above matched nothing and the stale policy
            // would survive — re-check the guarded update before giving up, so the newer document
            // still wins. A second miss means the stored document is as new or newer: ignore.
            var retry = mongoOperations.updateFirst(older, fullSetUpdate(incoming), InitiativeRuleDocument.class);
            return retry.wasAcknowledged() && retry.getMatchedCount() > 0
                    ? WriteOutcome.APPLIED : WriteOutcome.IGNORED;
        }
    }

    /**
     * Removes the policy document of an initiative.
     *
     * @return {@code true} when a document was removed
     */
    public boolean deleteById(String initiativeId) {
        var result = mongoOperations.remove(Query.query(Criteria.where("_id").is(initiativeId)),
                InitiativeRuleDocument.class);
        return result.wasAcknowledged() && result.getDeletedCount() > 0;
    }

    /** Full replacement of every projected field; the document is the single source for readers. */
    private static Update fullSetUpdate(InitiativeRuleDocument document) {
        return new Update()
                .set("initiativeName", document.getInitiativeName())
                .set("policyVersion", document.getPolicyVersion())
                .set("rewardPercentage", document.getRewardPercentage())
                .set("beneficiaryType", document.getBeneficiaryType())
                .set("startDate", document.getStartDate())
                .set("endDate", document.getEndDate())
                .set("maxAuthorizations", document.getMaxAuthorizations())
                .set("beneficiaryBudgetCents", document.getBeneficiaryBudgetCents())
                .set("productCaps", document.getProductCaps())
                .set("voucherDurationDays", document.getVoucherDurationDays())
                .set("dynamicVoucherEnabled", document.getDynamicVoucherEnabled())
                .set("extendedVoucherEnabled", document.getExtendedVoucherEnabled())
                .set("authorizationExpirationMinutes", document.getAuthorizationExpirationMinutes())
                .set("pdfVoucherTemplate", document.getPdfVoucherTemplate())
                .set("pdfLogoURL", document.getPdfLogoURL())
                .set("organizationId", document.getOrganizationId())
                .set("sourceUpdateDate", document.getSourceUpdateDate());
    }
}
