package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.payment.dto.qrcode.SyncTrxStatusDTO;
import it.gov.pagopa.payment.dto.qrcode.TransactionCreationRequest;
import it.gov.pagopa.payment.dto.qrcode.TransactionResponse;
import it.gov.pagopa.payment.enums.ReversalType;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import static it.gov.pagopa.payment.constants.PaymentConstants.*;

@RequestMapping("/idpay/payment")
public interface CommonPaymentController {
    @PostMapping("/")
    @ResponseStatus(code = HttpStatus.CREATED)
    TransactionResponse createTransaction(
            @RequestBody @Valid TransactionCreationRequest trxCreationRequest,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("x-acquirer-id") String acquirerId,
            @RequestHeader("x-apim-request-id") String idTrxIssuer);

    @PutMapping("/{transactionId}/confirm")
    TransactionResponse confirmPayment(
            @PathVariable("transactionId") String trxId,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("x-acquirer-id") String acquirerId);

    @DeleteMapping("/initiatives/{initiativeId}/transactions/{transactionId}")
    @ResponseStatus(code = HttpStatus.OK)
    void cancelTransaction(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("transactionId") String transactionId,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("x-acquirer-id") String acquirerId,
            @RequestHeader("x-point-of-sale-id") String pointOfSaleId);

    @DeleteMapping("/pendingTransactions")
    @ResponseStatus(code = HttpStatus.OK)
    void cancelPendingTransactions();

    @DeleteMapping("/deleteLapsedTransaction/{initiativeId}")
    @ResponseStatus(code = HttpStatus.OK)
    void deleteLapsedTransaction(@PathVariable("initiativeId")String initiativeId);

    @PostMapping("/initiatives/{initiativeId}/transactions/{transactionId}/reversal")
    ResponseEntity<Void> reversalTransaction(
        @PathVariable("initiativeId") String initiativeId,
        @PathVariable("transactionId") String transactionId,
        @RequestHeader("x-merchant-id") String merchantId,
        @RequestHeader("Authorization") String authorization,
        @RequestPart("file") MultipartFile file,
        @RequestPart(value = "docNumber", required = false) String docNumber
    );

    @PostMapping(
            value = "/initiatives/{initiativeId}/transactions/{transactionId}/reversal",
            headers = API_VERSION_HEADER + "=" + REVERSAL_TRANSACTION_V2)
    ResponseEntity<Void> reversalTransactionV2(
            @PathVariable("initiativeId") String initiativeId,
            @PathVariable("transactionId") String transactionId,
            @RequestHeader("x-merchant-id") String merchantId,
            @RequestHeader("Authorization") String authorization,
            @RequestPart(value = "file", required = false) MultipartFile file,
            @RequestPart(value = "docNumber", required = false) String docNumber,
            @RequestParam("reversalAmountCents") Long reversalAmountCents,
            @RequestParam(value = "reversalType", required = false) ReversalType reversalType
    );

    @PostMapping("/initiatives/{initiativeId}/transactions/{transactionId}/invoice")
    ResponseEntity<Void> invoiceTransaction(
        @PathVariable("initiativeId") String initiativeId,
        @PathVariable("transactionId") String transactionId,
        @RequestHeader("x-merchant-id") String merchantId,
        @RequestHeader("Authorization") String authorization,
        @RequestPart("file") MultipartFile file,
        @RequestPart(value = "docNumber", required = false) String docNumber
    );

    @GetMapping("/{transactionId}/status")
    @ResponseStatus(code = HttpStatus.OK)
    SyncTrxStatusDTO getStatusTransaction(@PathVariable("transactionId") String transactionId,
                                          @RequestHeader("x-merchant-id") String merchantId);

    @PutMapping("/force-expiration/confirm/{initiativeId}")
    Long forceConfirmTrxExpiration(@PathVariable("initiativeId") String initiativeId);

    @PutMapping("/force-expiration/authorization/{initiativeId}")
    Long forceAuthorizationTrxExpiration(@PathVariable("initiativeId") String initiativeId);

}
