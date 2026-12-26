package com.fintech.core.ledger;

import com.fintech.core.shared.DomainExceptions.BadRequestException;

import java.util.List;
import java.util.Objects;

public record PostingCommand(
        String referenceId,
        String journalType,
        String description,
        List<JournalLine> lines) {

    public PostingCommand {
        if (referenceId == null || referenceId.isBlank()) {
            throw new BadRequestException("referenceId must not be blank");
        }
        if (journalType == null || journalType.isBlank()) {
            throw new BadRequestException("journalType must not be blank");
        }
        Objects.requireNonNull(lines, "lines must not be null");
        lines = List.copyOf(lines);
        if (lines.size() < 2) {
            throw new BadRequestException("Journal must contain at least 2 lines");
        }
    }
}
