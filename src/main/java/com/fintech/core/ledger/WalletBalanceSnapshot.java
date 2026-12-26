package com.fintech.core.ledger;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record WalletBalanceSnapshot(
        Long walletId,
        UUID ledgerAccountId,
        CurrencyCode currency,
        BigDecimal walletBalance) {

    public WalletBalanceSnapshot {
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(walletBalance, "walletBalance must not be null");
    }
}
