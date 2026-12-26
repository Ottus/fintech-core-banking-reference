package com.fintech.core.shared;

import java.util.Optional;
import java.util.UUID;

public final class CorrelationContext {

    public static final ScopedValue<CorrelationInfo> CURRENT = ScopedValue.newInstance();

    private CorrelationContext() {
    }

    public static Optional<CorrelationInfo> current() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    public static String correlationIdOrDefault() {
        return CURRENT.isBound() ? CURRENT.get().correlationId() : "no-correlation-id";
    }

    public static Optional<UUID> actorId() {
        return CURRENT.isBound() ? Optional.ofNullable(CURRENT.get().actorId()) : Optional.empty();
    }
}
