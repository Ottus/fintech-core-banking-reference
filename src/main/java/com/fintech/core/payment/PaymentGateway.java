package com.fintech.core.payment;

import com.fintech.core.transfer.OutboundTransferRequestedEvent;

import java.util.UUID;

public interface PaymentGateway {

    NameEnquiryResult nameEnquiry(String bankCode, String accountNumber);

    NipTransferResult sendOutboundTransfer(OutboundTransferRequestedEvent event);

    NipTransferResult queryTransactionStatus(UUID transferId, String nipSessionId);
}
