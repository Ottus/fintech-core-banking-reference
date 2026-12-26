package com.fintech.core.payment.internal;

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
@Table(name = "nip_transactions", schema = "payment")
public class NipTransactionEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "transfer_id", nullable = false, unique = true, updatable = false)
    private UUID transferId;

    @Column(name = "nip_session_id", length = 100)
    private String nipSessionId;

    @Column(name = "name_enquiry_ref", length = 100)
    private String nameEnquiryRef;

    @Column(name = "dest_bank_code", nullable = false, length = 10)
    private String destBankCode;

    @Column(name = "dest_account_number", nullable = false, length = 20)
    private String destAccountNumber;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private CurrencyCode currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private NipTransactionStatus status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_tsq_at")
    private Instant nextTsqAt;

    @Column(name = "last_error", length = 255)
    private String lastError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected NipTransactionEntity() {
    }

    public NipTransactionEntity(
            UUID id,
            UUID transferId,
            String nipSessionId,
            String nameEnquiryRef,
            String destBankCode,
            String destAccountNumber,
            BigDecimal amount,
            CurrencyCode currency,
            NipTransactionStatus status,
            int attemptCount,
            Instant nextTsqAt,
            String lastError,
            Instant createdAt,
            Instant updatedAt) {
        this.id = id;
        this.transferId = transferId;
        this.nipSessionId = nipSessionId;
        this.nameEnquiryRef = nameEnquiryRef;
        this.destBankCode = destBankCode;
        this.destAccountNumber = destAccountNumber;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.attemptCount = attemptCount;
        this.nextTsqAt = nextTsqAt;
        this.lastError = lastError;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public String getNipSessionId() {
        return nipSessionId;
    }

    public void setNipSessionId(String nipSessionId) {
        this.nipSessionId = nipSessionId;
    }

    public String getNameEnquiryRef() {
        return nameEnquiryRef;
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

    public CurrencyCode getCurrency() {
        return currency;
    }

    public NipTransactionStatus getStatus() {
        return status;
    }

    public void setStatus(NipTransactionStatus status) {
        this.status = status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public void setAttemptCount(int attemptCount) {
        this.attemptCount = attemptCount;
    }

    public Instant getNextTsqAt() {
        return nextTsqAt;
    }

    public void setNextTsqAt(Instant nextTsqAt) {
        this.nextTsqAt = nextTsqAt;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
