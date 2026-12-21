package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.common.performancelogger.PerformanceLog;
import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentRequestDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResponseDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResultDTO;
import it.gov.pagopa.payment.dto.ReportDTO;
import it.gov.pagopa.payment.dto.ReportDTOWithTrxCode;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.dto.barcode.StandardBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.enums.BarcodeRetrieveMode;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.service.payment.BarCodePaymentService;
import it.gov.pagopa.payment.service.pdf.PdfService;
import it.gov.pagopa.payment.service.performancelogger.AuthPaymentDTOPerfLoggerPayloadBuilder;
import it.gov.pagopa.payment.service.performancelogger.PreviewPaymentResponseV2DTOPerfLoggerPayloadBuilder;
import it.gov.pagopa.payment.service.performancelogger.TransactionBarCodeResponsePerfLoggerPayloadBuilder;
import it.gov.pagopa.payment.utils.Utilities;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import static it.gov.pagopa.payment.constants.PaymentConstants.BARCODE_CREATION_V2;
import static it.gov.pagopa.payment.constants.PaymentConstants.BARCODE_RETRIEVE_V1;
import static it.gov.pagopa.payment.constants.PaymentConstants.BARCODE_RETRIEVE_V2;
import static it.gov.pagopa.payment.constants.PaymentConstants.PREVIEW_PAYMENT_V2;
import static it.gov.pagopa.payment.constants.PaymentConstants.PREVIEW_PAYMENT_V3;
import static it.gov.pagopa.payment.utils.Utilities.sanitizeString;

@Slf4j
@RestController
public class BarCodePaymentControllerImpl implements BarCodePaymentController {

    private final BarCodePaymentService barCodePaymentService;
    private final PdfService pdfService;

    public BarCodePaymentControllerImpl(BarCodePaymentService barCodePaymentService, PdfService pdfService) {
        this.barCodePaymentService = barCodePaymentService;
        this.pdfService = pdfService;
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_CREATE_TRANSACTION",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    public TransactionBarCodeResponse createTransaction(TransactionBarCodeCreationRequest request, String userId, String apiVersion) {
        if (apiVersion != null) {
            validateBarcodeCreationVersion(apiVersion, "v1");
        }
        log.info("[BAR_CODE_CREATE_TRANSACTION] The user {} is creating a transaction", Utilities.sanitizeString(userId));
        return barCodePaymentService.createLegacyTransaction(request, userId);
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_CREATE_TRANSACTION",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    public TransactionBarCodeResponse createTransactionV2(StandardBarCodeCreationRequest request, String userId, String apiVersion) {
        validateBarcodeCreationVersion(apiVersion, BARCODE_CREATION_V2);
        log.info("[BAR_CODE_CREATE_TRANSACTION] The user {} is creating a transaction", Utilities.sanitizeString(userId));
        return barCodePaymentService.createTransaction(
                new TransactionBarCodeCreationRequest(request.initiativeId(), request.voucherAmountCents()), userId);
    }

    private static void validateBarcodeCreationVersion(String apiVersion, String supportedVersion) {
        if (!supportedVersion.equals(apiVersion)) {
            throw new TransactionInvalidException(PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST, "Unsupported X-API-Version for barcode creation");
        }
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_AUTHORIZE_TRANSACTION",
            payloadBuilderBeanClass = AuthPaymentDTOPerfLoggerPayloadBuilder.class)
    public AuthPaymentDTO authPayment(String initiativeId, String trxCode, AuthBarCodePaymentDTO authBarCodePaymentDTO, String merchantId, String pointOfSaleId, String acquirerId) {
        log.info("[BAR_CODE_AUTHORIZE_TRANSACTION] The merchant {} is authorizing the transaction having trxCode {}",
                Utilities.sanitizeString(merchantId), Utilities.sanitizeString(trxCode));
        return barCodePaymentService.authPayment(initiativeId, trxCode, authBarCodePaymentDTO, merchantId, pointOfSaleId, acquirerId);
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_PREVIEW_PAYMENT",
            payloadBuilderBeanClass = PreviewPaymentResponseV2DTOPerfLoggerPayloadBuilder.class)
    public PreviewPaymentResponseDTO previewPayment(
            String initiativeId,
            String trxCode,
            PreviewPaymentRequestDTO previewPaymentRequestDTO,
            String apiVersion) {
        if (apiVersion != null && !PREVIEW_PAYMENT_V2.equals(apiVersion)) {
            throw new TransactionInvalidException(
                    PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST,
                    "Unsupported X-API-Version for preview payment");
        }
        return previewPayment(initiativeId, trxCode, previewPaymentRequestDTO, false);
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_PREVIEW_PAYMENT",
            payloadBuilderBeanClass = PreviewPaymentResponseV2DTOPerfLoggerPayloadBuilder.class)
    public PreviewPaymentResponseDTO previewPaymentV3(
            String initiativeId,
            String trxCode,
            PreviewPaymentRequestDTO previewPaymentRequestDTO,
            String apiVersion) {
        if (!PREVIEW_PAYMENT_V3.equals(apiVersion)) {
            throw new TransactionInvalidException(
                    PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST,
                    "Unsupported X-API-Version for preview payment");
        }
        return previewPayment(initiativeId, trxCode, previewPaymentRequestDTO, true);
    }

