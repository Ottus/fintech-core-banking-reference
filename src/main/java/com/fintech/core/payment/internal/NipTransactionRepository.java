package com.fintech.core.payment.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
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

    @Query("""
            SELECT n FROM NipTransactionEntity n
            WHERE n.status IN (
                com.fintech.core.payment.internal.NipTransactionStatus.PENDING,
                com.fintech.core.payment.internal.NipTransactionStatus.PENDING_RECONCILIATION
            )
              AND (n.nextTsqAt IS NULL OR n.nextTsqAt <= :asOf)
            ORDER BY n.createdAt ASC
            """)
    List<NipTransactionEntity> findDueForTsq(@Param("asOf") Instant asOf, Pageable pageable);

    @Query("""
            SELECT n FROM NipTransactionEntity n
            WHERE n.status = com.fintech.core.payment.internal.NipTransactionStatus.SUCCESS
              AND n.updatedAt >= :from
              AND n.updatedAt <= :to
            ORDER BY n.updatedAt ASC
            """)
    List<NipTransactionEntity> findSettledInWindow(@Param("from") Instant from, @Param("to") Instant to);
}
