package com.fintech.core.transfer.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.transfer.internal.IdempotencyCoordinator.TransferOutcome;
import com.fintech.core.transfer.internal.TransferDtos.CreateTransferRequest;
import com.fintech.core.transfer.internal.TransferDtos.TransferResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transfers")
public class TransferController {

    private final IdempotencyCoordinator idempotencyCoordinator;
    private final TransferService transferService;
    private final JsonMapper jsonMapper;

    public TransferController(
            IdempotencyCoordinator idempotencyCoordinator,
            TransferService transferService,
            JsonMapper jsonMapper) {
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.transferService = transferService;
        this.jsonMapper = jsonMapper;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('CUSTOMER', 'TELLER')")
    public ResponseEntity<Object> createTransfer(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateTransferRequest request) {
        TransferOutcome outcome = idempotencyCoordinator.initiateTransfer(actor, idempotencyKey, request);
        if (outcome.replay()) {
            Object body = outcome.replayJson() != null
                    ? jsonMapper.readTree(outcome.replayJson())
                    : null;
            return ResponseEntity.status(outcome.httpStatus()).body(body);
        }
        return ResponseEntity.status(outcome.httpStatus()).body(outcome.freshResponse());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'TELLER', 'ADMIN')")
    public ResponseEntity<TransferResponse> getTransfer(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @PathVariable("id") UUID transferId) {
        return ResponseEntity.ok(transferService.getTransfer(transferId, actor));
    }
}
