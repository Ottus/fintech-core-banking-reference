package com.fintech.core.transfer.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyRepository extends JpaRepository<IdempotencyRecordEntity, UUID> {

    Optional<IdempotencyRecordEntity> findByActorIdAndIdempotencyKey(UUID actorId, String idempotencyKey);
}
