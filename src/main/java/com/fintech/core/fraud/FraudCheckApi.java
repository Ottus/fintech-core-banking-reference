package com.fintech.core.fraud;

import com.fintech.core.auth.KycTier;
import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.UUID;

public interface FraudCheckApi {

    void evaluateTransfer(UUID actorId, KycTier tier, BigDecimal amount, CurrencyCode currency);

    /**
     * Releases a previously reserved velocity increment when the transfer aborts prior to commit.
     */
    void releaseReservation(UUID actorId, BigDecimal amount, CurrencyCode currency);
}
