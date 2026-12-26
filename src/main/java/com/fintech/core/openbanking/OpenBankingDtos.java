package com.fintech.core.openbanking;

import com.fintech.core.shared.CurrencyCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class OpenBankingDtos {

    private OpenBankingDtos() {
    }

    public record CreateConsentRequest(
            @NotBlank @Size(max = 80) String tppId,
            @NotBlank @Size(max = 255) String scopes,
            Instant expiresAt) {
    }

    public record ConsentResponse(
            UUID consentId,
            UUID customerUserId,
            String tppId,
            String scopes,
            ConsentStatus status,
            String providerTokenMasked,
            Instant expiresAt,
            Instant revokedAt,
            Instant createdAt) {
    }

    public record AccountSummaryResponse(
            UUID consentId,
            Long walletId,
            UUID walletPublicId,
            String maskedAccountReference,
            String maskedProviderToken,
            String providerName,
            String tppId,
            String scopes,
            CurrencyCode currency,
            BigDecimal availableBalance,
            String walletStatus,
            String kycTier,
            Instant retrievedAt) {
    }

    public record ProviderConsentGrant(
            String providerTokenMasked,
            String providerStatus) {
    }

    public record ProviderAccountProjection(
            String maskedAccountReference,
            String maskedProviderToken,
            String providerName) {
    }
}
