package com.fintech.core.openbanking.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface ConsentRepository extends JpaRepository<ConsentEntity, UUID> {

    Optional<ConsentEntity> findByIdAndCustomerUserId(UUID id, UUID customerUserId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ConsentEntity c WHERE c.id = :id")
    Optional<ConsentEntity> findByIdForUpdate(@Param("id") UUID id);
}
