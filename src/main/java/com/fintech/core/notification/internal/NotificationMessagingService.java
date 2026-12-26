package com.fintech.core.notification.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.shared.PiiMasker;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
class NotificationMessagingService {

    private final RabbitTemplate rabbitTemplate;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbcTemplate;
    private final AuditPublicApi auditPublicApi;

    NotificationMessagingService(
            RabbitTemplate rabbitTemplate,
            JsonMapper jsonMapper,
            JdbcTemplate jdbcTemplate,
            AuditPublicApi auditPublicApi) {
        this.rabbitTemplate = rabbitTemplate;
        this.jsonMapper = jsonMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.auditPublicApi = auditPublicApi;
    }

    void sendNotification(NotificationPayload payload) {
        byte[] jsonBytes = jsonMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setMessageId(payload.eventId());

        rabbitTemplate.send(
                RabbitNotificationConfig.EXCHANGE,
                RabbitNotificationConfig.ROUTING_KEY,
                new Message(jsonBytes, props));
    }

    void requeueWithRetryHeader(Message originalMessage, String retryHeader, int nextRetryCount) {
        MessageProperties nextProps = new MessageProperties();
        nextProps.setContentType(originalMessage.getMessageProperties().getContentType());
        nextProps.setContentEncoding(originalMessage.getMessageProperties().getContentEncoding());
        nextProps.setMessageId(originalMessage.getMessageProperties().getMessageId());
        nextProps.setHeader(retryHeader, nextRetryCount);
        rabbitTemplate.send(
                RabbitNotificationConfig.EXCHANGE,
                RabbitNotificationConfig.ROUTING_KEY,
                new Message(originalMessage.getBody(), nextProps));
    }

    NotificationPayload parsePayload(byte[] body) {
        return jsonMapper.readValue(
                new String(body, StandardCharsets.UTF_8),
                NotificationPayload.class);
    }

    boolean insertIdempotentNotification(
            String eventId,
            String recipientMasked,
            String channelName,
            String subjectMasked,
            String bodyMasked) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO notification.notifications
                    (id, event_id, recipient_masked, channel, subject, body_masked, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, 'SENT', ?)
                ON CONFLICT (event_id) DO NOTHING
                """,
                UUID.randomUUID(),
                eventId,
                recipientMasked,
                channelName,
                subjectMasked,
                bodyMasked,
                OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC));

        if (inserted > 0) {
            auditPublicApi.appendAuditEvent(
                    "NOTIFICATION",
                    "SYSTEM",
                    "NOTIFICATION_RECORDED",
                    "{\"eventId\":\"%s\",\"channel\":\"%s\",\"recipient\":\"%s\"}".formatted(
                            PiiMasker.sanitizeLog(eventId),
                            PiiMasker.sanitizeLog(channelName),
                            PiiMasker.sanitizeLog(recipientMasked)));
            return true;
        }
        return false;
    }
}
