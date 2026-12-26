package com.fintech.core.auth;

import java.time.Instant;
import java.util.UUID;

public interface AuthPublicApi {

    AuthenticatedActor getActor(UUID userId);

    void requireVerifiedNin(UUID userId);

    boolean isSessionRevoked(UUID userId, UUID sessionId, Instant issuedAt);
}
