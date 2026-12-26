package com.fintech.core.wallet;

import com.fintech.core.auth.KycTier;
import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record WalletSummary(
        Long id,
        UUID publicId,
        UUID ownerUserId,
        UUID ledgerAccountId,
        CurrencyCode currency,
        BigDecimal balance,
        WalletStatus status,
        KycTier kycTier) {

    public WalletSummary {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(publicId, "publicId must not be null");
        Objects.requireNonNull(ownerUserId, "ownerUserId must not be null");
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(balance, "balance must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(kycTier, "kycTier must not be null");
    }
}
