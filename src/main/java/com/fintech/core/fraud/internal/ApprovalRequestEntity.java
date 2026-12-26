package com.fintech.core.fraud.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "approval_requests", schema = "fraud")
public class ApprovalRequestEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "action_type", nullable = false, length = 50)
    private String actionType;

    @Column(name = "target_id", nullable = false, length = 100)
    private String targetId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "maker_id", nullable = false, updatable = false)
    private UUID makerId;

    @Column(name = "checker_id")
    private UUID checkerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ApprovalStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    protected ApprovalRequestEntity() {
    }

    public ApprovalRequestEntity(
            UUID id,
            String actionType,
            String targetId,
            String payload,
            UUID makerId,
            ApprovalStatus status,
            Instant expiresAt,
            Instant createdAt) {
        this.id = id;
        this.actionType = actionType;
        this.targetId = targetId;
        this.payload = payload;
        this.makerId = makerId;
        this.status = status;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getActionType() {
        return actionType;
    }

    public String getTargetId() {
        return targetId;
    }

    public String getPayload() {
        return payload;
    }

    public UUID getMakerId() {
        return makerId;
    }

    public UUID getCheckerId() {
        return checkerId;
    }

    public void setCheckerId(UUID checkerId) {
        this.checkerId = checkerId;
    }

    public ApprovalStatus getStatus() {
        return status;
    }

    public void setStatus(ApprovalStatus status) {
        this.status = status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public void setDecidedAt(Instant decidedAt) {
        this.decidedAt = decidedAt;
    }

    public Instant getConsumedAt() {
        return consumedAt;
    }

    public void setConsumedAt(Instant consumedAt) {
        this.consumedAt = consumedAt;
    }
}
