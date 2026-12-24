package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reconciliation guard between the Payment-owned {@code payment_initiative_rule} projection and the
 * shared {@code reward_rule} documents. Divergence between the two projections is the accepted
 * trade-off of the decoupling; this job detects it and alerts on the error topic instead of letting
 * a stale policy enforce silently.
 *
 * <p>Compared for every DISCOUNT initiative: reward percentage, validity period, beneficiary
 * budget, product caps, normalized maximum authorizations, beneficiary type and organization.
 * Triggered on demand through the internal ops endpoint, or on a cadence through the scheduled
 * hook (disabled by default).</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InitiativeRuleReconciliationService {

    static final String ERRORS_BINDING = "errors-out-0";
    private static final int MAX_ALERT_DETAILS = 50;

    /** One detected divergence between the two collections. */
    public record Divergence(String type, String initiativeId, String detail) {
    }

    /** Aggregated result of a reconciliation run. */
    public record Summary(int policiesChecked, int discountRulesChecked, List<Divergence> divergences) {
    }

    private final RewardRuleDocumentReader rewardRuleReader;
    private final RewardRuleDocument2InitiativeRuleMapper mapper;
    private final InitiativeRuleStore store;
    private final PaymentErrorNotifierService errorNotifierService;
    private final KafkaConfiguration kafkaConfiguration;

    public Summary reconcile() {
        log.info("[INITIATIVE_RULE_RECONCILIATION] Starting reconciliation between payment_initiative_rule and reward_rule");
        Map<String, InitiativeRuleDocument> policies = new HashMap<>();
        store.findAll().forEach(policy -> policies.put(policy.getId(), policy));

        Map<String, Document> rules = new HashMap<>();
        rewardRuleReader.findAll().forEach(rule -> {
            String initiativeId = RewardRuleDocumentReader.initiativeIdOf(rule);
            if (initiativeId != null) {
                rules.put(initiativeId, rule);
            }
        });

        List<Divergence> divergences = new ArrayList<>();
        for (Map.Entry<String, InitiativeRuleDocument> entry : policies.entrySet()) {
            reconcilePolicy(entry.getKey(), entry.getValue(), rules.get(entry.getKey()), divergences);
        }
        for (Map.Entry<String, Document> entry : rules.entrySet()) {
            if (!policies.containsKey(entry.getKey())
                    && !RewardRuleDocument2InitiativeRuleMapper.isRefund(entry.getValue())) {
                reconcileMissingPolicy(entry.getKey(), entry.getValue(), divergences);
            }
        }

        Summary summary = new Summary(policies.size(), (int) rules.values().stream()
                .filter(rule -> !RewardRuleDocument2InitiativeRuleMapper.isRefund(rule)).count(), divergences);
        if (divergences.isEmpty()) {
            log.info("[INITIATIVE_RULE_RECONCILIATION] Completed without divergence: policies={}, discountRules={}",
                    summary.policiesChecked(), summary.discountRulesChecked());
        } else {
            log.error("[INITIATIVE_RULE_RECONCILIATION] Completed with {} divergence(s): {}", divergences.size(),
                    divergences.stream().limit(MAX_ALERT_DETAILS).toList());
            alert(divergences);
        }
        return summary;
    }

    private void reconcilePolicy(String initiativeId, InitiativeRuleDocument policy, Document rule,
                                 List<Divergence> divergences) {
        if (rule == null) {
            divergences.add(new Divergence("POLICY_WITHOUT_RULE", initiativeId,
                    "policy document exists but the shared reward_rule document is missing"));
            return;
        }
        InitiativeRuleDocument candidate;
        try {
            candidate = mapper.map(rule);
        } catch (InitiativeRuleNotRepresentedException e) {
            divergences.add(new Divergence("STALE_POLICY", initiativeId,
                    "policy document exists but the shared rule is no longer representable: " + e.getMessage()));
            return;
        }
        List<String> differences = compare(candidate, policy);
        if (!differences.isEmpty()) {
            divergences.add(new Divergence("FIELD_DIVERGENCE", initiativeId, String.join("; ", differences)));
        }
    }

    private void reconcileMissingPolicy(String initiativeId, Document rule, List<Divergence> divergences) {
        try {
            mapper.map(rule);
        } catch (InitiativeRuleNotRepresentedException e) {
            // Intentionally not projected (or not representable): no policy document is the expected state.
            return;
        }
        divergences.add(new Divergence("RULE_WITHOUT_POLICY", initiativeId,
                "representable DISCOUNT rule has no policy document (backfill gap or consumer lag)"));
    }

    private static List<String> compare(InitiativeRuleDocument expected, InitiativeRuleDocument actual) {
        List<String> differences = new ArrayList<>();
        comparePercentage(expected, actual, differences);
        compareValue(differences, "startDate", expected.getStartDate(), actual.getStartDate());
        compareValue(differences, "endDate", expected.getEndDate(), actual.getEndDate());
        compareValue(differences, "beneficiaryBudgetCents", expected.getBeneficiaryBudgetCents(),
                actual.getBeneficiaryBudgetCents());
        compareValue(differences, "productCaps", expected.getProductCaps(), actual.getProductCaps());
        compareValue(differences, "maxAuthorizations", expected.getMaxAuthorizations(), actual.getMaxAuthorizations());
        compareValue(differences, "beneficiaryType", expected.getBeneficiaryType(), actual.getBeneficiaryType());
        compareValue(differences, "organizationId", expected.getOrganizationId(), actual.getOrganizationId());
        return differences;
    }

    private static void comparePercentage(InitiativeRuleDocument expected, InitiativeRuleDocument actual,
                                          List<String> differences) {
        BigDecimal expectedPercentage = expected.getRewardPercentage();
        BigDecimal actualPercentage = actual.getRewardPercentage();
        boolean different = expectedPercentage == null || actualPercentage == null
                ? expectedPercentage != actualPercentage
                : expectedPercentage.compareTo(actualPercentage) != 0;
        if (different) {
            differences.add("rewardPercentage expected=%s actual=%s".formatted(expectedPercentage, actualPercentage));
        }
    }

    private static void compareValue(List<String> differences, String field, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            differences.add("%s expected=%s actual=%s".formatted(field, expected, actual));
        }
    }

    private void alert(List<Divergence> divergences) {
        KafkaConfiguration.BaseKafkaInfoDTO errorsBinding =
                kafkaConfiguration.getStream().getBindings().get(ERRORS_BINDING);
        var message = MessageBuilder.withPayload(Map.of(
                "source", "INITIATIVE_RULE_RECONCILIATION",
                "divergenceCount", divergences.size(),
                "divergences", divergences.stream().limit(MAX_ALERT_DETAILS).toList())).build();
        errorNotifierService.notify(errorsBinding, message,
                "[INITIATIVE_RULE_RECONCILIATION] %d divergence(s) between payment_initiative_rule and reward_rule"
                        .formatted(divergences.size()), false, true,
                new IllegalStateException("Initiative rule reconciliation divergence"));
    }
}
