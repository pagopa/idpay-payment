package it.gov.pagopa.payment.constants;

public class PaymentConstants {

  public static final String OPERATION_TYPE_CHARGE = "00";
  public static final String OPERATION_TYPE_REFUND = "01";
  public static final String CURRENCY_EUR = "EUR";
  public static final String AUTH_PAYMENT = "AUTH_PAYMENT";

  public static final String WALLET_STATUS_SUSPENDED = "SUSPENDED";
  public static final String WALLET_STATUS_UNSUBSCRIBED = "UNSUBSCRIBED";
  public static final String PAYMENT_AUTHORIZATION_TIMEOUT = "PAYMENT_AUTHORIZATION_TIMEOUT";
  public static final String TIMEOUT_PAYMENT = "TIMEOUT_PAYMENT";
  public static final String MESSAGE_TOPIC = "MESSAGE_TOPIC";
  public static final String TRANSACTION_REVISION_HEADER = "X-Transaction-Revision";
  public static final String API_VERSION_HEADER = "X-API-Version";
  public static final String POINT_OF_SALE_TRANSACTIONS_V1 = "v1";
  public static final String POINT_OF_SALE_TRANSACTIONS_V2 = "v2";
  public static final String BARCODE_CREATION_V2 = "v2";
  public static final String BARCODE_RETRIEVE_V1 = "v1";
  public static final String BARCODE_RETRIEVE_V2 = "v2";
  public static final String REVERSAL_TRANSACTION_V2 = "v2";
  public static final String PREVIEW_PAYMENT_V2 = "2";
  public static final String PREVIEW_PAYMENT_V3 = "3";
  public static final String REWARD_CALCULATOR_TRX_ALREADY_AUTHORIZED = "REWARD_CALCULATOR_TRX_ALREADY_AUTHORIZED";
  public static final String REWARD_CALCULATOR_TRX_ALREADY_CANCELLED = "REWARD_CALCULATOR_TRX_ALREADY_CANCELLED";

  public static final String DELETE_LAPSED_TRANSACTION = "DELETE_LAPSED_TRANSACTION";
  public static final String LAPSED = "LAPSED_";

  public static final class ExceptionCode {

    public static final String STATUS_NOT_ALLOWED = "STATUS_NOT_ALLOWED";
    public static final String TRANSACTION_NOT_FOUND = "TRANSACTION_NOT_FOUND";
    public static final String TRANSACTION_INVALID_REQUEST = "TRANSACTION_INVALID_REQUEST";
    public static final String TRANSACTIONS_MISSING_MANDATORY_FILTERS = "TRANSACTIONS_MISSING_MANDATORY_FILTERS";

    public static final String TRX_ADDITIONAL_PROPERTIES_NOT_EXIST = "PAYMENT_ADDITIONAL_PROPERTIES_IS_NULL_OR_EMPTY";
    public static final String TRX_NOT_FOUND_OR_EXPIRED = "PAYMENT_NOT_FOUND_OR_EXPIRED";
    public static final String TRX_USER_NOT_ASSOCIATED = "PAYMENT_USER_NOT_ASSOCIATED";
    public static final String TRX_ALREADY_ASSIGNED = "PAYMENT_ALREADY_ASSIGNED";
    public static final String USER_UNSUBSCRIBED = "PAYMENT_USER_UNSUBSCRIBED";
    public static final String TRX_ALREADY_AUTHORIZED = "PAYMENT_ALREADY_AUTHORIZED";
    public static final String TRX_ALREADY_CANCELLED = "PAYMENT_ALREADY_CANCELLED";
    public static final String TRX_STATUS_NOT_VALID = "PAYMENT_STATUS_NOT_VALID";
    public static final String TRX_TOO_RECENT = "PAYMENT_TOO_RECENT";
    public static final String TRX_OPERATION_NOT_ALLOWED = "PAYMENT_NOT_ALLOWED_FOR_TRX_STATUS";
    public static final String TRX_DELETE_NOT_ALLOWED = "PAYMENT_DELETE_NOT_ALLOWED_FOR_TRX_STATUS";
    public static final String TRX_UNRELATE_NOT_ALLOWED = "PAYMENT_UNRELATE_NOT_ALLOWED_FOR_TRX_STATUS";

