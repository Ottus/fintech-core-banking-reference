package com.fintech.core.transfer;

public enum TransferStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED,
    FAILED_REFUNDED,
    PENDING_RECONCILIATION,
    REVERSED
}
