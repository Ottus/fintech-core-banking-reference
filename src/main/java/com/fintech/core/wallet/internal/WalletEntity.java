package com.fintech.core.wallet.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.wallet.WalletStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "wallets", schema = "wallet")
public class WalletEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true)
    private UUID publicId;

    @Column(name = "owner_user_id", nullable = false)
    private UUID ownerUserId;

    @Column(name = "ledger_account_id", nullable = false, unique = true)
    private UUID ledgerAccountId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "balance", nullable = false, precision = 19, scale = 2)
    private BigDecimal balance;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private WalletStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_tier", nullable = false, length = 20)
    private KycTier kycTier;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected WalletEntity() {
    }

    public WalletEntity(
            UUID publicId,
            UUID ownerUserId,
            UUID ledgerAccountId,
            CurrencyCode currency,
            BigDecimal balance,
            WalletStatus status,
            KycTier kycTier,
            Instant createdAt) {
        this.publicId = publicId;
        this.ownerUserId = ownerUserId;
        this.ledgerAccountId = ledgerAccountId;
        this.currency = currency.name();
        this.balance = balance;
        this.status = status;
        this.kycTier = kycTier;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public UUID getLedgerAccountId() {
        return ledgerAccountId;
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

    public WalletStatus getStatus() {
        return status;
    }

    public void setStatus(WalletStatus status) {
        this.status = status;
    }

    public KycTier getKycTier() {
        return kycTier;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }
}
