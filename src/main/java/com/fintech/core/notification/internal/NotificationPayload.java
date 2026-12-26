package com.fintech.core.notification.internal;

public record NotificationPayload(
        String eventId,
        String channel,
        String recipientAccountNumber,
        String recipientPhone,
        String recipientEmail,
        String subject,
        String body) {
}
