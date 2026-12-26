package com.fintech.core.transfer;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.UUID;

public interface TransferPublicApi {

    void markCompletedFromNip(UUID transferId, String nipSessionId);

    void markPendingReconciliation(UUID transferId, String reason);

    void refundFailedNipTransfer(UUID transferId, String reason);

    void verifyNipSettlementAmount(UUID transferId, BigDecimal amount, CurrencyCode currency);
}
