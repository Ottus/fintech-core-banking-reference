package com.fintech.core.openbanking.internal;

import com.fintech.core.openbanking.ConsentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "consents", schema = "openbanking")
public class ConsentEntity {

    @Id
    private UUID id;

    @Column(name = "customer_user_id", nullable = false)
    private UUID customerUserId;

    @Column(name = "tpp_id", nullable = false, length = 80)
    private String tppId;

    @Column(name = "scopes", nullable = false, length = 255)
    private String scopes;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ConsentStatus status;

    @Column(name = "provider_token_masked", length = 100)
    private String providerTokenMasked;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ConsentEntity() {
    }

    public ConsentEntity(
            UUID id,
            UUID customerUserId,
            String tppId,
            String scopes,
            ConsentStatus status,
            String providerTokenMasked,
            Instant expiresAt,
            Instant revokedAt,
            Instant createdAt) {
        this.id = id;
        this.customerUserId = customerUserId;
        this.tppId = tppId;
        this.scopes = scopes;
        this.status = status;
        this.providerTokenMasked = providerTokenMasked;
        this.expiresAt = expiresAt;
        this.revokedAt = revokedAt;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerUserId() {
        return customerUserId;
    }

    public String getTppId() {
        return tppId;
    }

    public String getScopes() {
        return scopes;
    }

    public ConsentStatus getStatus() {
        return status;
    }

    public String getProviderTokenMasked() {
        return providerTokenMasked;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void revoke(Instant revokedAt) {
        this.status = ConsentStatus.REVOKED;
        this.revokedAt = revokedAt;
    }

    public void markExpired() {
        this.status = ConsentStatus.EXPIRED;
    }
}
