package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.dto.BeneficiaryBudgetInitializationRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;

@RequestMapping("/idpay/internal/payment/beneficiary-budgets")
public interface BeneficiaryBudgetInitializationController {

    @PostMapping
    ResponseEntity<Void> initialize(@Valid @RequestBody BeneficiaryBudgetInitializationRequest request);
}
