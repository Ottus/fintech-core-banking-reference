package com.fintech.core.transfer.internal;

import com.fintech.core.shared.Money;
import com.fintech.core.transfer.internal.TransferDtos.CreateTransferRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

public final class RequestHasher {

    private RequestHasher() {
    }

    public static String hash(UUID actorId, CreateTransferRequest request, Money normalizedMoney) {
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(normalizedMoney, "normalizedMoney must not be null");

        String canonical = String.join("|",
                actorId.toString(),
                request.transferType().name(),
                String.valueOf(request.sourceWalletId()),
                request.destWalletId() != null ? request.destWalletId().toString() : "",
                normalize(request.destBankCode()),
                normalize(request.destAccountNumber()),
                normalizedMoney.amount().toPlainString(),
                normalizedMoney.currency().name());

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
