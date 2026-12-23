package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.OperationNotAllowedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.VoucherAmountExceedsBalanceException;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.service.payment.TransactionService;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Budget;
import it.gov.pagopa.payment.service.payment.barcode.BarcodeRewardEvaluator.Voucher;
import it.gov.pagopa.payment.service.payment.common.CommonAuthServiceImpl;
import it.gov.pagopa.payment.utils.AuditUtilities;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.ConversionException;
import org.springframework.data.mapping.MappingException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;

import static it.gov.pagopa.payment.service.payment.common.CommonCreationServiceImpl.checkInitiativeType;
import static it.gov.pagopa.payment.service.payment.common.CommonCreationServiceImpl.checkInitiativeValidPeriod;

@Slf4j
@Service
public class BarCodeCreationServiceImpl implements BarCodeCreationService {

    private static final String ZONE_EUROPE_ROME = "Europe/Rome";
    private static final String BAR_CODE_CREATE_TRANSACTION = "BAR_CODE_CREATE_TRANSACTION";
    private final TransactionMapper transactionMapper;
    private final RewardRuleRepository rewardRuleRepository;
    private final AuditUtilities auditUtilities;
    private final TransactionService transactionService;
    private final CommonAuthServiceImpl commonAuthService;
    private final BarcodeBudgetService barcodeBudgetService;

    private final int authorizationExpirationMinutes;
    private final int extendedAuthorizationExpirationMinutes;


    BarCodeCreationServiceImpl(RewardRuleRepository rewardRuleRepository,
                               AuditUtilities auditUtilities,
                               TransactionMapper transactionMapper,
                               TransactionService transactionService,
                               CommonAuthServiceImpl commonAuthService,
                               BarcodeBudgetService barcodeBudgetService,
                               @Value("${app.bar-code.expirations.authorization-minutes}") int authorizationExpirationMinutes,
                               @Value("${app.bar-code.expirations.extended-authorization-minutes}") int extendedAuthorizationExpirationMinutes
    ) {
        this.transactionMapper = transactionMapper;
        this.rewardRuleRepository = rewardRuleRepository;
        this.auditUtilities = auditUtilities;
        this.transactionService = transactionService;
        this.commonAuthService = commonAuthService;
        this.barcodeBudgetService = barcodeBudgetService;
        this.authorizationExpirationMinutes = authorizationExpirationMinutes;
        this.extendedAuthorizationExpirationMinutes = extendedAuthorizationExpirationMinutes;
    }

    @Override
    public TransactionBarCodeResponse createTransaction(TransactionBarCodeCreationRequest request, String channel, String userId) {
        return createTransaction(request, channel, userId, true);
    }

    @Override
    public TransactionBarCodeResponse createLegacyTransaction(TransactionBarCodeCreationRequest request, String channel, String userId) {
        return createTransaction(request, channel, userId, false);
    }

