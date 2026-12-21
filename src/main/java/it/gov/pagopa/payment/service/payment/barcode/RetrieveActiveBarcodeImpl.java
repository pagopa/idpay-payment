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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final TransactionTemplate readSnapshotTemplate;

    public RetrieveActiveBarcodeImpl(TransactionRepository transactionRepository,
                                     TransactionMapper transactionMapper,
                                     RewardRuleRepository rewardRuleRepository,
                                     PlatformTransactionManager transactionManager) {
        this.transactionRepository = transactionRepository;
        this.transactionMapper = transactionMapper;
        this.rewardRuleRepository = rewardRuleRepository;
        this.readSnapshotTemplate = new TransactionTemplate(transactionManager);
        this.readSnapshotTemplate.setReadOnly(true);
        this.readSnapshotTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    @Override
    public TransactionBarCodeResponse findOldestNotAuthorized(String userId, String initiativeId) {
        return findActiveBarcode(userId, initiativeId, BarcodeRetrieveMode.OLDEST,
                page -> transactionRepository.findByUserIdAndInitiativeIdAndChannelAndStatus(
                        userId, initiativeId, TRX_CHANNEL_BARCODE, SyncTrxStatus.CREATED, page));
    }

    @Override
    public TransactionBarCodeResponse findNotAuthorized(String userId, String initiativeId, BarcodeRetrieveMode mode) {
        return findActiveBarcode(userId, initiativeId, mode,
                page -> transactionRepository.findNotExpiredByUserIdAndInitiativeIdAndChannelAndStatus(
                        userId, initiativeId, TRX_CHANNEL_BARCODE, SyncTrxStatus.CREATED,
                        OffsetDateTime.now(CommonConstants.ZONEID), page));
    }

    /**
     /**
     * Shared transaction selection flow.
     *
     * Resolves the initiative limit before opening the PostgreSQL transaction
     * to avoid holding a connection during the MongoDB lookup.
     *
     * Count and selection execute within the same read-only REPEATABLE_READ
     * transaction to ensure a consistent snapshot.
     */
    private TransactionBarCodeResponse findActiveBarcode(
            String userId,
            String initiativeId,
            BarcodeRetrieveMode mode,
            Function<Pageable, List<Transaction>> candidateQuery) {
        Long initiativeMaxTrxNumber = getMaxTrxNumberForInitiative(initiativeId);

        Pageable firstByTrxDate = PageRequest.of(0, 1, Sort.by(
                mode == BarcodeRetrieveMode.LATEST ? Sort.Direction.DESC : Sort.Direction.ASC,
                TRX_DATE_FIELD));

        return readSnapshotTemplate.execute(status -> {
            checkMaxAuthorizations(userId, initiativeId, initiativeMaxTrxNumber);
            return candidateQuery.apply(firstByTrxDate).stream()
                    .findFirst()
                    .map(transactionMapper::activeBarCodeToTransactionResponse)
                    .orElseThrow(() -> new TransactionNotFoundOrExpiredException(NO_ACTIVE_TRANSACTION_FOUND_FOR_USER));
        });
    }

    private void checkMaxAuthorizations(String userId, String initiativeId, Long initiativeMaxTrxNumber) {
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
