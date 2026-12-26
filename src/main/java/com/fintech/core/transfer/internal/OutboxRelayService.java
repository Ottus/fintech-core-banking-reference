package com.fintech.core.transfer.internal;

import com.fintech.core.shared.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);
    private static final int BATCH_SIZE = 50;
    private static final int MAX_RETRIES = 5;

    private final JdbcTemplate jdbcTemplate;

    public OutboxRelayService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void scheduledRelay() {
        relayPendingOutboxEvents();
    }

    @Transactional
    public int relayPendingOutboxEvents() {
        List<PendingOutboxRow> due = jdbcTemplate.query("""
                SELECT id, aggregate_type, aggregate_id, event_type, retry_count
                  FROM transfer.outbox_events
                 WHERE status = 'PENDING'
                   AND (next_attempt_at IS NULL OR next_attempt_at <= now())
                 ORDER BY created_at ASC
                 LIMIT ?
                   FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new PendingOutboxRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("aggregate_type"),
                        rs.getString("aggregate_id"),
                        rs.getString("event_type"),
                        rs.getInt("retry_count")),
                BATCH_SIZE);

        int publishedCount = 0;
        for (PendingOutboxRow row : due) {
            try {
                if (log.isDebugEnabled()) {
                    String safeId = PiiMasker.sanitizeLog(String.valueOf(row.id()));
                    String safeAggregateType = PiiMasker.sanitizeLog(row.aggregateType());
                    String safeAggregateId = PiiMasker.sanitizeLog(row.aggregateId());
                    String safeEventType = PiiMasker.sanitizeLog(row.eventType());
                    log.debug("Relaying outbox event id={} aggregateType={} aggregateId={} eventType={}",
                            safeId, safeAggregateType, safeAggregateId, safeEventType);
                }
                jdbcTemplate.update("""
                        UPDATE transfer.outbox_events
                           SET status = 'PUBLISHED',
                               next_attempt_at = NULL
                         WHERE id = ?
                        """,
                        row.id());
                publishedCount++;
            } catch (RuntimeException ex) {
                int nextRetry = row.retryCount() + 1;
                if (nextRetry >= MAX_RETRIES) {
                    jdbcTemplate.update("""
                            UPDATE transfer.outbox_events
                               SET status = 'FAILED',
                                   retry_count = ?,
                                   next_attempt_at = NULL
                             WHERE id = ?
                            """,
                            nextRetry,
                            row.id());
                } else {
                    long backoffSeconds = Math.min(60L, 1L << Math.min(nextRetry, 5));
                    jdbcTemplate.update("""
                            UPDATE transfer.outbox_events
                               SET retry_count = ?,
                                   next_attempt_at = ?
                             WHERE id = ?
                            """,
                            nextRetry,
                            Timestamp.from(Instant.now().plusSeconds(backoffSeconds)),
                            row.id());
                }
            }
        }
        return publishedCount;
    }

    private record PendingOutboxRow(
            UUID id,
            String aggregateType,
            String aggregateId,
            String eventType,
            int retryCount) {
    }
}
