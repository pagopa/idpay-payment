package it.gov.pagopa.payment.service.payment.barcode;

import it.gov.pagopa.common.utils.CommonConstants;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.dto.mapper.TransactionMapper;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.BarcodeRetrieveMode;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.InitiativeNotfoundException;
import it.gov.pagopa.payment.exception.custom.TransactionAlreadyAuthorizedException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.utils.Utilities;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static it.gov.pagopa.payment.utils.RewardConstants.TRX_CHANNEL_BARCODE;

@Slf4j
@Service
public class RetrieveActiveBarcodeImpl implements RetrieveActiveBarcode{
    public static final String NO_ACTIVE_TRANSACTION_FOUND_FOR_USER = "No active transaction found for user";
    private static final String TRX_DATE_FIELD = "trxDate";
    private static final List<SyncTrxStatus> USED_TRX_STATUSES = List.of(SyncTrxStatus.AUTHORIZED, SyncTrxStatus.CAPTURED, SyncTrxStatus.INVOICED, SyncTrxStatus.REWARDED, SyncTrxStatus.REVOKED);
    private final Map<String, Optional<Long>> initiativeMaxTrxAllowedCache = new ConcurrentHashMap<>();
    private final TransactionRepository transactionRepository;
    private final TransactionMapper transactionMapper;
    private final RewardRuleRepository rewardRuleRepository;

    public RetrieveActiveBarcodeImpl(TransactionRepository transactionRepository, TransactionMapper transactionMapper, RewardRuleRepository rewardRuleRepository) {
        this.transactionRepository = transactionRepository;
        this.transactionMapper = transactionMapper;
        this.rewardRuleRepository = rewardRuleRepository;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId) {
        return findActiveBarcode(userId, initiativeId, BarcodeRetrieveMode.OLDEST,
                page -> transactionRepository.findByUserIdAndInitiativeIdAndChannelAndStatus(
                        userId, initiativeId, TRX_CHANNEL_BARCODE, SyncTrxStatus.CREATED, page));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, BarcodeRetrieveMode mode) {
        return findActiveBarcode(userId, initiativeId, mode,
                page -> transactionRepository.findNotExpiredByUserIdAndInitiativeIdAndChannelAndStatus(
                        userId, initiativeId, TRX_CHANNEL_BARCODE, SyncTrxStatus.CREATED,
                        OffsetDateTime.now(CommonConstants.ZONEID), page));
    }

    /**
     * Shared selection flow: checks the authorization limit, then runs the version-specific
     * candidate query (evaluated after the limit check, so "now" is acquired after the reads)
     * limited to the first CREATED transaction ordered by trxDate.
     * Callers run it in a read-only REPEATABLE_READ transaction, so the count and the selection
     * share one snapshot: an authorization committed in between cannot make the limit check and
     * the selected voucher disagree.
     */
    private TransactionBarCodeResponse findActiveBarcode(
            String userId,
            String initiativeId,
            BarcodeRetrieveMode mode,
            Function<Pageable, List<Transaction>> candidateQuery) {
        checkMaxAuthorizations(userId, initiativeId);

        Pageable firstByTrxDate = PageRequest.of(0, 1, Sort.by(
                mode == BarcodeRetrieveMode.LATEST ? Sort.Direction.DESC : Sort.Direction.ASC,
                TRX_DATE_FIELD));

        return candidateQuery.apply(firstByTrxDate).stream()
                .findFirst()
                .map(transactionMapper::activeBarCodeToTransactionResponse)
                .orElseThrow(() -> new TransactionNotFoundOrExpiredException(NO_ACTIVE_TRANSACTION_FOUND_FOR_USER));
    }

    private void checkMaxAuthorizations(String userId, String initiativeId) {
        Long initiativeMaxTrxNumber = getMaxTrxNumberForInitiative(initiativeId);
        if (initiativeMaxTrxNumber == null) {
            return;
        }

        long usedCounter = transactionRepository.countByUserIdAndInitiativeIdAndChannelAndStatusIn(
                userId, initiativeId, TRX_CHANNEL_BARCODE, USED_TRX_STATUSES);
        if (usedCounter > 0 && usedCounter >= initiativeMaxTrxNumber) {
            throw new TransactionAlreadyAuthorizedException("The maximum number of transaction authorizations (%d) has been reached".formatted(initiativeMaxTrxNumber));
        }
    }

    private Long getMaxTrxNumberForInitiative(String initiativeId) {
        return initiativeMaxTrxAllowedCache.computeIfAbsent(initiativeId, id -> {
            InitiativeConfig initiative = rewardRuleRepository.findById(id)
                    .map(RewardRule::getInitiativeConfig)
                    .orElseThrow(() -> new InitiativeNotfoundException("Cannot find initiative with id [%s]".formatted(Utilities.sanitizeString(id))));

            Long maxTrx = null;
            if (initiative.getTrxRule() != null
                    && initiative.getTrxRule().getTrxCount() != null
                    && initiative.getTrxRule().getTrxCount().getTo() != null) {

                long to = initiative.getTrxRule().getTrxCount().getTo();
                if (initiative.getTrxRule().getTrxCount().isToIncluded()) {
                    maxTrx = to;
                } else {
                    maxTrx = Math.max(0L, to - 1);
                }
            }

            return Optional.ofNullable(maxTrx);
        }).orElse(null);

    }


}
