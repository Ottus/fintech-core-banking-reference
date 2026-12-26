package com.fintech.core.ledger.internal;

import com.fintech.core.shared.CurrencyCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "journals", schema = "ledger")
public class JournalEntity {

    @Id
    private UUID id;

    @Column(name = "reference_id", nullable = false, length = 100)
    private String referenceId;

    @Column(name = "journal_type", nullable = false, length = 40)
    private String journalType;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected JournalEntity() {
    }

    public JournalEntity(
            UUID id,
            String referenceId,
            String journalType,
            CurrencyCode currency,
            String description,
            Instant createdAt) {
        this.id = id;
        this.referenceId = referenceId;
        this.journalType = journalType;
        this.currency = currency.name();
        this.description = description;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getReferenceId() {
        return referenceId;
    }

    public String getJournalType() {
        return journalType;
    }

    public CurrencyCode getCurrency() {
        return CurrencyCode.valueOf(currency.trim());
    }

    public String getDescription() {
        return description;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
