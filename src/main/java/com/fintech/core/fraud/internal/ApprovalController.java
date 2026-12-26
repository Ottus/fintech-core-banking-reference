package com.fintech.core.fraud.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.fraud.internal.MakerCheckerService.ApprovalResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    private final MakerCheckerService makerCheckerService;

    public ApprovalController(MakerCheckerService makerCheckerService) {
        this.makerCheckerService = makerCheckerService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('TELLER', 'ADMIN')")
    public ResponseEntity<ApprovalResponse> createApproval(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @Valid @RequestBody CreateApprovalRequest request) {
        ApprovalResponse response = makerCheckerService.createApprovalRequest(
                actor.userId(),
                request.actionType(),
                request.targetId(),
                request.payloadJson(),
                request.ttlSeconds());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN', 'COMPLIANCE_OFFICER')")
    public ResponseEntity<ApprovalResponse> approve(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @PathVariable UUID id) {
        return ResponseEntity.ok(makerCheckerService.approveRequest(id, actor.userId()));
    }

    public record CreateApprovalRequest(
            @NotBlank @Size(max = 50) String actionType,
            @NotBlank @Size(max = 100) String targetId,
            @NotBlank String payloadJson,
            Long ttlSeconds) {
    }
}
