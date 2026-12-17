package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentRequestDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResponseDTO;
import it.gov.pagopa.payment.dto.ReportDTO;
import it.gov.pagopa.payment.dto.ReportDTOWithTrxCode;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.dto.barcode.StandardBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import static it.gov.pagopa.payment.constants.PaymentConstants.API_VERSION_HEADER;
import static it.gov.pagopa.payment.constants.PaymentConstants.BARCODE_CREATION_V2;
import static it.gov.pagopa.payment.constants.PaymentConstants.BARCODE_RETRIEVE_V2;
import static it.gov.pagopa.payment.constants.PaymentConstants.PREVIEW_PAYMENT_V3;

@RequestMapping("/idpay/payment")
public interface BarCodePaymentController {

    @PostMapping("/bar-code")
    @ResponseStatus(code = HttpStatus.CREATED)
    TransactionBarCodeResponse createTransaction(
            @RequestBody @Valid TransactionBarCodeCreationRequest request,
            @RequestHeader("x-user-id") String userId,
            @RequestHeader(value = API_VERSION_HEADER, required = false) String apiVersion
    );

    @PostMapping(value = "/bar-code", headers = API_VERSION_HEADER + "=" + BARCODE_CREATION_V2)
    @ResponseStatus(code = HttpStatus.CREATED)
    TransactionBarCodeResponse createTransactionV2(
            @RequestBody @Valid StandardBarCodeCreationRequest request,
            @RequestHeader("x-user-id") String userId,
            @RequestHeader(API_VERSION_HEADER) String apiVersion
    );

    @PutMapping("/initiatives/{initiativeId}/bar-code/{trxCode}/authorize")
    @ResponseStatus(code = HttpStatus.OK)
    AuthPaymentDTO authPayment(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("trxCode") String trxCode,
            @RequestBody @Valid AuthBarCodePaymentDTO authBarCodePaymentDTO,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("x-point-of-sale-id") String pointOfSaleId,
            @RequestHeader("x-acquirer-id") String acquirerId
    );


    @PutMapping(value = "/initiatives/{initiativeId}/bar-code/{trxCode}/preview")
    @ResponseStatus(code = HttpStatus.OK)
    PreviewPaymentResponseDTO previewPayment(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("trxCode") String trxCode,
            @RequestBody @Valid PreviewPaymentRequestDTO previewPaymentRequestDTO,
            @RequestHeader(value = API_VERSION_HEADER, required = false) String apiVersion
    );

    @PutMapping(value = "/initiatives/{initiativeId}/bar-code/{trxCode}/preview", headers = API_VERSION_HEADER + "=" + PREVIEW_PAYMENT_V3)
    @ResponseStatus(code = HttpStatus.OK)
    PreviewPaymentResponseDTO previewPaymentV3(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("trxCode") String trxCode,
            @RequestBody @Valid PreviewPaymentRequestDTO previewPaymentRequestDTO,
            @RequestHeader(API_VERSION_HEADER) String apiVersion
    );

    @GetMapping("/initiatives/{initiativeId}/bar-code")
    @ResponseStatus(code = HttpStatus.OK)
    TransactionBarCodeResponse retrievePayment(
            @PathVariable("initiativeId") String initiativeId,
            @RequestHeader("x-user-id") String userId,
            @RequestHeader(value = API_VERSION_HEADER, required = false) String apiVersion
    );

    @GetMapping(value = "/initiatives/{initiativeId}/bar-code", headers = API_VERSION_HEADER + "=" + BARCODE_RETRIEVE_V2)
    @ResponseStatus(code = HttpStatus.OK)
    TransactionBarCodeResponse retrievePaymentV2(
            @PathVariable("initiativeId") String initiativeId,
            @RequestHeader("x-user-id") String userId,
            @RequestHeader(API_VERSION_HEADER) String apiVersion,
            @Parameter(schema = @Schema(type = "string", allowableValues = {"OLDEST", "LATEST"}, defaultValue = "OLDEST"))
            @RequestParam(value = "mode", required = false) String mode
    );

    @PutMapping("/initiatives/{initiativeId}/bar-code/{trxCode}/capture")
    TransactionBarCodeResponse capturePayment(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("trxCode") String trxCode,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("x-point-of-sale-id") String pointOfSaleId,
            @RequestHeader("x-acquirer-id") String acquirerId);

    @PostMapping("/bar-code/extended")
    @ResponseStatus(code = HttpStatus.CREATED)
    TransactionBarCodeResponse createExtendedTransaction(
            @RequestBody @Valid TransactionBarCodeCreationRequest trxBarCodeCreationRequest,
            @RequestHeader("x-user-id") String userId
    );

    @GetMapping(value = "/initiatives/{initiativeId}/bar-code/{trxCode}/pdf")
    @ResponseStatus(code = HttpStatus.OK)
    ResponseEntity<ReportDTO> downloadBarcode(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("trxCode") String trxCode,
            @RequestHeader("x-user-id") String userId,
            @RequestHeader("X-Username") String username,
            @RequestHeader("X-Fiscal-Code") String fiscalCode
    );

    @GetMapping(value = "/initiatives/{initiativeId}/transactions/{transactionId}/preview-pdf")
    @ResponseStatus(code = HttpStatus.OK)
    ResponseEntity<ReportDTOWithTrxCode> downloadPreviewBarcode(
        @PathVariable("initiativeId") String initiativeId,
        @PathVariable("transactionId") String transactionId
    );
}
