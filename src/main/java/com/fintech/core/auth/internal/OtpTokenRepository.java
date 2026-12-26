package com.fintech.core.auth.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OtpTokenRepository extends JpaRepository<OtpTokenEntity, UUID> {

    Optional<OtpTokenEntity> findByIdAndUserId(UUID id, UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE auth.otp_tokens
            SET used_at = now()
            WHERE id = :id
              AND user_id = :userId
              AND code_hash = :codeHash
              AND (bound_payload_hash IS NULL OR bound_payload_hash = :boundPayloadHash)
              AND used_at IS NULL
              AND expires_at > now()
              AND attempts < 5
            """)
    int consumeValidOtp(
            @Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("codeHash") String codeHash,
            @Param("boundPayloadHash") String boundPayloadHash);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE auth.otp_tokens
            SET attempts = attempts + 1
            WHERE id = :id
              AND user_id = :userId
              AND used_at IS NULL
              AND expires_at > now()
            """)
    int incrementAttemptsIfActive(
            @Param("id") UUID id,
            @Param("userId") UUID userId);
}
