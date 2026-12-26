package com.fintech.core.payment.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NipTransactionRepository extends JpaRepository<NipTransactionEntity, UUID> {

    Optional<NipTransactionEntity> findByTransferId(UUID transferId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT n FROM NipTransactionEntity n WHERE n.transferId = :transferId")
    Optional<NipTransactionEntity> findByTransferIdForUpdate(@Param("transferId") UUID transferId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT n FROM NipTransactionEntity n WHERE n.id = :id")
    Optional<NipTransactionEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query(nativeQuery = true, value = """
            SELECT n.id
              FROM payment.nip_transactions n
             WHERE n.status IN ('PENDING', 'PENDING_RECONCILIATION')
               AND n.next_tsq_at IS NOT NULL
               AND n.next_tsq_at <= :asOf
               AND n.attempt_count < :maxAttempts
             ORDER BY n.created_at ASC
             LIMIT :limit
               FOR UPDATE SKIP LOCKED
            """)
    List<UUID> findDueIdsForTsqSkipLocked(
            @Param("asOf") Instant asOf,
            @Param("maxAttempts") int maxAttempts,
            @Param("limit") int limit);

    @Query("""
            SELECT n FROM NipTransactionEntity n
            WHERE n.status = com.fintech.core.payment.internal.NipTransactionStatus.SUCCESS
              AND n.updatedAt >= :from
              AND n.updatedAt <= :to
            ORDER BY n.updatedAt ASC
            """)
    List<NipTransactionEntity> findSettledInWindow(@Param("from") Instant from, @Param("to") Instant to);
}
