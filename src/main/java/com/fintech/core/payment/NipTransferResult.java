package com.fintech.core.payment;

public record NipTransferResult(
        Status status,
        String nipSessionId,
        String responseCode,
        String message) {

    public enum Status {
        SUCCESS,
        TIMEOUT,
        FAILED
    }
}
