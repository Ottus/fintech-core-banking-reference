package com.fintech.core.transfer;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.UUID;

public record OutboundTransferRequestedEvent(
        UUID transferId,
        UUID actorId,
        Long sourceWalletId,
        String destBankCode,
        String destAccountNumber,
        String nameEnquiryRef,
        BigDecimal amount,
        CurrencyCode currency) {
}
