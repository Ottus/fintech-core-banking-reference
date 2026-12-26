package com.fintech.core.fraud.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "aml_alerts", schema = "fraud")
public class AmlAlertEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "alert_type", nullable = false, length = 50)
    private String alertType;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "transfer_id")
    private UUID transferId;

    @Column(name = "risk_score", nullable = false)
    private int riskScore;

    @Column(name = "rule_triggered", nullable = false, length = 80)
    private String ruleTriggered;

    @Column(name = "goaml_report_code", length = 30)
    private String goamlReportCode;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AmlAlertEntity() {
    }

    public AmlAlertEntity(
            UUID id,
            String alertType,
            UUID actorId,
            UUID transferId,
            int riskScore,
            String ruleTriggered,
            String goamlReportCode,
            String status,
            Instant createdAt) {
        this.id = id;
        this.alertType = alertType;
        this.actorId = actorId;
        this.transferId = transferId;
        this.riskScore = riskScore;
        this.ruleTriggered = ruleTriggered;
        this.goamlReportCode = goamlReportCode;
        this.status = status;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getAlertType() {
        return alertType;
    }

    public UUID getActorId() {
        return actorId;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public int getRiskScore() {
        return riskScore;
    }

    public String getRuleTriggered() {
        return ruleTriggered;
    }

    public String getGoamlReportCode() {
        return goamlReportCode;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
