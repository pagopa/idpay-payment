package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleBackfillService;
import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InitiativeRuleOpsControllerImpl implements InitiativeRuleOpsController {

    private final InitiativeRuleBackfillService backfillService;
    private final InitiativeRuleReconciliationService reconciliationService;

    public InitiativeRuleOpsControllerImpl(InitiativeRuleBackfillService backfillService,
                                          InitiativeRuleReconciliationService reconciliationService) {
        this.backfillService = backfillService;
        this.reconciliationService = reconciliationService;
    }

    @Override
    public ResponseEntity<InitiativeRuleBackfillService.Summary> backfill() {
        return ResponseEntity.ok(backfillService.backfill());
    }

    @Override
    public ResponseEntity<InitiativeRuleReconciliationService.Summary> reconcile() {
        return ResponseEntity.ok(reconciliationService.reconcile());
    }
}
