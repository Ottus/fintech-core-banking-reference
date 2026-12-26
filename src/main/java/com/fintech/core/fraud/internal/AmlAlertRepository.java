package com.fintech.core.fraud.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AmlAlertRepository extends JpaRepository<AmlAlertEntity, UUID> {

    List<AmlAlertEntity> findByActorIdOrderByCreatedAtDesc(UUID actorId);
}
