package com.fintech.core.fraud;

import java.util.UUID;

/**
 * Opaque server-side handle representing a single Redis velocity reservation,
 * pinned to the UTC bucket key captured at reservation time.
 */
public record VelocityReservation(
        UUID reservationId,
        String hourlyBucketKey,
        String dailyBucketKey,
        long amountMinorUnits) {
}