    private TransactionBarCodeResponse createTransaction(TransactionBarCodeCreationRequest trxBarCodeCreationRequest,
                                                         String channel, String userId, boolean useVoucherCreationV2) {

        LocalDate today = LocalDate.now(ZoneId.of(ZONE_EUROPE_ROME));

        try {
            String initiativeId = trxBarCodeCreationRequest.getInitiativeId();
            InitiativeConfig initiative = checkInitiative(trxBarCodeCreationRequest, today);
            requireMatchingInitiative(initiativeId, initiative);
            Budget budget = readBeneficiaryBudget(initiativeId, initiative, userId);
            if (budget.availableCents() == 0) {
                throw budgetExhausted(initiativeId);
            }
            Long responseBudgetCents = budget.availableCents();
            Long requestedAmountCents = trxBarCodeCreationRequest.getVoucherAmountCents();
            Integer configuredMinutes = initiative.getAuthorizationExpirationMinutes();
            int expirationMinutes = configuredMinutes != null && configuredMinutes > 0
                    ? configuredMinutes : authorizationExpirationMinutes;
            boolean dynamicVoucher = useVoucherCreationV2 && Boolean.TRUE.equals(initiative.getDynamicVoucherEnabled());
            boolean shouldApplyRequestedVoucherAmount = dynamicVoucher && requestedAmountCents != null;
            if (shouldApplyRequestedVoucherAmount) {
                if (requestedAmountCents <= 0L) {
                    throw new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "The voucher amount must be positive");
                }
                if (requestedAmountCents > responseBudgetCents) {
                    throw new VoucherAmountExceedsBalanceException(initiativeId);
                }
            }
            Long voucherAmountCents = Voucher.atIssuance(
                    shouldApplyRequestedVoucherAmount ? requestedAmountCents : null, budget).capCents();
            Transaction transaction = generateAndSaveTransaction(
                    new TransactionBarCodeCreationRequest(initiativeId, voucherAmountCents),
                    channel, userId, false, initiative, expirationMinutes);

            return transactionMapper.transactionToTransactionBarCodeResponse(transaction, responseBudgetCents);
        } catch (RuntimeException e) {
            logErrorCreatedTransaction(trxBarCodeCreationRequest.getInitiativeId(), userId);
            throw e;
        }
    }

    @Override
    public TransactionBarCodeResponse createExtendedTransaction(TransactionBarCodeCreationRequest trxBarCodeCreationRequest,
                                                                String channel,
                                                                String userId) {

        LocalDate today = LocalDate.now(ZoneId.of(ZONE_EUROPE_ROME));

        try {
            InitiativeConfig initiative = checkInitiative(trxBarCodeCreationRequest, today);
            String initiativeId = trxBarCodeCreationRequest.getInitiativeId();
            requireMatchingInitiative(initiativeId, initiative);
            if (Boolean.FALSE.equals(initiative.getExtendedVoucherEnabled())) {
                throw new OperationNotAllowedException(ExceptionCode.EXTENDED_VOUCHER_NOT_ALLOWED,
                        "The initiative [%s] does not allow extended vouchers".formatted(initiativeId));
            }
            Long requestedAmountCents = trxBarCodeCreationRequest.getVoucherAmountCents();
            checkVoucherAmountCents(initiativeId, requestedAmountCents);
            if (requestedAmountCents == null) {
                Budget budget = readBeneficiaryBudget(initiativeId, initiative, userId);
                if (budget.availableCents() == 0) {
                    throw budgetExhausted(initiativeId);
                }
                trxBarCodeCreationRequest.setVoucherAmountCents(budget.availableCents());
            }
            Transaction transaction = generateAndSaveTransaction(
                    trxBarCodeCreationRequest, channel, userId, true, initiative, authorizationExpirationMinutes);

            return transactionMapper.transactionToTransactionBarCodeResponse(transaction);
        } catch (RuntimeException e) {
            logErrorCreatedTransaction(trxBarCodeCreationRequest.getInitiativeId(), userId);
            throw e;
        }
    }

    public Transaction createExtendedTransactionPostDelete(TransactionBarCodeCreationRequest trxBarCodeCreationRequest,
                                                           String channel,
                                                           String userId,
                                                           OffsetDateTime trxEndDate) {

        LocalDate today = LocalDate.now(ZoneId.of(ZONE_EUROPE_ROME));

        try {
            InitiativeConfig initiative = checkInitiative(trxBarCodeCreationRequest, today);
            return transactionMapper.transactionBarCodeCreationRequestToTransaction(
                    trxBarCodeCreationRequest, channel, userId, initiative != null ? initiative.getInitiativeName() : null, new HashMap<>(), true, trxEndDate);

        } catch (RuntimeException e) {
            logErrorCreatedTransaction(trxBarCodeCreationRequest.getInitiativeId(), userId);
            throw e;
        }
    }

    public Transaction recreateExtendedTransactionPostDelete(Transaction originalTransaction) {
        try {
            // Reusing an existing barcode is not a new issuance and must not revalidate current initiative dates.
            return transactionMapper.transactionBarCodeCreationRequestToTransaction(
                    new TransactionBarCodeCreationRequest(originalTransaction.getInitiativeId(),
                            originalTransaction.getVoucherAmountCents()),
                    originalTransaction.getChannel(), originalTransaction.getUserId(),
                    originalTransaction.getInitiativeName(), new HashMap<>(), true,
                    originalTransaction.getTrxEndDate());
        } catch (RuntimeException e) {
            logErrorCreatedTransaction(originalTransaction.getInitiativeId(), originalTransaction.getUserId());
            throw e;
        }
    }


    @NotNull
    private Transaction generateAndSaveTransaction(TransactionBarCodeCreationRequest trxBarCodeCreationRequest, String channel,
                                                   String userId, boolean extendedAuthorization, InitiativeConfig initiative,
                                                   int standardExpirationMinutes) {
        OffsetDateTime trxEndDate = null;
        Transaction transaction = transactionMapper.transactionBarCodeCreationRequestToTransaction(
                trxBarCodeCreationRequest, channel, userId, initiative != null ? initiative.getInitiativeName() : null, new HashMap<>(), extendedAuthorization, trxEndDate);

        trxEndDate = calculateTrxEndDate(transaction, initiative, standardExpirationMinutes);
        transaction.setTrxEndDate(trxEndDate);
        transactionService.generateTrxCodeAndSave(transaction, getFlow());

        logCreatedTransaction(transaction.getInitiativeId(), transaction.getId(), transaction.getTrxCode(), userId);
        return transaction;
    }

    public OffsetDateTime calculateTrxEndDate(Transaction transaction,  InitiativeConfig initiative) {
        return calculateTrxEndDate(transaction, initiative, authorizationExpirationMinutes);
    }

    private OffsetDateTime calculateTrxEndDate(Transaction transaction, InitiativeConfig initiative, int standardExpirationMinutes) {
        if (Boolean.FALSE.equals(transaction.getExtendedAuthorization())){
            return transaction.getTrxDate().plusMinutes(standardExpirationMinutes);
        }

        LocalDate localEndDate = LocalDate.MAX;
        if (initiative != null && initiative.getEndDate() != null){
            localEndDate = initiative.getEndDate();
        }
        Duration extendedAuthorizationDuration = resolveExtendedAuthorizationDuration(initiative);
        OffsetDateTime offsetEndDate = localEndDate.atStartOfDay(ZoneId.of(ZONE_EUROPE_ROME)).toOffsetDateTime();
        if (!(offsetEndDate.minus(extendedAuthorizationDuration).isBefore(transaction.getTrxDate()))) {
            offsetEndDate = transaction.getTrxDate().plus(extendedAuthorizationDuration);
        }
        return offsetEndDate.with(LocalTime.of(23, 59, 59));
    }

    private Duration resolveExtendedAuthorizationDuration(InitiativeConfig initiative) {
        Integer voucherDurationDays = initiative != null ? initiative.getVoucherDurationDays() : null;
        if (voucherDurationDays != null && voucherDurationDays > 0) {
            return Duration.ofDays(voucherDurationDays);
        }
        return Duration.ofMinutes(extendedAuthorizationExpirationMinutes);
    }


    private InitiativeConfig checkInitiative(TransactionBarCodeCreationRequest trxBarCodeCreationRequest, LocalDate today) {
        InitiativeConfig initiative;
        try {
            initiative = rewardRuleRepository.findById(trxBarCodeCreationRequest.getInitiativeId())
                    .map(RewardRule::getInitiativeConfig)
                    .orElse(null);
        } catch (ConversionException | MappingException e) {
            throw BarcodeBudgetPolicyService.policyUnavailable(e);
        }

        checkInitiativeType(trxBarCodeCreationRequest.getInitiativeId(), initiative, getFlow());

        checkInitiativeValidPeriod(today, initiative, getFlow());
        return initiative;
    }

    private Budget readBeneficiaryBudget(String initiativeId, InitiativeConfig initiative, String userId) {
        var beneficiaryType = BarcodeBudgetService.requireBeneficiaryType(initiative.getBeneficiaryType());
        var wallet = commonAuthService.checkWalletStatusAndReturn(initiativeId, userId);
        var key = barcodeBudgetService.resolveBudgetKey(
                initiativeId, beneficiaryType, userId, wallet.getFamilyId());
        return BarcodeBudgetService.toEvaluatorBudget(barcodeBudgetService.readBudget(key));
    }

    private static void requireMatchingInitiative(String initiativeId, InitiativeConfig initiative) {
        if (!initiativeId.equals(initiative.getInitiativeId())) {
            throw BarcodeBudgetPolicyService.policyUnavailable(
                    new IllegalArgumentException("initiativeConfig must match the requested initiative"));
        }
    }

    private void logCreatedTransaction(String initiativeId, String id, String trxCode, String userId) {
        auditUtilities.logBarCodeCreatedTransaction(initiativeId, id, trxCode, userId);
    }

    private  void logErrorCreatedTransaction(String initiativeId,String userId){
        auditUtilities.logBarCodeErrorCreatedTransaction(initiativeId,userId);
    }

    private String getFlow(){
        return BAR_CODE_CREATE_TRANSACTION;
    }

    private void checkVoucherAmountCents(String initiativeId, Long voucherAmountCents){
        if (voucherAmountCents != null && voucherAmountCents < 0L) {
            throw budgetExhausted(initiativeId);
        }
    }

    private static BudgetExhaustedException budgetExhausted(String initiativeId) {
        return new BudgetExhaustedException("Budget exhausted for the current user and initiative [%s]".formatted(initiativeId));
    }
}
