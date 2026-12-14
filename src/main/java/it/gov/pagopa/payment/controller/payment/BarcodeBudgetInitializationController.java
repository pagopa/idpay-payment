package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.dto.BarcodeBudgetInitializationRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;

@RequestMapping("/idpay/internal/payment/bar-code/budgets")
public interface BarcodeBudgetInitializationController {

    @PostMapping("/initialize")
    ResponseEntity<Void> initialize(@Valid @RequestBody BarcodeBudgetInitializationRequest request);
}
