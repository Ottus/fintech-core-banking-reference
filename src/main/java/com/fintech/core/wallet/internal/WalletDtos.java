package com.fintech.core.wallet.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.wallet.WalletStatus;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class WalletDtos {

    private WalletDtos() {
    }

    public record CreateWalletRequest(
            @NotNull UUID ownerUserId,
            @NotNull CurrencyCode currency) {
    }

    public record FundWalletRequest(
            @NotNull @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @NotNull CurrencyCode currency,
            @NotBlank @Size(max = 100) String referenceId,
            @Size(max = 255) String description,
            @NotNull UUID approvalId) {
    }

    public record FreezeWalletRequest(
            @Size(max = 255) String reason) {
    }

    public record WalletResponse(
            Long id,
            UUID publicId,
            UUID ownerUserId,
            UUID ledgerAccountId,
            CurrencyCode currency,
            BigDecimal balance,
            WalletStatus status,
            KycTier kycTier,
            Instant createdAt) {
    }
}
