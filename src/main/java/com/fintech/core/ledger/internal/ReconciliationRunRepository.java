package com.fintech.core.ledger.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRunEntity, UUID> {

    Optional<ReconciliationRunEntity> findByRunWindowStartAndRunWindowEnd(
            Instant runWindowStart,
            Instant runWindowEnd);
}
