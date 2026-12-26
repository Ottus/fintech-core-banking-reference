package com.fintech.core.auth.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.auth.NinStatus;
import com.fintech.core.auth.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "app_users", schema = "auth")
public class AppUserEntity {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Role role;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_tier", nullable = false, length = 20)
    private KycTier kycTier;

    @Enumerated(EnumType.STRING)
    @Column(name = "nin_status", nullable = false, length = 20)
    private NinStatus ninStatus;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "nin_hmac_blind_index", length = 64)
    private String ninHmacBlindIndex;

    @Column(name = "nin_encrypted", columnDefinition = "TEXT")
    private String ninEncrypted;

    @Column(name = "token_version", nullable = false)
    private long tokenVersion;

    @Column(name = "tokens_valid_after")
    private Instant tokensValidAfter;

    @Column(name = "cooldown_until")
    private Instant cooldownUntil;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected AppUserEntity() {
    }

    public AppUserEntity(
            UUID id,
            String email,
            String passwordHash,
            Role role,
            KycTier kycTier,
            NinStatus ninStatus,
            String ninHmacBlindIndex,
            String ninEncrypted,
            Instant createdAt) {
        this.id = id;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
        this.kycTier = kycTier;
        this.ninStatus = ninStatus;
        this.ninHmacBlindIndex = ninHmacBlindIndex;
        this.ninEncrypted = ninEncrypted;
        this.tokenVersion = 0L;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public Role getRole() {
        return role;
    }

    public KycTier getKycTier() {
        return kycTier;
    }

    public NinStatus getNinStatus() {
        return ninStatus;
    }

    public String getNinHmacBlindIndex() {
        return ninHmacBlindIndex;
    }

    public String getNinEncrypted() {
        return ninEncrypted;
    }

    public long getTokenVersion() {
        return tokenVersion;
    }

    public Instant getTokensValidAfter() {
        return tokensValidAfter;
    }

    public Instant getCooldownUntil() {
        return cooldownUntil;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }

    public void setNinStatus(NinStatus ninStatus) {
        this.ninStatus = ninStatus;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public void setKycTier(KycTier kycTier) {
        this.kycTier = kycTier;
    }
}
