package com.fintech.core.wallet.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.Role;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component("walletSecurity")
public class WalletSecurity {

    private final WalletRepository walletRepository;

    public WalletSecurity(WalletRepository walletRepository) {
        this.walletRepository = walletRepository;
    }

    public boolean canAccessWallet(Long walletId, Authentication authentication) {
        if (walletId == null || authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        if (!(authentication.getPrincipal() instanceof AuthenticatedActor actor)) {
            return false;
        }
        WalletEntity wallet = walletRepository.findById(walletId).orElse(null);
        if (wallet == null) {
            return false;
        }
        if (actor.role() == Role.ADMIN || actor.role() == Role.TELLER) {
            return true;
        }
        return actor.role() == Role.CUSTOMER && wallet.getOwnerUserId().equals(actor.userId());
    }
}
