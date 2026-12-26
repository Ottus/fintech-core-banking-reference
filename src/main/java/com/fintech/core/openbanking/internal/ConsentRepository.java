package com.fintech.core.openbanking.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

interface ConsentRepository extends JpaRepository<ConsentEntity, UUID> {

    Optional<ConsentEntity> findByIdAndCustomerUserId(UUID id, UUID customerUserId);
}
