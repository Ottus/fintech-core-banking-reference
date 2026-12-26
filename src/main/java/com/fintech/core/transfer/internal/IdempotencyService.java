package com.fintech.core.transfer.internal;

import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.transfer.internal.TransferDtos.TransferResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class IdempotencyService {

    private static final Duration PENDING_LEASE = Duration.ofSeconds(120);
    private static final Duration RECORD_RETENTION = Duration.ofHours(24);

    private final JdbcTemplate jdbcTemplate;
    private final TransferRepository transferRepository;
    private final JsonMapper jsonMapper;

    public IdempotencyService(
            JdbcTemplate jdbcTemplate,
            TransferRepository transferRepository,
            JsonMapper jsonMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.transferRepository = transferRepository;
        this.jsonMapper = jsonMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ClaimResult tryClaim(UUID actorId, String idempotencyKey, String requestHash) {
        Instant now = Instant.now();
        Instant pendingExpiresAt = now.plus(PENDING_LEASE);
        Instant expiresAt = now.plus(RECORD_RETENTION);

        int inserted = jdbcTemplate.update("""
                INSERT INTO transfer.idempotency_records (
                    id, actor_id, idempotency_key, request_hash, status, pending_expires_at, expires_at, created_at
                ) VALUES (?, ?, ?, ?, 'PENDING', ?, ?, ?)
                ON CONFLICT (actor_id, idempotency_key) DO NOTHING
                """,
                UUID.randomUUID(),
                actorId,
                idempotencyKey,
                requestHash,
                Timestamp.from(pendingExpiresAt),
                Timestamp.from(expiresAt),
                Timestamp.from(now));

        if (inserted == 1) {
            return ClaimResult.claimed();
        }

        ExistingRecord existing = jdbcTemplate.queryForObject("""
                SELECT id,
                       request_hash,
                       status,
                       http_status,
                       response_snapshot::text AS response_snapshot_text,
                       (pending_expires_at IS NOT NULL AND pending_expires_at <= now()) AS lease_expired
                  FROM transfer.idempotency_records
                 WHERE actor_id = ?
                   AND idempotency_key = ?
                   FOR UPDATE
                """,
                (rs, rowNum) -> new ExistingRecord(
                        rs.getObject("id", UUID.class),
                        rs.getString("request_hash").trim(),
                        IdempotencyStatus.valueOf(rs.getString("status")),
                        (Integer) rs.getObject("http_status"),
                        rs.getString("response_snapshot_text"),
                        rs.getBoolean("lease_expired")),
                actorId,
                idempotencyKey);

        Objects.requireNonNull(existing, "Expected existing idempotency record after conflict");

        if (existing.status() == IdempotencyStatus.COMPLETED || existing.status() == IdempotencyStatus.FAILED) {
            if (!hashMatches(existing.requestHash(), requestHash)) {
                throw new IdempotencyConflictException("Idempotency-Key reused with different request payload");
            }
            int status = existing.httpStatus() != null ? existing.httpStatus() : 200;
            return ClaimResult.replay(status, existing.responseSnapshot());
        }

        if (existing.status() == IdempotencyStatus.RETRYABLE || existing.leaseExpired()) {
            Optional<TransferEntity> committedTransfer =
                    transferRepository.findByActorIdAndIdempotencyKey(actorId, idempotencyKey);
            if (committedTransfer.isPresent()) {
                if (!hashMatches(existing.requestHash(), requestHash)) {
                    throw new IdempotencyConflictException("Idempotency-Key reused with different request payload");
                }
                TransferEntity transfer = committedTransfer.get();
                TransferResponse reconstructed = TransferResponse.fromEntity(transfer);
                int httpStatus = transfer.getTransferType() == TransferType.INTERNAL
                        ? HttpStatus.CREATED.value()
                        : HttpStatus.ACCEPTED.value();
                String snapshotJson = jsonMapper.writeValueAsString(reconstructed);
                jdbcTemplate.update("""
                        UPDATE transfer.idempotency_records
                           SET status = 'COMPLETED',
                               http_status = ?,
                               response_snapshot = CAST(? AS jsonb),
                               pending_expires_at = NULL
                         WHERE id = ?
                        """,
                        httpStatus,
                        snapshotJson,
                        existing.id());
                return ClaimResult.replay(httpStatus, snapshotJson);
            }

            jdbcTemplate.update("""
                    UPDATE transfer.idempotency_records
                       SET request_hash = ?,
                           status = 'PENDING',
                           http_status = NULL,
                           response_snapshot = NULL,
                           pending_expires_at = ?,
                           expires_at = ?
                     WHERE id = ?
                    """,
                    requestHash,
                    Timestamp.from(pendingExpiresAt),
                    Timestamp.from(expiresAt),
                    existing.id());
            return ClaimResult.claimed();
        }

        throw new IdempotencyConflictException("Request with this Idempotency-Key is currently in progress");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleted(UUID actorId, String idempotencyKey, int httpStatus, String snapshotJson) {
        jdbcTemplate.update("""
                UPDATE transfer.idempotency_records
                   SET status = 'COMPLETED',
                       http_status = ?,
                       response_snapshot = CAST(? AS jsonb),
                       pending_expires_at = NULL
                 WHERE actor_id = ?
                   AND idempotency_key = ?
                """,
                httpStatus,
                snapshotJson,
                actorId,
                idempotencyKey);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailedTerminal(UUID actorId, String idempotencyKey, int httpStatus, String snapshotJson) {
        jdbcTemplate.update("""
                UPDATE transfer.idempotency_records
                   SET status = 'FAILED',
                       http_status = ?,
                       response_snapshot = CAST(? AS jsonb),
                       pending_expires_at = NULL
                 WHERE actor_id = ?
                   AND idempotency_key = ?
                """,
                httpStatus,
                snapshotJson,
                actorId,
                idempotencyKey);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseRetryableClaim(UUID actorId, String idempotencyKey) {
        jdbcTemplate.update("""
                UPDATE transfer.idempotency_records
                   SET status = 'RETRYABLE',
                       pending_expires_at = now()
                 WHERE actor_id = ?
                   AND idempotency_key = ?
                   AND status = 'PENDING'
                """,
                actorId,
                idempotencyKey);
    }

    private static boolean hashMatches(String expectedHash, String actualHash) {
        return MessageDigest.isEqual(
                expectedHash.getBytes(StandardCharsets.UTF_8),
                actualHash.getBytes(StandardCharsets.UTF_8));
    }

    public record ClaimResult(boolean replay, Integer httpStatus, String responseSnapshot) {
        public static ClaimResult claimed() {
            return new ClaimResult(false, null, null);
        }

        public static ClaimResult replay(int httpStatus, String responseSnapshot) {
            return new ClaimResult(true, httpStatus, responseSnapshot);
        }
    }

    private record ExistingRecord(
            UUID id,
            String requestHash,
            IdempotencyStatus status,
            Integer httpStatus,
            String responseSnapshot,
            boolean leaseExpired) {
    }
}
