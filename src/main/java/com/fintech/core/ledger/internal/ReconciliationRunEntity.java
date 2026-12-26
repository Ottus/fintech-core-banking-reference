package com.fintech.core.ledger.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reconciliation_runs", schema = "ledger")
public class ReconciliationRunEntity {

    @Id
    private UUID id;

    @Column(name = "run_window_start", nullable = false)
    private Instant runWindowStart;

    @Column(name = "run_window_end", nullable = false)
    private Instant runWindowEnd;

    @Column(name = "status", nullable = false, length = 30)
    private String status;

    @Column(name = "drift_count", nullable = false)
    private int driftCount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details", nullable = false, columnDefinition = "jsonb")
    private String details;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ReconciliationRunEntity() {
    }

    public UUID getId() {
        return id;
    }

    public Instant getRunWindowStart() {
        return runWindowStart;
    }

    public Instant getRunWindowEnd() {
        return runWindowEnd;
    }

    public String getStatus() {
        return status;
    }

    public int getDriftCount() {
        return driftCount;
    }

    public String getDetails() {
        return details;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
