package com.fintech.core.ledger.internal;

import com.fintech.core.ledger.EntryType;
import com.fintech.core.shared.CurrencyCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ledger_entries", schema = "ledger")
public class LedgerEntryEntity {

    @Id
    private UUID id;

    @Column(name = "journal_id", nullable = false)
    private UUID journalId;

    @Column(name = "ledger_account_id", nullable = false)
    private UUID ledgerAccountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 10)
    private EntryType entryType;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntryEntity() {
    }

    public LedgerEntryEntity(
            UUID id,
            UUID journalId,
            UUID ledgerAccountId,
            EntryType entryType,
            BigDecimal amount,
            CurrencyCode currency,
            Instant createdAt) {
        this.id = id;
        this.journalId = journalId;
        this.ledgerAccountId = ledgerAccountId;
        this.entryType = entryType;
        this.amount = amount;
        this.currency = currency.name();
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getJournalId() {
        return journalId;
    }

    public UUID getLedgerAccountId() {
        return ledgerAccountId;
    }

    public EntryType getEntryType() {
        return entryType;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public CurrencyCode getCurrency() {
        return CurrencyCode.valueOf(currency.trim());
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
