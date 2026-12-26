package com.fintech.core.transfer.internal;

public enum IdempotencyStatus {
    PENDING,
    COMPLETED,
    FAILED,
    RETRYABLE
}
