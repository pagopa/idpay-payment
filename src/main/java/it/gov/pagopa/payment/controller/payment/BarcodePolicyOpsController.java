package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyBackfillService;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Internal ops routes for the Payment-owned barcode policy store. Same exposure model as the
 * other {@code /idpay/internal} routes (private in-cluster/VPN, no per-caller credential).
 */
@RequestMapping("/idpay/internal/payment/barcode-policies")
public interface BarcodePolicyOpsController {

    /**
     * One-shot pre-cutover backfill: projects every live initiative of the shared
     * {@code reward_rule} collection into {@code payment_barcode_policy}. Idempotent and
     * order-safe; safe to re-run.
     */
    @PostMapping("/backfill")
    ResponseEntity<BarcodePolicyBackfillService.Summary> backfill();

    /**
     * Reconciliation guard: compares the DISCOUNT initiatives across {@code payment_barcode_policy}
     * and {@code reward_rule} and alerts on the error topic when the two projections diverge.
     */
    @PostMapping("/reconcile")
    ResponseEntity<BarcodePolicyReconciliationService.Summary> reconcile();
}
