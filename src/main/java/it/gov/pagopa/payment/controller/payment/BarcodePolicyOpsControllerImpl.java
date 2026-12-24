package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyBackfillService;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BarcodePolicyOpsControllerImpl implements BarcodePolicyOpsController {

    private final BarcodePolicyBackfillService backfillService;
    private final BarcodePolicyReconciliationService reconciliationService;

    public BarcodePolicyOpsControllerImpl(BarcodePolicyBackfillService backfillService,
                                          BarcodePolicyReconciliationService reconciliationService) {
        this.backfillService = backfillService;
        this.reconciliationService = reconciliationService;
    }

    @Override
    public ResponseEntity<BarcodePolicyBackfillService.Summary> backfill() {
        return ResponseEntity.ok(backfillService.backfill());
    }

    @Override
    public ResponseEntity<BarcodePolicyReconciliationService.Summary> reconcile() {
        return ResponseEntity.ok(reconciliationService.reconcile());
    }
}
