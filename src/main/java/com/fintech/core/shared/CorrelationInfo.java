package com.fintech.core.shared;

import java.util.UUID;

public record CorrelationInfo(String correlationId, UUID actorId) {

    public CorrelationInfo {
        if (correlationId == null || correlationId.isBlank()) {
            throw new IllegalArgumentException("correlationId must not be blank");
        }
    }

    public CorrelationInfo withActorId(UUID newActorId) {
        return new CorrelationInfo(correlationId, newActorId);
    }
}
