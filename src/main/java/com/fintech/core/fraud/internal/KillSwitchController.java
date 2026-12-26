package com.fintech.core.fraud.internal;

import com.fintech.core.fraud.KillSwitchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/kill-switch")
public class KillSwitchController {

    private final KillSwitchService killSwitchService;

    public KillSwitchController(KillSwitchService killSwitchService) {
        this.killSwitchService = killSwitchService;
    }

    @PostMapping("/nip")
    @PreAuthorize("hasAnyRole('ADMIN', 'COMPLIANCE_OFFICER')")
    public ResponseEntity<NipKillSwitchResponse> updateNipKillSwitch(
            @Valid @RequestBody NipKillSwitchRequest request) {
        killSwitchService.setNipOutboundHalted(request.halted());
        return ResponseEntity.ok(new NipKillSwitchResponse(killSwitchService.isNipOutboundHalted()));
    }

    public record NipKillSwitchRequest(@NotNull Boolean halted) {
    }

    public record NipKillSwitchResponse(boolean nipOutboundHalted) {
    }
}
