package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleBackfillService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InitiativeRuleOpsControllerImpl implements InitiativeRuleOpsController {

    private final InitiativeRuleBackfillService backfillService;

    public InitiativeRuleOpsControllerImpl(InitiativeRuleBackfillService backfillService) {
        this.backfillService = backfillService;
    }

    @Override
    public ResponseEntity<InitiativeRuleBackfillService.Summary> backfill() {
        return ResponseEntity.ok(backfillService.backfill());
    }
}