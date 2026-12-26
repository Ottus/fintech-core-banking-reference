package com.fintech.core.transfer.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferRepository extends JpaRepository<TransferEntity, UUID> {

    Optional<TransferEntity> findByActorIdAndIdempotencyKey(UUID actorId, String idempotencyKey);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE transfer.transfers
               SET status = 'COMPLETED',
                   updated_at = :now,
                   version = version + 1
             WHERE id = :id
               AND transfer_type = 'NIP_OUTBOUND'
               AND status IN ('PENDING', 'PROCESSING', 'PENDING_RECONCILIATION')
            """, nativeQuery = true)
    int markCompletedFromNip(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE transfer.transfers
               SET status = 'PENDING_RECONCILIATION',
                   updated_at = :now,
                   version = version + 1
             WHERE id = :id
               AND transfer_type = 'NIP_OUTBOUND'
               AND status IN ('PENDING', 'PROCESSING')
            """, nativeQuery = true)
    int markPendingReconciliation(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE transfer.transfers
               SET status = 'FAILED_REFUNDED',
                   updated_at = :now,
                   version = version + 1
             WHERE id = :id
               AND transfer_type = 'NIP_OUTBOUND'
               AND status IN ('PENDING', 'PROCESSING', 'PENDING_RECONCILIATION')
            """, nativeQuery = true)
    int markFailedRefunded(@Param("id") UUID id, @Param("now") Instant now);

    @Query("""
            SELECT t FROM TransferEntity t
             WHERE t.transferType = com.fintech.core.transfer.internal.TransferType.NIP_OUTBOUND
               AND t.status = com.fintech.core.transfer.TransferStatus.COMPLETED
               AND t.updatedAt >= :from
               AND t.updatedAt <= :to
             ORDER BY t.updatedAt ASC
            """)
    List<TransferEntity> findSettledNipTransfers(@Param("from") Instant from, @Param("to") Instant to);
}
