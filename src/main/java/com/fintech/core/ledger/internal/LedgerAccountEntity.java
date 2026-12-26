package com.fintech.core.ledger.internal;

import com.fintech.core.ledger.AccountClass;
import com.fintech.core.shared.CurrencyCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ledger_accounts", schema = "ledger")
public class LedgerAccountEntity {

    @Id
    private UUID id;

    @Column(name = "account_code", nullable = false, unique = true, length = 80)
    private String accountCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_class", nullable = false, length = 30)
    private AccountClass accountClass;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Column(name = "allow_negative", nullable = false)
    private boolean allowNegative;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected LedgerAccountEntity() {
    }

    public LedgerAccountEntity(
            UUID id,
            String accountCode,
            AccountClass accountClass,
            CurrencyCode currency,
            BigDecimal balance,
            boolean allowNegative,
            Instant createdAt) {
        this.id = id;
        this.accountCode = accountCode;
        this.accountClass = accountClass;
        this.currency = currency.name();
        this.balance = balance;
        this.allowNegative = allowNegative;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getAccountCode() {
        return accountCode;
    }

    public AccountClass getAccountClass() {
        return accountClass;
    }

    public CurrencyCode getCurrency() {
        return CurrencyCode.valueOf(currency.trim());
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public void setBalance(BigDecimal balance) {
        this.balance = balance;
    }

    public boolean isAllowNegative() {
        return allowNegative;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }
}
