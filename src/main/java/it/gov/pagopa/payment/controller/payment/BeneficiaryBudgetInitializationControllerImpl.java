package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.common.web.dto.ErrorDTO;
import it.gov.pagopa.common.web.exception.ClientExceptionWithBody;
import it.gov.pagopa.common.web.exception.ErrorManager;
import it.gov.pagopa.payment.dto.BeneficiaryBudgetInitializationRequest;
import it.gov.pagopa.payment.service.payment.budget.BeneficiaryBudgetInitializationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;

import static it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST;

@RestController
public class BeneficiaryBudgetInitializationControllerImpl implements BeneficiaryBudgetInitializationController {

    private final BeneficiaryBudgetInitializationService service;

    public BeneficiaryBudgetInitializationControllerImpl(BeneficiaryBudgetInitializationService service) {
        this.service = service;
    }

    @Override
    public ResponseEntity<Void> initialize(BeneficiaryBudgetInitializationRequest request) {
        var cents = request.beneficiaryBudgetCents();
        if (!cents.isIntegralNumber() || !cents.canConvertToLong() || cents.longValue() < 0) {
            throw new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST,
                    "beneficiaryBudgetCents must be a nonnegative 64-bit integer");
        }
        if (request.onboardingAttemptAt() == null) {
            service.initialize(request.initiativeId(), request.userId(), request.familyId(), cents.longValue());
        } else {
            service.initialize(request.initiativeId(), request.userId(), request.familyId(), cents.longValue(), request.onboardingAttemptAt());
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorDTO> handleMalformedBody(HttpServletRequest request) {
        var error = new ClientExceptionWithBody(HttpStatus.BAD_REQUEST, PAYMENT_INVALID_REQUEST,
                "Invalid beneficiary budget initialization request body");
        ErrorManager.logClientException(error, request);
        return ResponseEntity.badRequest().body(new ErrorDTO(error.getCode(), error.getMessage()));
    }
}
