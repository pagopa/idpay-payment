package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * One-shot backfill: projects every live initiative of the shared {@code reward_rule}
 * collection into {@code payment_initiative_rule} so the read path finds a policy document
 * for every initiative in use.
 *
 * <p>Direct projection from {@code reward_rule} is preferred over a portal republish: it needs no
 * portal access, no coordinated republish of live initiatives, and it is idempotent (the
 * order-safe upsert skips documents that are as new or newer, e.g. already projected by the live
 * consumer). Run it after the projection consumer is live, in a quiet window: a publish landing
 * mid-run can be overwritten by a slightly older snapshot; the next portal edit re-projects and
 * self-heals.</p>
 *
 * <p>Rejections are reported in the returned summary, not alerted: the backfill is an
 * operator-initiated one-shot whose HTTP response is the report, and the live consumer already
 * alerts at publish time for anything published after the go-live.</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InitiativeRuleBackfillService {

    /** Aggregated result of a backfill run. */
    public record Summary(int scanned, int projected, int skippedRefund, int rejected,
                          List<String> rejections) {
    }

    private final RewardRuleDocumentReader rewardRuleReader;
    private final RewardRuleDocument2InitiativeRuleMapper mapper;
    private final InitiativeRuleStore store;

    public Summary backfill() {
        log.info("[INITIATIVE_RULE_BACKFILL] Starting backfill from reward_rule to payment_initiative_rule");
        List<Document> rules = rewardRuleReader.findAll();
        List<String> rejections = new ArrayList<>();
        int projected = 0;
        int skippedRefund = 0;
        int rejected = 0;
        for (Document rule : rules) {
            String initiativeId = RewardRuleDocumentReader.initiativeIdOf(rule);
            if (RewardRuleDocument2InitiativeRuleMapper.isRefund(rule)) {
                skippedRefund++;
                continue;
            }
            InitiativeRuleDocument document;
            try {
                document = mapper.map(rule);
            } catch (InitiativeRuleNotRepresentedException e) {
                rejected++;
                rejections.add("%s: %s".formatted(initiativeId, e.getMessage()));
                log.error("[INITIATIVE_RULE_BACKFILL] Initiative {} is not representable: {}", initiativeId,
                        e.getMessage());
                continue;
            }
            if (store.upsertOrderSafe(document) == InitiativeRuleStore.WriteOutcome.APPLIED) {
                projected++;
            }
        }
        Summary summary = new Summary(rules.size(), projected, skippedRefund, rejected, rejections);
        log.info("[INITIATIVE_RULE_BACKFILL] Completed: scanned={}, projected={}, skippedRefund={}, rejected={}",
                summary.scanned(), summary.projected(), summary.skippedRefund(), summary.rejected());
        return summary;
    }
}