package com.fintech.core.auth.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUserEntity, UUID> {

    Optional<AppUserEntity> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE AppUserEntity u SET u.tokenVersion = u.tokenVersion + 1, u.tokensValidAfter = :now WHERE u.id = :userId")
    int incrementTokenVersionAndSetValidAfter(@Param("userId") UUID userId, @Param("now") Instant now);
}
