package com.fintech.core.transfer.internal;

import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.transfer.TransferStatus;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class TransferDtos {

    private TransferDtos() {
    }

    public record CreateTransferRequest(
            @NotNull TransferType transferType,
            @NotNull Long sourceWalletId,
            Long destWalletId,
            @Size(max = 10) @Pattern(regexp = "^[0-9]{3,10}$") String destBankCode,
            @Size(max = 20) @Pattern(regexp = "^[0-9]{10,20}$") String destAccountNumber,
            @Size(max = 100) String nameEnquiryRef,
            @NotNull @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @NotNull CurrencyCode currency,
            @Size(max = 255) String description) {
    }

    public record TransferResponse(
            UUID transferId,
            String idempotencyKey,
            UUID actorId,
            TransferType transferType,
            Long sourceWalletId,
            Long destWalletId,
            String destBankCode,
            String destAccountNumber,
            BigDecimal amount,
            BigDecimal fee,
            CurrencyCode currency,
            TransferStatus status,
            Instant createdAt,
            Instant updatedAt) {

        public static TransferResponse fromEntity(TransferEntity entity) {
            return new TransferResponse(
                    entity.getId(),
                    entity.getIdempotencyKey(),
                    entity.getActorId(),
                    entity.getTransferType(),
                    entity.getSourceWalletId(),
                    entity.getDestWalletId(),
                    entity.getDestBankCode(),
                    entity.getDestAccountNumber(),
                    entity.getAmount(),
                    entity.getFee(),
                    entity.getCurrency(),
                    entity.getStatus(),
                    entity.getCreatedAt(),
                    entity.getUpdatedAt());
        }
    }
}
