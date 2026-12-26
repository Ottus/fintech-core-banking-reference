package com.fintech.core.payment.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "webhook_events", schema = "payment")
public class WebhookEventEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "webhook_event_id", nullable = false, unique = true, length = 120)
    private String webhookEventId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "payload_hash", nullable = false, length = 64)
    private String payloadHash;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    protected WebhookEventEntity() {
    }

    public WebhookEventEntity(UUID id, String webhookEventId, String payloadHash, Instant receivedAt) {
        this.id = id;
        this.webhookEventId = webhookEventId;
        this.payloadHash = payloadHash;
        this.receivedAt = receivedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getWebhookEventId() {
        return webhookEventId;
    }

    public String getPayloadHash() {
        return payloadHash;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
