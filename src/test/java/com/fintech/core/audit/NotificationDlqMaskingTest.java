package com.fintech.core.audit;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.notification.internal.NotificationPayload;
import com.fintech.core.notification.internal.RabbitNotificationConfig;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationDlqMaskingTest extends IntegrationTestSupport {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void duplicateEventIdIsIdempotentAndMasksPiiAccountAndPhone() throws Exception {
        String eventId = "dup-evt-" + UUID.randomUUID();
        NotificationPayload payload = new NotificationPayload(
                eventId,
                "SMS",
                "0123456789",
                "08012341234",
                null,
                "Credit Alert",
                "Credited NGN 5000.00 to account 0123456789; contact 08012341234 for support.");

        sendJson(payload);
        sendJson(payload);

        awaitNotificationRowCount(eventId, 1);

        // Give consumer a brief window to finish processing the duplicate delivery as well
        Thread.sleep(500);

        Integer finalCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification.notifications WHERE event_id = ?",
                Integer.class,
                eventId);
        assertThat(finalCount).isEqualTo(1);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT recipient_masked, body_masked FROM notification.notifications WHERE event_id = ?",
                eventId);
        String recipientMasked = (String) row.get("recipient_masked");
        String bodyMasked = (String) row.get("body_masked");

        assertThat(recipientMasked).isEqualTo("080****1234");
        assertThat(bodyMasked)
                .contains("******6789")
                .contains("080****1234")
                .doesNotContain("0123456789")
                .doesNotContain("08012341234");

        // Also verify account-number-only recipient masks to ******6789
        String acctEventId = "acct-evt-" + UUID.randomUUID();
        NotificationPayload acctPayload = new NotificationPayload(
                acctEventId,
                "EMAIL",
                "0123456789",
                null,
                null,
                "Account Notice",
                "Account 0123456789 updated.");
        sendJson(acctPayload);
        awaitNotificationRowCount(acctEventId, 1);

        String acctRecipientMasked = jdbcTemplate.queryForObject(
                "SELECT recipient_masked FROM notification.notifications WHERE event_id = ?",
                String.class,
                acctEventId);
        assertThat(acctRecipientMasked).isEqualTo("******6789");
    }

    @Test
    void poisonMessageIsNackedAndRoutedToNotificationDlq() {
        // Drain any stale messages from DLQ first
        while (rabbitTemplate.receive(RabbitNotificationConfig.DLQ, 100) != null) {
            // drain
        }

        String poisonMarker = "poison-" + UUID.randomUUID();
        byte[] malformedJson = ("{not-valid-json-" + poisonMarker).getBytes(StandardCharsets.UTF_8);
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(poisonMarker);

        rabbitTemplate.send(
                RabbitNotificationConfig.EXCHANGE,
                RabbitNotificationConfig.ROUTING_KEY,
                new Message(malformedJson, props));

        Message dlqMessage = rabbitTemplate.receive(RabbitNotificationConfig.DLQ, Duration.ofSeconds(10).toMillis());
        assertThat(dlqMessage).isNotNull();
        assertThat(new String(dlqMessage.getBody(), StandardCharsets.UTF_8)).contains(poisonMarker);
    }

    private void sendJson(NotificationPayload payload) {
        byte[] bytes = jsonMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setMessageId(payload.eventId());
        rabbitTemplate.send(
                RabbitNotificationConfig.EXCHANGE,
                RabbitNotificationConfig.ROUTING_KEY,
                new Message(bytes, props));
    }

    private void awaitNotificationRowCount(String eventId, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM notification.notifications WHERE event_id = ?",
                    Integer.class,
                    eventId);
            if (count != null && count >= expected) {
                return;
            }
            Thread.sleep(100);
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification.notifications WHERE event_id = ?",
                Integer.class,
                eventId);
        assertThat(count).isEqualTo(expected);
    }
}
