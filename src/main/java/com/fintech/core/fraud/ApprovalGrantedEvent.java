package com.fintech.core.fraud;

import java.time.Instant;
import java.util.UUID;

public record ApprovalGrantedEvent(
        UUID approvalId,
        String actionType,
        String targetId,
        String payloadJson,
        UUID makerId,
        UUID checkerId,
        Instant decidedAt) {
}
