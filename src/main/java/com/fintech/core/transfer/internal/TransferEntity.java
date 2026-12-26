package com.fintech.core.transfer.internal;

import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.transfer.TransferStatus;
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
@Table(name = "transfers", schema = "transfer")
public class TransferEntity {

    @Id
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Column(name = "actor_id", nullable = false)
    private UUID actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "transfer_type", nullable = false, length = 20)
    private TransferType transferType;

    @Column(name = "source_wallet_id", nullable = false)
    private Long sourceWalletId;

    @Column(name = "dest_wallet_id")
    private Long destWalletId;

    @Column(name = "dest_bank_code", length = 10)
    private String destBankCode;

    @Column(name = "dest_account_number", length = 20)
    private String destAccountNumber;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal fee;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private CurrencyCode currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private TransferStatus status;

    @Column(name = "fencing_token", nullable = false)
    private long fencingToken;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected TransferEntity() {
    }

    public TransferEntity(
            UUID id,
            String idempotencyKey,
            UUID actorId,
            TransferType transferType,
            Long sourceWalletId,
            Long destWalletId,
            String destBankCode,
            String destAccountNumber,
            BigDecimal amount,
            BigDecimal fee,
            CurrencyCode currency,
            TransferStatus status,
            Instant now) {
        this.id = id;
        this.idempotencyKey = idempotencyKey;
        this.actorId = actorId;
        this.transferType = transferType;
        this.sourceWalletId = sourceWalletId;
        this.destWalletId = destWalletId;
        this.destBankCode = destBankCode;
        this.destAccountNumber = destAccountNumber;
        this.amount = amount;
        this.fee = fee;
        this.currency = currency;
        this.status = status;
        this.fencingToken = 0L;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getActorId() {
        return actorId;
    }

    public TransferType getTransferType() {
        return transferType;
    }

    public Long getSourceWalletId() {
        return sourceWalletId;
    }

    public Long getDestWalletId() {
        return destWalletId;
    }

    public String getDestBankCode() {
        return destBankCode;
    }

    public String getDestAccountNumber() {
        return destAccountNumber;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getFee() {
        return fee;
    }

    public CurrencyCode getCurrency() {
        return currency;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public long getFencingToken() {
        return fencingToken;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
