package com.fintech.core.fraud;

import java.util.UUID;

/**
 * Public cross-module API for consuming approved dual-control (maker-checker) requests.
 */
public interface MakerCheckerApi {

    /**
     * Atomically verifies and consumes an APPROVED, unexpired request matching the expected
     * action type, target id, and payload fields. Throws 403/409 on any mismatch or replay.
     */
    void consumeApprovedRequest(UUID approvalId, String expectedActionType, String expectedTargetId, java.util.function.Consumer<String> payloadValidator);
}
