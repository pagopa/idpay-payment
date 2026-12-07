package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.dto.BarcodeBudgetInitializationRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;

@RequestMapping("/idpay/internal/payment/bar-code/budgets")
public interface BarcodeBudgetInitializationController {

    String WALLET_TOKEN_HEADER = "X-Wallet-Budget-Token";

    @PostMapping("/initialize")
    ResponseEntity<Void> initialize(
            @RequestHeader(value = WALLET_TOKEN_HEADER, required = false) String token,
            @Valid @RequestBody BarcodeBudgetInitializationRequest request);
}
