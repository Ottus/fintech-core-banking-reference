package com.fintech.core.transfer;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferCompletedEvent(
        UUID transferId,
        UUID actorId,
        Long sourceWalletId,
        Long destWalletId,
        BigDecimal amount,
        CurrencyCode currency,
        Instant occurredAt) {
}