    private PreviewPaymentResponseDTO previewPayment(
            String initiativeId,
            String trxCode,
            PreviewPaymentRequestDTO previewPaymentRequestDTO,
            boolean includeTrxEndDate) {
        final String sanitizedInitiativeId = sanitizeString(initiativeId);
        final String sanitizedTrxCode = sanitizeString(trxCode);
        final long amountCents = validatePreviewAmount(previewPaymentRequestDTO.getAmountCents());
        PreviewPaymentResultDTO previewPaymentResult = barCodePaymentService.previewPayment(
                sanitizedInitiativeId, sanitizedTrxCode, previewPaymentRequestDTO.getAdditionalProperties(), amountCents);
        return mapPreviewPayment(previewPaymentResult, includeTrxEndDate);
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_RETRIEVE_PAYMENT",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    public TransactionBarCodeResponse retrievePayment(String initiativeId, String userId, String apiVersion) {
        if (apiVersion != null) {
            validateBarcodeRetrieveVersion(apiVersion, BARCODE_RETRIEVE_V1);
        }
        return barCodePaymentService.findOldestNotAuthorized(userId, initiativeId);
    }

    @Override
    @PerformanceLog(
            value = "BAR_CODE_RETRIEVE_PAYMENT",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    public TransactionBarCodeResponse retrievePaymentV2(String initiativeId, String userId, String apiVersion, String mode) {
        validateBarcodeRetrieveVersion(apiVersion, BARCODE_RETRIEVE_V2);
        String retrieveMode = mode != null ? mode : BarcodeRetrieveMode.OLDEST.name();
        return barCodePaymentService.findNotAuthorized(userId, initiativeId, retrieveMode);
    }

    private static void validateBarcodeRetrieveVersion(String apiVersion, String supportedVersion) {
        if (!supportedVersion.equals(apiVersion)) {
            throw new TransactionInvalidException(
                    PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST,
                    "Unsupported X-API-Version for barcode retrieve");
        }
    }


    @Override
    @PerformanceLog(
            value = "BAR_CODE_CAPTURE_PAYMENT",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    public TransactionBarCodeResponse capturePayment(String initiativeId, String trxCode, String merchantId, String pointOfSaleId, String acquirerId) {
        log.info(
                "[CAPTURE_PAYMENT] The merchant {} through acquirer {} is capture the transaction {} at POS {} for initiative {}",
                Utilities.sanitizeString(merchantId),
                Utilities.sanitizeString(acquirerId),
                Utilities.sanitizeString(trxCode),
                Utilities.sanitizeString(pointOfSaleId),
                Utilities.sanitizeString(initiativeId)
        );
        return barCodePaymentService.capturePayment(initiativeId, trxCode, merchantId, pointOfSaleId, acquirerId);
    }

    @PerformanceLog(
            value = "BAR_CODE_CREATE_EXTENDED_TRANSACTION",
            payloadBuilderBeanClass = TransactionBarCodeResponsePerfLoggerPayloadBuilder.class)
    @Override
    public TransactionBarCodeResponse createExtendedTransaction(TransactionBarCodeCreationRequest trxBarCodeCreationRequest, String userId) {
        log.info("[BAR_CODE_CREATE_EXTENDED_TRANSACTION] The user {} is creating a transaction", Utilities.sanitizeString(userId));
        return barCodePaymentService.createExtendedTransaction(trxBarCodeCreationRequest, userId);
    }

    @PerformanceLog(
            value = "BAR_CODE_PDF")
    @Override
    public ResponseEntity<ReportDTO> downloadBarcode(
            String initiativeId,
            String trxCode,
            String userId,
            String username,
            String fiscalCode) {

        ReportDTO reportDTO = pdfService.create(initiativeId, trxCode, userId, username, fiscalCode);

        ContentDisposition cd = ContentDisposition
                .inline()
                .filename("barcode_" + trxCode + ".pdf", StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(reportDTO);
    }

    @PerformanceLog(
            value = "BAR_CODE_PREVIEW_PDF")
    @Override
    public ResponseEntity<ReportDTOWithTrxCode> downloadPreviewBarcode(
            String initiativeId,
            String transactionId) {

        ReportDTOWithTrxCode reportDTO = pdfService.createPreauthPdf(initiativeId, transactionId);

        ContentDisposition cd = ContentDisposition
                .inline()
                .filename(reportDTO.getTrxCode() + "_preautorizzazione.pdf", StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(reportDTO);
    }

    private long validatePreviewAmount(BigDecimal amountCents) {
        final long previewAmountCents = amountCents.longValue();
        if (previewAmountCents < 0L) {
            log.info("[PREVIEW_TRANSACTION] Cannot preview transaction with negative amountCents: {}", previewAmountCents);
            throw new TransactionInvalidException(PaymentConstants.ExceptionCode.REWARD_NOT_VALID,
                    "Cannot preview transaction with negative amountCents [%s]".formatted(previewAmountCents));
        }
        return previewAmountCents;
    }


    private PreviewPaymentResponseDTO mapPreviewPayment(
            PreviewPaymentResultDTO previewPaymentResult,
            boolean includeTrxEndDate) {
        return PreviewPaymentResponseDTO.builder()
                .trxCode(previewPaymentResult.getTrxCode())
                .trxDate(previewPaymentResult.getTrxDate())
                .trxEndDate(includeTrxEndDate ? previewPaymentResult.getTrxEndDate() : null)
                .status(previewPaymentResult.getStatus())
                .originalAmountCents(previewPaymentResult.getOriginalAmountCents())
                .rewardCents(previewPaymentResult.getRewardCents())
                .residualAmountCents(previewPaymentResult.getResidualAmountCents())
                .userId(previewPaymentResult.getUserId())
                .additionalProperties(previewPaymentResult.getAdditionalProperties())
                .extendedAuthorization(previewPaymentResult.isExtendedAuthorization())
                .build();
    }
}
