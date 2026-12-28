package it.gov.pagopa.payment.service.payment.common;

import it.gov.pagopa.payment.connector.rest.merchant.MerchantConnector;
import it.gov.pagopa.payment.connector.rest.merchant.dto.MerchantDetailDTO;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.dto.qrcode.TransactionCreationRequest;
import it.gov.pagopa.payment.dto.qrcode.TransactionResponse;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.InitiativeInvalidException;
import it.gov.pagopa.payment.exception.custom.InitiativeNotfoundException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.model.InitiativeRuleDocument;
import it.gov.pagopa.payment.service.initiativerule.InitiativeRuleRepository;
import it.gov.pagopa.payment.service.payment.TransactionService;
import it.gov.pagopa.payment.utils.AuditUtilities;
import it.gov.pagopa.payment.utils.Utilities;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;

@Slf4j
@Service("commonCreate")
public class CommonCreationServiceImpl {

  static final String CREATE_TRANSACTION = "CREATE_TRANSACTION";

  private final InitiativeRuleRepository initiativeRuleRepository;
  protected final AuditUtilities auditUtilities;
  private final MerchantConnector merchantConnector;
  private final TransactionService transactionService;
  private final TransactionMapper transactionMapper;

  public CommonCreationServiceImpl(
          InitiativeRuleRepository initiativeRuleRepository,
          AuditUtilities auditUtilities,
          MerchantConnector merchantConnector,
          TransactionService transactionService,
          TransactionMapper transactionMapper) {
    this.initiativeRuleRepository = initiativeRuleRepository;
    this.auditUtilities = auditUtilities;
    this.merchantConnector = merchantConnector;
    this.transactionService = transactionService;
    this.transactionMapper = transactionMapper;
  }

  public TransactionResponse createTransaction(
          TransactionCreationRequest trxCreationRequest,
          String channel,
          String merchantId,
          String acquirerId,
          String idTrxIssuer) {

    LocalDate today = LocalDate.now(ZoneId.of("Europe/Rome"));
    try {
      if (trxCreationRequest.getAmountCents() <= 0L) {
        log.info("[{}] Cannot create transaction with invalid amount: [{}]", getFlow(), trxCreationRequest.getAmountCents());
        throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "Cannot create transaction with invalid amount: %s".formatted(trxCreationRequest.getAmountCents()));
      }

      InitiativeRuleDocument initiative =
              initiativeRuleRepository.findById(trxCreationRequest.getInitiativeId()).orElse(null);

      requireInitiative(trxCreationRequest.getInitiativeId(), initiative, getFlow());

      checkInitiativeValidPeriod(today, initiative, getFlow());

      MerchantDetailDTO merchantDetail = merchantConnector.merchantDetail(merchantId, trxCreationRequest.getInitiativeId());

      Transaction transaction = transactionMapper.
              transactionCreationRequestToTransaction(
                      trxCreationRequest, channel, merchantId, acquirerId, merchantDetail, idTrxIssuer);
      transactionService.generateTrxCodeAndSave(transaction, getFlow());

      logCreatedTransaction(transaction.getInitiativeId(), transaction.getId(), transaction.getTrxCode(), merchantId);

      return transactionMapper.transactionToTransactionResponse(transaction);
    } catch (RuntimeException e) {
      logErrorCreatedTransaction(trxCreationRequest.getInitiativeId(), merchantId);
      throw e;
    }
  }

  /**
   * The projection only projects representable DISCOUNT initiatives (REFUND and non-representable
   * ones are rejected or removed at publish time), so a present document is DISCOUNT by
   * construction; a missing document means the initiative is unknown or not projected by Payment.
   */
  public static void requireInitiative(String initiativeId, InitiativeRuleDocument initiative, String flowName) {
    if (initiative == null) {
      log.info(
              "[{}] Cannot find initiative with ID: [{}]",
              flowName,
              Utilities.sanitizeString(initiativeId));
      throw new InitiativeNotfoundException("Cannot find initiative with id [%s]".formatted(initiativeId));
    }
  }

  public static void checkInitiativeValidPeriod(LocalDate today, InitiativeRuleDocument initiative, String flowName) {
    if (initiative != null && (today.isBefore(initiative.getStartDate()) || today.isAfter(initiative.getEndDate()))) {
      log.info("[{}] Cannot create transaction out of valid period. Initiative startDate: [{}] endDate: [{}]",
              flowName,
              initiative.getStartDate(), initiative.getEndDate());
      throw new InitiativeInvalidException("Cannot create transaction out of valid period. Initiative startDate: %s endDate: %s"
              .formatted(initiative.getStartDate(), initiative.getEndDate()));
    }
  }

  protected String getFlow() {
    return CREATE_TRANSACTION;
  }

  protected void logCreatedTransaction(String initiativeId, String id, String trxCode, String merchantId) {
    auditUtilities.logCreatedTransaction(initiativeId, id, trxCode, merchantId);
  }

  protected  void logErrorCreatedTransaction(String initiativeId, String merchantId){
    auditUtilities.logErrorCreatedTransaction(initiativeId, merchantId);
  }
}