    public static final String BUDGET_EXHAUSTED = "PAYMENT_BUDGET_EXHAUSTED";
    public static final String VOUCHER_AMOUNT_EXCEEDS_BALANCE = "PAYMENT_VOUCHER_AMOUNT_EXCEEDS_BALANCE";
    public static final String REJECTED = "PAYMENT_GENERIC_REJECTED";
    public static final String TOO_MANY_REQUESTS = "PAYMENT_TOO_MANY_REQUESTS";
    public static final String GENERIC_ERROR = "PAYMENT_GENERIC_ERROR";
    public static final String USER_SUSPENDED_ERROR = "PAYMENT_USER_SUSPENDED";
    public static final String INVALID_PIN = "PAYMENT_INVALID_PINBLOCK";
    public static final String USER_NOT_ONBOARDED = "PAYMENT_USER_NOT_ONBOARDED";
    public static final String AMOUNT_NOT_VALID = "PAYMENT_AMOUNT_NOT_VALID";
    public static final String INITIATIVE_NOT_FOUND = "PAYMENT_INITIATIVE_NOT_FOUND";
    public static final String INITIATIVE_NOT_DISCOUNT = "PAYMENT_INITIATIVE_NOT_DISCOUNT";
    public static final String INITIATIVE_INVALID_DATE = "PAYMENT_INITIATIVE_INVALID_DATE";
    public static final String PAYMENT_MERCHANT_NOT_ALLOWED = "PAYMENT_NOT_ALLOWED_MISMATCHED_MERCHANT";
    public static final String PAYMENT_POS_NOT_ALLOWED = "PAYMENT_NOT_ALLOWED_MISMATCHED_POS";
    public static final String PAYMENT_TRANSACTION_EXPIRED = "PAYMENT_TRANSACTION_EXPIRED";
    public static final String IDPAYCODE_NOT_FOUND = "PAYMENT_IDPAYCODE_NOT_FOUND";
    public static final String MERCHANT_NOT_ONBOARDED = "PAYMENT_MERCHANT_NOT_ONBOARDED";
    public static final String PRODUCT_NOT_FOUND = "PAYMENT_PRODUCT_NOT_FOUND";
    public static final String POINT_OF_SALE_NOT_FOUND = "PAYMENT_POINT_OF_SALE_NOT_FOUND";
    public static final String PRODUCT_NOT_VALID = "PAYMENT_PRODUCT_NOT_VALID";
    public static final String PAYMENT_INVALID_REQUEST = "PAYMENT_INVALID_REQUEST";
    public static final String PAYMENT_CANNOT_GUARANTEE_REWARD = "PAYMENT_CANNOT_GUARANTEE_REWARD";
    public static final String PAYMENT_TRANSACTION_VERSION_PENDING = "PAYMENT_TRANSACTION_VERSION_PENDING";
    public static final String REWARD_NOT_VALID = "REWARD_NOT_VALID";
    public static final String PDF_GENERIC_EXCEPTION = "PDF_GENERIC_EXCEPTION";
    public static final String INVALID_PRODUCT_CATEGORY = "INVALID_PRODUCT_CATEGORY";
    public static final String REWARD_BATCH_ELIGIBILITY_NOT_ALLOWED = "PAYMENT_REWARD_BATCH_ELIGIBILITY_NOT_ALLOWED";
    public static final String TRANSACTION_CONFLICT = "PAYMENT_TRANSACTION_CONFLICT";
    public static final String INVOICE_NOT_FOUND = "PAYMENT_INVOICE_NOT_FOUND";
    public static final String PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT =
            "PAYMENT_BENEFICIARY_BUDGET_INITIAL_AMOUNT_CONFLICT";
    public static final String PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE =
            "PAYMENT_BENEFICIARY_BUDGET_POLICY_UNAVAILABLE";
  }

  public static final class ExceptionMessage {
    public static final String TRANSACTION_MISSING_INVOICE_MESSAGE = "Invoice missing from transaction for which download was required";
    public static final String INVOICE_NOT_FOUND_MESSAGE = "Invoice document not found in storage";
    public static final String TRANSACTION_NOT_FOUND_MESSAGE = "Transaction not found with id: %s";
    public static final String TRANSACTIONS_MISSING_MANDATORY_FILTERS_TEMPLATE = "Missing mandatory filters: %s";
    public static final String STATUS_NOT_ALLOWED_MESSAGE = "Statues allowed only: %s";
  }

  public static String buildMissingFiltersMessage(String... missingFields) {
    if (missingFields == null || missingFields.length == 0) {
      return "Missing mandatory filters";
    }
    String joinedFields = String.join(", ", missingFields);
    return ExceptionMessage.TRANSACTIONS_MISSING_MANDATORY_FILTERS_TEMPLATE.formatted(joinedFields);
  }
}
