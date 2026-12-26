package com.fintech.core.wallet;

import com.fintech.core.auth.AuthenticatedActor;

import java.math.BigDecimal;
import java.util.Optional;

public interface WalletPublicApi {

    WalletSummary getOwnedOrAuthorizedWallet(Long walletId, AuthenticatedActor actor);

    Optional<WalletSummary> findById(Long walletId);

    WalletSummary lockForUpdate(Long walletId);

    WalletSummary lockForUpdateAndVerifyActive(Long walletId);

    void applyBalanceDelta(Long walletId, BigDecimal signedDelta);
}
