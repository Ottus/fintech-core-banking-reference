package com.fintech.core.ledger;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record ExternalSettlementRecord(
        UUID transferId,
        BigDecimal amount,
        CurrencyCode currency,
        String status) {

    public ExternalSettlementRecord {
        Objects.requireNonNull(transferId, "transferId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }
}
