package it.gov.pagopa.payment.service.payment;

import it.gov.pagopa.payment.constants.PaymentConstants;
import it.gov.pagopa.payment.dto.AuthPaymentDTO;
import it.gov.pagopa.payment.dto.PreviewPaymentResultDTO;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.enums.BarcodeRetrieveMode;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.service.payment.barcode.BarCodeAuthPaymentService;
import it.gov.pagopa.payment.service.payment.barcode.BarCodeCaptureService;
import it.gov.pagopa.payment.service.payment.barcode.BarCodeCreationService;
import it.gov.pagopa.payment.service.payment.barcode.RetrieveActiveBarcode;
import it.gov.pagopa.payment.utils.RewardConstants;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class BarCodePaymentServiceImpl implements BarCodePaymentService {
    private final BarCodeCreationService barCodeCreationService;
    private final BarCodeCaptureService barCodeCaptureService;
    private final BarCodeAuthPaymentService barCodeAuthPaymentService;
    private final RetrieveActiveBarcode retrieveActiveBarcode;

    public BarCodePaymentServiceImpl(BarCodeCreationService barCodeCreationService,
                                     BarCodeCaptureService barCodeCaptureService,
                                     BarCodeAuthPaymentService barCodeAuthPaymentService,
                                     RetrieveActiveBarcode retrieveActiveBarcode) {
        this.barCodeCreationService = barCodeCreationService;
        this.barCodeCaptureService = barCodeCaptureService;
        this.barCodeAuthPaymentService = barCodeAuthPaymentService;
        this.retrieveActiveBarcode = retrieveActiveBarcode;
    }

    @Override
    public TransactionBarCodeResponse createTransaction(TransactionBarCodeCreationRequest trxBRCodeCreationRequest, String userId) {
        return barCodeCreationService.createTransaction(
                trxBRCodeCreationRequest,
                RewardConstants.TRX_CHANNEL_BARCODE,
                userId);
    }

    @Override
    public TransactionBarCodeResponse createLegacyTransaction(TransactionBarCodeCreationRequest request, String userId) {
        return barCodeCreationService.createLegacyTransaction(request, RewardConstants.TRX_CHANNEL_BARCODE, userId);
    }

    @Override
    public AuthPaymentDTO authPayment(String initiativeId, String trxCode, AuthBarCodePaymentDTO authBarCodePaymentDTO, String merchantId, String pointOfSaleId, String acquirerId) {
        return barCodeAuthPaymentService.authPayment(initiativeId, trxCode, authBarCodePaymentDTO, merchantId, pointOfSaleId, acquirerId);
    }

    @Override
    public PreviewPaymentResultDTO previewPayment(String initiativeId, String trxCode, Map<String, String> additionalProperties, Long amountCents) {
        return barCodeAuthPaymentService.previewPayment(initiativeId, trxCode, additionalProperties, amountCents);
    }


    @Override
    public TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId) {
        return retrieveActiveBarcode.findOldestNotAuthorized(userId, initiativeId);
    }

    @Override
    public TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, String mode) {
        BarcodeRetrieveMode retrieveMode = BarcodeRetrieveMode.fromValue(mode)
                .orElseThrow(() -> new TransactionInvalidException(
                        PaymentConstants.ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Unsupported mode parameter for barcode retrieve"));
        return retrieveActiveBarcode.findNotAuthorized(userId, initiativeId, retrieveMode);
    }

    @Override
    public TransactionBarCodeResponse capturePayment(String initiativeId, String trxCode, String merchantId, String pointOfSaleId, String acquirerId) {
        return barCodeCaptureService.capturePayment(initiativeId, trxCode, merchantId, pointOfSaleId, acquirerId);
    }

    @Override
    public TransactionBarCodeResponse retriveActiveVoucher(String intiativeId, String trxCode, String userId) {
        return barCodeCaptureService.retriveVoucher(intiativeId, trxCode, userId);
    }

    @Override
    public TransactionBarCodeResponse createExtendedTransaction(TransactionBarCodeCreationRequest trxBRCodeCreationRequest, String userId) {
        return barCodeCreationService.createExtendedTransaction(
                trxBRCodeCreationRequest,
                RewardConstants.TRX_CHANNEL_BARCODE,
                userId);
    }
}
