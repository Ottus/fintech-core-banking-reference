package com.fintech.core.fraud.internal;

import com.fintech.core.auth.KycTier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface VelocityRuleRepository extends JpaRepository<VelocityRuleEntity, UUID> {

    Optional<VelocityRuleEntity> findByKycTier(KycTier kycTier);
}
