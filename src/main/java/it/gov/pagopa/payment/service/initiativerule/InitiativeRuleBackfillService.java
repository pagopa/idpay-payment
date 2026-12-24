package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One-shot backfill: projects every live initiative of the shared {@code reward_rule}
 * collection into {@code payment_initiative_rule} so the read path finds a policy document
 * for every initiative in use.
 *
 * <p>Direct projection from {@code reward_rule} is preferred over a portal republish: it needs no
 * portal access, no coordinated republish of live initiatives, and it is idempotent (the
 * order-safe upsert skips documents that are as new or newer, e.g. already projected by the live
 * consumer). Run it after the projection consumer is live; the reconciliation job is the backstop
 * for the narrow race with a publish happening during the run.</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InitiativeRuleBackfillService {

    static final String ERRORS_BINDING = "errors-out-0";
    private static final int MAX_DETAIL_ENTRIES = 100;

    /** Aggregated result of a backfill run. */
    public record Summary(int scanned, int projected, int ignoredStale, int skippedNotBarcode, int rejected,
                          List<String> details) {
    }

    private final RewardRuleDocumentReader rewardRuleReader;
    private final RewardRuleDocument2InitiativeRuleMapper mapper;
    private final InitiativeRuleStore store;
    private final PaymentErrorNotifierService errorNotifierService;
    private final KafkaConfiguration kafkaConfiguration;

    public Summary backfill() {
        log.info("[INITIATIVE_RULE_BACKFILL] Starting backfill from reward_rule to payment_initiative_rule");
        List<Document> rules = rewardRuleReader.findAll();
        List<String> details = new ArrayList<>();
        int projected = 0;
        int ignoredStale = 0;
        int skippedNotBarcode = 0;
        int rejected = 0;
        for (Document rule : rules) {
            String initiativeId = RewardRuleDocumentReader.initiativeIdOf(rule);
            if (RewardRuleDocument2InitiativeRuleMapper.isRefund(rule)) {
                skippedNotBarcode++;
                continue;
            }
            InitiativeRuleDocument document;
            try {
                document = mapper.map(rule);
            } catch (InitiativeRuleNotRepresentedException e) {
                rejected++;
                addDetail(details, "rejected %s: %s".formatted(initiativeId, e.getMessage()));
                log.error("[INITIATIVE_RULE_BACKFILL] Initiative {} is not representable: {}", initiativeId,
                        e.getMessage());
                alert(initiativeId, e.getMessage(), e);
                continue;
            }
            InitiativeRuleStore.WriteOutcome outcome = store.upsertOrderSafe(document);
            if (outcome == InitiativeRuleStore.WriteOutcome.APPLIED) {
                projected++;
            } else {
                ignoredStale++;
            }
            addDetail(details, "%s %s (sourceUpdateDate=%s)".formatted(
                    outcome == InitiativeRuleStore.WriteOutcome.APPLIED ? "projected" : "ignored-stale",
                    initiativeId, document.getSourceUpdateDate()));
        }
        Summary summary = new Summary(rules.size(), projected, ignoredStale, skippedNotBarcode, rejected, details);
        log.info("[INITIATIVE_RULE_BACKFILL] Completed: scanned={}, projected={}, ignoredStale={}, "
                        + "skippedNotBarcode={}, rejected={}", summary.scanned(), summary.projected(),
                summary.ignoredStale(), summary.skippedNotBarcode(), summary.rejected());
        return summary;
    }

    private void alert(String initiativeId, String reason, Throwable cause) {
        KafkaConfiguration.BaseKafkaInfoDTO errorsBinding =
                kafkaConfiguration.getStream().getBindings().get(ERRORS_BINDING);
        var message = MessageBuilder.withPayload(Map.of(
                "source", "INITIATIVE_RULE_BACKFILL",
                "initiativeId", String.valueOf(initiativeId),
                "reason", String.valueOf(reason))).build();
        errorNotifierService.notify(errorsBinding, message,
                "[INITIATIVE_RULE_BACKFILL] Initiative not representable: " + reason, false, true, cause);
    }

    private static void addDetail(List<String> details, String detail) {
        if (details.size() < MAX_DETAIL_ENTRIES) {
            details.add(detail.length() > 500 ? detail.substring(0, 500) : detail);
        }
    }
}
