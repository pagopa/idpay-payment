package it.gov.pagopa.payment.repository;

import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface TransactionRepository extends JpaRepository<Transaction, String>, TransactionRepositoryExt, JpaSpecificationExecutor<Transaction> {

    boolean existsByTrxCode(String trxCode);
    boolean existsByTrxCodeAndTrxDateGreaterThan(String trxCode, OffsetDateTime minTrxDate);
    Optional<Transaction> findByIdAndTrxDateGreaterThanEqual(String id, OffsetDateTime minTrxDate);
    Optional<Transaction> findByTrxCode(String trxCode);
    Optional<Transaction> findByTrxCodeAndStatusNot(String trxCode, SyncTrxStatus status);
    Optional<Transaction> findByTrxCodeAndInitiativeIdAndStatusNot(String trxCode, String initiativeId, SyncTrxStatus status);
    Optional<Transaction> findByTrxCodeAndTrxEndDateGreaterThanEqualAndStatusNot(String trxCode, OffsetDateTime now, SyncTrxStatus status);
    Optional<Transaction> findByTrxCodeAndInitiativeIdAndTrxEndDateGreaterThanEqualAndStatusNot(String trxCode, String initiativeId, OffsetDateTime now, SyncTrxStatus status);
    Optional<Transaction> findByTrxCodeAndTrxEndDateGreaterThanEqual(String trxCode, OffsetDateTime now);
    Optional<Transaction> findByInitiativeIdAndTrxCodeAndUserIdAndStatus(String initiativeId, String trxCode, String userId, SyncTrxStatus status);
    boolean existsByIdAndStatus(String id, SyncTrxStatus status);
    Optional<Transaction> findByIdAndMerchantIdAndStatusIn(String id, String merchantId, Collection<SyncTrxStatus> statuses);
    Optional<Transaction> findByIdAndPointOfSaleIdAndStatusIn(String id, String pointOfSaleId, Collection<SyncTrxStatus> statuses);
    List<Transaction> findByUserIdAndInitiativeIdAndChannel(String userId, String initiativeId, String channel);
    long countByUserIdAndInitiativeIdAndChannelAndStatusIn(
            String userId,
            String initiativeId,
            String channel,
            Collection<SyncTrxStatus> statuses);

    List<Transaction> findByUserIdAndInitiativeIdAndChannelAndStatus(
            String userId,
            String initiativeId,
            String channel,
            SyncTrxStatus status, Pageable pageable
    );

    /** Checks the status in the statement itself, so a voucher authorized in the meantime is kept. */
    @Modifying
    @Query("""
            DELETE FROM Transaction t
            WHERE t.userId = :userId
              AND t.initiativeId = :initiativeId
              AND t.status = it.gov.pagopa.payment.enums.SyncTrxStatus.CREATED
              AND t.extendedAuthorization <> :extendedAuthorization
            """)
    int deleteCreatedVouchersOfOtherType(@Param("userId") String userId,
                                         @Param("initiativeId") String initiativeId,
                                         @Param("extendedAuthorization") Boolean extendedAuthorization);

    List<Transaction> findByStatusAndUpdateDateBefore(SyncTrxStatus status,
                                                      LocalDateTime threshold,
                                                      Pageable pageable);

    List<Transaction> findByInitiativeIdAndStatusAndUpdateDateBeforeAndExtendedAuthorizationIsTrueOrderByIdAsc(
            String initiativeId,
            SyncTrxStatus status,
            OffsetDateTime threshold,
            Pageable pageable
    );

    int deleteByInitiativeIdAndIdIn(String initiativeId, Set<String> transactionIds);

}