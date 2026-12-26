package com.fintech.core.wallet.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.wallet.internal.WalletDtos.CreateWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.FreezeWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.FundWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.WalletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    public ResponseEntity<WalletResponse> createWallet(
            @Valid @RequestBody CreateWalletRequest request,
            @AuthenticationPrincipal AuthenticatedActor actor) {
        WalletResponse response = walletService.createWallet(request, actor);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{id}/fund")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    public ResponseEntity<WalletResponse> fundWallet(
            @PathVariable("id") Long id,
            @Valid @RequestBody FundWalletRequest request,
            @AuthenticationPrincipal AuthenticatedActor actor) {
        return ResponseEntity.ok(walletService.fundWallet(id, request, actor));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@walletSecurity.canAccessWallet(#id, authentication)")
    public ResponseEntity<WalletResponse> getWallet(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal AuthenticatedActor actor) {
        return ResponseEntity.ok(walletService.getWallet(id, actor));
    }

    @PostMapping("/{id}/freeze")
    @PreAuthorize("hasAnyRole('ADMIN', 'COMPLIANCE_OFFICER')")
    public ResponseEntity<WalletResponse> freezeWallet(
            @PathVariable("id") Long id,
            @Valid @RequestBody(required = false) FreezeWalletRequest request,
            @AuthenticationPrincipal AuthenticatedActor actor) {
        return ResponseEntity.ok(walletService.freezeWallet(id, request, actor));
    }
}
