package com.fintech.core.fraud.internal;

import com.fintech.core.auth.KycTier;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "velocity_rules", schema = "fraud")
public class VelocityRuleEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_tier", nullable = false, unique = true, length = 20)
    private KycTier kycTier;

    @Column(name = "max_single_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal maxSingleAmount;

    @Column(name = "daily_amount_cap", nullable = false, precision = 19, scale = 2)
    private BigDecimal dailyAmountCap;

    @Column(name = "hourly_tx_count", nullable = false)
    private int hourlyTxCount;

    protected VelocityRuleEntity() {
    }

    public UUID getId() {
        return id;
    }

    public KycTier getKycTier() {
        return kycTier;
    }

    public BigDecimal getMaxSingleAmount() {
        return maxSingleAmount;
    }

    public BigDecimal getDailyAmountCap() {
        return dailyAmountCap;
    }

    public int getHourlyTxCount() {
        return hourlyTxCount;
    }
}
