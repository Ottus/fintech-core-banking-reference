package com.fintech.core.ledger.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/reconciliation")
public class ReconciliationController {

    private final ReconciliationJob reconciliationJob;

    public ReconciliationController(ReconciliationJob reconciliationJob) {
        this.reconciliationJob = reconciliationJob;
    }

    @PostMapping("/run")
    @PreAuthorize("hasAnyRole('ADMIN', 'COMPLIANCE_OFFICER')")
    public ResponseEntity<ReconciliationRunResponse> runReconciliation(
            @Valid @RequestBody(required = false) ReconciliationRunRequest request) {
        Instant windowEnd;
        Instant windowStart;
        if (request == null) {
            windowEnd = Instant.now().truncatedTo(ChronoUnit.MINUTES);
            windowStart = windowEnd.minus(15, ChronoUnit.MINUTES);
        } else {
            windowStart = request.windowStart();
            windowEnd = request.windowEnd();
        }

        ReconciliationRunEntity entity = reconciliationJob.reconcile(windowStart, windowEnd);
        return ResponseEntity.ok(new ReconciliationRunResponse(
                entity.getId(),
                entity.getRunWindowStart(),
                entity.getRunWindowEnd(),
                entity.getStatus(),
                entity.getDriftCount(),
                entity.getDetails(),
                entity.getCreatedAt()));
    }

    public record ReconciliationRunRequest(
            @NotNull Instant windowStart,
            @NotNull Instant windowEnd) {
    }

    public record ReconciliationRunResponse(
            UUID id,
            Instant runWindowStart,
            Instant runWindowEnd,
            String status,
            int driftCount,
            String details,
            Instant createdAt) {
    }
}
