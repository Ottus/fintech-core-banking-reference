package com.fintech.core.auth;

import java.util.Objects;
import java.util.UUID;

public record AuthenticatedActor(
        UUID userId,
        String email,
        Role role,
        KycTier kycTier,
        UUID sessionId) {

    public AuthenticatedActor {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        Objects.requireNonNull(role, "role must not be null");
        Objects.requireNonNull(kycTier, "kycTier must not be null");
        Objects.requireNonNull(sessionId, "sessionId must not be null");
    }
}
