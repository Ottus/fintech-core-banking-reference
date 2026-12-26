package com.fintech.core.ledger;

import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.Money;

import java.util.Objects;
import java.util.UUID;

public record JournalLine(
        UUID ledgerAccountId,
        EntryType entryType,
        Money amount) {

    public JournalLine {
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId must not be null");
        Objects.requireNonNull(entryType, "entryType must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        if (!amount.isPositive()) {
            throw new BadRequestException("Journal line amount must be strictly positive");
        }
    }
}
