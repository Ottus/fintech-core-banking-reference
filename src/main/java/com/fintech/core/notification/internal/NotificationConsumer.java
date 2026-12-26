package com.fintech.core.notification.internal;

import com.fintech.core.shared.PiiMasker;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class NotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);
    private static final int MAX_RETRIES = 2;
    private static final String RETRY_HEADER = "x-retry-count";
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(0[789][01]\\d{8})(?!\\d)");
    private static final Pattern ACCOUNT_PATTERN = Pattern.compile("(?<!\\d)(\\d{10})(?!\\d)");

    private final NotificationMessagingService messagingService;

    NotificationConsumer(NotificationMessagingService messagingService) {
        this.messagingService = messagingService;
    }

    @RabbitListener(
            queues = RabbitNotificationConfig.QUEUE,
            containerFactory = "notificationContainerFactory",
            ackMode = "MANUAL")
    public void onMessage(
            Message message,
            Channel channel,
            @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        NotificationPayload payload;
        try {
            payload = messagingService.parsePayload(message.getBody());
        } catch (Exception ex) {
            log.warn("Rejecting malformed notification payload to DLQ error={}",
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (payload == null || isBlank(payload.eventId()) || isBlank(payload.channel()) || isBlank(payload.body())) {
            log.warn("Rejecting invalid notification payload missing required fields to DLQ");
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        String eventId = truncate(payload.eventId().trim(), 120);
        String channelName = truncate(payload.channel().trim(), 20);
        String recipientMasked = truncate(resolveMaskedRecipient(payload), 100);
        String subjectMasked = payload.subject() == null ? null : truncate(maskEmbeddedPii(payload.subject()), 150);
        String bodyMasked = maskEmbeddedPii(payload.body());

        try {
            boolean inserted = messagingService.insertIdempotentNotification(
                    eventId,
                    recipientMasked,
                    channelName,
                    subjectMasked,
                    bodyMasked);

            log.info("Processed notification eventId={} recipient={} inserted={}",
                    PiiMasker.sanitizeLog(eventId),
                    PiiMasker.sanitizeLog(recipientMasked),
                    inserted);
            channel.basicAck(deliveryTag, false);
        } catch (TransientDataAccessException ex) {
            int retryCount = extractRetryCount(message.getMessageProperties());
            if (retryCount < MAX_RETRIES) {
                log.warn("Transient failure processing notification eventId={} retry={}",
                        PiiMasker.sanitizeLog(eventId), retryCount + 1);
                messagingService.requeueWithRetryHeader(message, RETRY_HEADER, retryCount + 1);
                channel.basicAck(deliveryTag, false);
            } else {
                log.error("Max retries exceeded for notification eventId={}, routing to DLQ",
                        PiiMasker.sanitizeLog(eventId));
                channel.basicNack(deliveryTag, false, false);
            }
        } catch (Exception ex) {
            log.error("Non-retryable error processing notification eventId={}, routing to DLQ type={}",
                    PiiMasker.sanitizeLog(eventId),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
            channel.basicNack(deliveryTag, false, false);
        }
    }

    static String resolveMaskedRecipient(NotificationPayload payload) {
        if (!isBlank(payload.recipientPhone())) {
            return PiiMasker.maskPhone(payload.recipientPhone());
        }
        if (!isBlank(payload.recipientAccountNumber())) {
            return PiiMasker.maskAccountNumber(payload.recipientAccountNumber());
        }
        if (!isBlank(payload.recipientEmail())) {
            return PiiMasker.maskEmail(payload.recipientEmail());
        }
        return "****";
    }

    static String maskEmbeddedPii(String input) {
        if (input == null) {
            return "";
        }
        String maskedPhones = replaceMatches(PHONE_PATTERN, input, PiiMasker::maskPhone);
        return replaceMatches(ACCOUNT_PATTERN, maskedPhones, PiiMasker::maskAccountNumber);
    }

    private static String replaceMatches(
            Pattern pattern,
            String input,
            Function<String, String> masker) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder sb = new StringBuilder(input.length());
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(masker.apply(matcher.group(1))));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static int extractRetryCount(MessageProperties props) {
        Object header = props.getHeaders().get(RETRY_HEADER);
        if (header instanceof Number num) {
            return num.intValue();
        }
        return 0;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
