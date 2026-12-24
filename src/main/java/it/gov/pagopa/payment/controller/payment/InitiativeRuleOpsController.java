package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleBackfillService;
import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Internal ops routes for the Payment-owned initiative rule store. Same exposure model as the
 * other {@code /idpay/internal} routes (private in-cluster/VPN, no per-caller credential).
 */
@RequestMapping("/idpay/internal/payment/initiative-rules")
public interface InitiativeRuleOpsController {

    /**
     * One-shot backfill: projects every live initiative of the shared
     * {@code reward_rule} collection into {@code payment_initiative_rule}. Idempotent and
     * order-safe; safe to re-run.
     */
    @PostMapping("/backfill")
    ResponseEntity<InitiativeRuleBackfillService.Summary> backfill();

    /**
     * Reconciliation guard: compares the DISCOUNT initiatives across {@code payment_initiative_rule}
     * and {@code reward_rule} and alerts on the error topic when the two projections diverge.
     */
    @PostMapping("/reconcile")
    ResponseEntity<InitiativeRuleReconciliationService.Summary> reconcile();
}
