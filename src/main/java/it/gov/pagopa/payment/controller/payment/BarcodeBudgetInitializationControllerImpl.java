package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.common.web.dto.ErrorDTO;
import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.common.web.exception.ErrorManager;
import it.gov.pagopa.payment.dto.BarcodeBudgetInitializationRequest;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeBudgetInitializationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;

@RestController
@ConditionalOnProperty(name = "app.bar-code.budget-ownership.enabled", havingValue = "true")
public class BarcodeBudgetInitializationControllerImpl implements BarcodeBudgetInitializationController {

    private final BarcodeBudgetInitializationService service;
    private final byte[] walletToken;

    public BarcodeBudgetInitializationControllerImpl(
            BarcodeBudgetInitializationService service,
            @Value("${app.bar-code.budget-initialization.wallet-token:}") String walletToken) {
        if (!walletToken.matches("[A-Za-z0-9_-]{43,}")) {
            throw new IllegalArgumentException("Barcode budget initialization requires a dedicated Wallet token");
        }
        this.service = service;
        this.walletToken = walletToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public ResponseEntity<Void> initialize(String token, BarcodeBudgetInitializationRequest request) {
        if (token == null || !MessageDigest.isEqual(walletToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ClientExceptionWithBody(HttpStatus.FORBIDDEN, "PAYMENT_BARCODE_BUDGET_CALLER_FORBIDDEN",
                    "Wallet budget credential is missing or invalid");
        }
        var cents = request.beneficiaryBudgetCents();
        if (!cents.isIntegralNumber() || !cents.canConvertToLong() || cents.longValue() < 0) {
            throw new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST,
                    "beneficiaryBudgetCents must be a nonnegative 64-bit integer");
        }
        service.initialize(request.initiativeId(), request.userId(), request.familyId(), cents.longValue());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorDTO> handleMalformedBody(HttpServletRequest request) {
        var error = new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST,
                "Invalid barcode budget initialization request body");
        ErrorManager.logClientException(error, request);
        return ResponseEntity.badRequest().body(new ErrorDTO(error.getCode(), error.getMessage()));
    }
}
