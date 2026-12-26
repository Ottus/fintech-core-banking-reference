package com.fintech.core.transfer;

import java.util.UUID;

public interface TransferPublicApi {

    void markCompletedFromNip(UUID transferId, String nipSessionId);

    void markPendingReconciliation(UUID transferId, String reason);

    void refundFailedNipTransfer(UUID transferId, String reason);
}
