package com.fintech.core.transfer.internal;

import com.fintech.core.shared.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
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
    private final RabbitTemplate rabbitTemplate;

    public OutboxRelayService(JdbcTemplate jdbcTemplate, RabbitTemplate rabbitTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void scheduledRelay() {
        relayPendingOutboxEvents();
    }

    @Transactional
    public int relayPendingOutboxEvents() {
        List<PendingOutboxRow> due = jdbcTemplate.query("""
                SELECT id, aggregate_type, aggregate_id, event_type, payload::text AS payload_text, retry_count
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
                        rs.getString("payload_text"),
                        rs.getInt("retry_count")),
                BATCH_SIZE);

        int publishedCount = 0;
        for (PendingOutboxRow row : due) {
            try {
                MessageProperties props = new MessageProperties();
                props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                props.setContentEncoding(StandardCharsets.UTF_8.name());
                props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                props.setMessageId(row.id().toString());
                props.setType(row.eventType());
                props.setHeader("aggregateType", row.aggregateType());
                props.setHeader("aggregateId", row.aggregateId());

                byte[] body = (row.payloadText() != null ? row.payloadText() : "{}")
                        .getBytes(StandardCharsets.UTF_8);
                rabbitTemplate.send(
                        RabbitOutboxConfig.OUTBOX_EXCHANGE,
                        RabbitOutboxConfig.OUTBOX_ROUTING_KEY,
                        new Message(body, props));

                jdbcTemplate.update("""
                        UPDATE transfer.outbox_events
                           SET status = 'PUBLISHED',
                               next_attempt_at = NULL
                         WHERE id = ?
                        """,
                        row.id());
                publishedCount++;
            } catch (RuntimeException ex) {
                log.warn("Outbox publish failed id={} attempt={} type={}",
                        PiiMasker.sanitizeLog(row.id().toString()),
                        row.retryCount() + 1,
                        PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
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
            String payloadText,
            int retryCount) {
    }
}
