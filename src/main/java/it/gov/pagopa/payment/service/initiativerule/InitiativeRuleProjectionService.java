package it.gov.pagopa.payment.service.initiativerule;

import it.gov.pagopa.common.config.KafkaConfiguration;
import it.gov.pagopa.payment.dto.event.RuleUpdateEventDTO;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.PaymentErrorNotifierService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Projects portal {@code idpay-rule-update} events into the Payment-owned
 * {@code payment_initiative_rule} collection.
 *
 * <p>Outcome semantics:</p>
 * <ul>
 *   <li>{@code PROJECTED} — representable DISCOUNT initiative: order-safe upsert keyed by initiative id.</li>
 *   <li>{@code REFUND_INITIATIVE} — REFUND initiative: nothing to project; any stale policy
 *       document is removed so a DISCOUNT-to-REFUND switch cannot keep enforcing an old policy.</li>
 *   <li>{@code DEACTIVATED} — {@code enabled=false}: any policy document is removed (no alert; deliberate portal action).</li>
 *   <li>{@code REJECTED} — identified initiative that Payment cannot represent (non-PERCENTAGE reward,
 *       active predicates/thresholds, unsupported beneficiary type, bad dates, ...): alert on the error
 *       topic and remove any stale policy document, so an unusable initiative fails loudly at spend
 *       time ({@code PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE}) instead of enforcing stale rules.</li>
 *   <li>{@code MALFORMED} — the event cannot be trusted at all (unparseable payload, missing identity
 *       or core sections): alert, but keep the last known good projection until a valid event arrives
 * * (an untrusted event must not destroy good state).</li>
 * </ul>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InitiativeRuleProjectionService {

    static final String RULE_UPDATE_BINDING = "ruleUpdateConsumer-in-0";
    static final String REWARD_TYPE_REFUND = "REFUND";

    /** Result of projecting one rule update event. */
    public enum ProjectionOutcome {
        PROJECTED,
        REFUND_INITIATIVE,
        DEACTIVATED,
        REJECTED,
        MALFORMED
    }

    private final InitiativeRuleRepository store;
    private final RuleUpdate2InitiativeRuleMapper mapper;
    private final PaymentErrorNotifierService errorNotifierService;
    private final KafkaConfiguration kafkaConfiguration;
    private final ObjectMapper objectMapper;

    /**
     * Entry point of the Kafka consumer: parses the raw payload and projects it. A payload that
     * cannot be parsed is alerted and skipped (the offset is committed), never retried forever.
     */
    public ProjectionOutcome consume(Message<String> rawMessage) {
        RuleUpdateEventDTO event;
        try {
            event = objectMapper.readValue(rawMessage.getPayload(), RuleUpdateEventDTO.class);
        } catch (Exception e) {
            log.error("[INITIATIVE_RULE_PROJECTION] Unexpected JSON on {}", RULE_UPDATE_BINDING, e);
            alert(rawMessage, "[INITIATIVE_RULE_PROJECTION] Malformed rule update event", e);
            return ProjectionOutcome.MALFORMED;
        }
        return project(event, rawMessage);
    }

    public ProjectionOutcome project(RuleUpdateEventDTO event, Message<String> rawMessage) {
        if (event == null || isBlank(event.getInitiativeId()) || event.getUpdateDate() == null
                || event.getGeneral() == null || event.getRewardRule() == null) {
            log.error("[INITIATIVE_RULE_PROJECTION] Malformed rule update event for initiative {}",
                    event == null ? null : event.getInitiativeId());
            alert(rawMessage, "[INITIATIVE_RULE_PROJECTION] Malformed rule update event",
                    new IllegalArgumentException("initiativeId, updateDate, general and rewardRule are required"));
            return ProjectionOutcome.MALFORMED;
        }
        String initiativeId = event.getInitiativeId();
        if (Boolean.FALSE.equals(event.getEnabled())) {
            boolean removed = store.deleteById(initiativeId);
            log.info("[INITIATIVE_RULE_PROJECTION] Deactivated policy for initiative {} (enabled=false), removed={}",
                    initiativeId, removed);
            return ProjectionOutcome.DEACTIVATED;
        }
        if (REWARD_TYPE_REFUND.equals(event.getInitiativeRewardType())) {
            boolean removed = store.deleteById(initiativeId);
            if (removed) {
                log.info("[INITIATIVE_RULE_PROJECTION] Removed stale policy for initiative {} (REFUND initiative)",
                        initiativeId);
            } else {
                log.info("[INITIATIVE_RULE_PROJECTION] Skipped REFUND initiative {}", initiativeId);
            }
            return ProjectionOutcome.REFUND_INITIATIVE;
        }
        InitiativeRuleDocument document;
        try {
            document = mapper.map(event);
        } catch (InitiativeRuleNotRepresentedException e) {
            log.error("[INITIATIVE_RULE_PROJECTION] Initiative {} is not representable: {}", initiativeId, e.getMessage());
            alert(rawMessage, "[INITIATIVE_RULE_PROJECTION] Initiative not representable: " + e.getMessage(), e);
            boolean removed = store.deleteById(initiativeId);
            log.info("[INITIATIVE_RULE_PROJECTION] Removed stale policy for initiative {} after rejection, removed={}",
                    initiativeId, removed);
            return ProjectionOutcome.REJECTED;
        }
        InitiativeRuleRepository.WriteOutcome outcome = store.upsertOrderSafe(document);
        log.info("[INITIATIVE_RULE_PROJECTION] Projected policy for initiative {}, sourceUpdateDate={}, outcome={}",
                initiativeId, document.getSourceUpdateDate(), outcome);
        return ProjectionOutcome.PROJECTED;
    }

    /**
     * Removes the policy document when the portal cancels the initiative
     * ({@code DELETE_INITIATIVE} command on {@code idpay-commands}), mirroring the calculator's
     * removal of the shared {@code reward_rule} document.
     */
    public void handleInitiativeDeleted(String initiativeId) {
        boolean removed = store.deleteById(initiativeId);
        log.info("[INITIATIVE_RULE_PROJECTION] Deleted policy for initiative {} from collection: "
                + "payment_initiative_rule, removed={}", initiativeId, removed);
    }

    private void alert(Message<?> rawMessage, String description, Throwable cause) {
        KafkaConfiguration.BaseKafkaInfoDTO source =
                kafkaConfiguration.getStream().getBindings().get(RULE_UPDATE_BINDING);
        errorNotifierService.notify(source, rawMessage, description, false, true, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
