package com.fintech.core.fraud;

import com.fintech.core.auth.KycTier;
import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.UUID;

public interface FraudCheckApi {

    VelocityReservation reserveTransfer(UUID actorId, KycTier tier, BigDecimal amount, CurrencyCode currency);

    /**
     * Releases only the daily amount reservation for a definitively rolled-back transfer.
     * Hourly attempt counts remain burned to prevent unlimited balance-probing.
     */
    void releaseReservation(VelocityReservation reservation);
}
