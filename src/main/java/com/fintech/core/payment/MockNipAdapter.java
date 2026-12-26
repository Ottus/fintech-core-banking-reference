package com.fintech.core.payment;

import com.fintech.core.transfer.OutboundTransferRequestedEvent;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class MockNipAdapter implements PaymentGateway {

    public enum Mode {
        SUCCESS,
        TIMEOUT,
        FAILED
    }

    private final AtomicReference<Mode> outboundMode = new AtomicReference<>(Mode.SUCCESS);
    private final AtomicReference<Mode> tsqMode = new AtomicReference<>(Mode.SUCCESS);

    public void setMode(Mode mode) {
        Objects.requireNonNull(mode, "mode must not be null");
        outboundMode.set(mode);
        tsqMode.set(mode);
    }

    public void setOutboundMode(Mode mode) {
        outboundMode.set(Objects.requireNonNull(mode, "mode must not be null"));
    }

    public void setTsqMode(Mode mode) {
        tsqMode.set(Objects.requireNonNull(mode, "mode must not be null"));
    }

    public Mode getOutboundMode() {
        return outboundMode.get();
    }

    public Mode getTsqMode() {
        return tsqMode.get();
    }

    public void reset() {
        setMode(Mode.SUCCESS);
    }

    @Override
    public NameEnquiryResult nameEnquiry(String bankCode, String accountNumber) {
        boolean valid = bankCode != null
                && !bankCode.isBlank()
                && accountNumber != null
                && accountNumber.matches("^\\d{10}$");
        if (!valid) {
            return new NameEnquiryResult(false, null, bankCode, accountNumber, null);
        }
        return new NameEnquiryResult(
                true,
                "NEQ-" + bankCode.trim() + "-" + accountNumber.trim(),
                bankCode.trim(),
                accountNumber.trim(),
                "VERIFIED BENEFICIARY");
    }

    @Override
    public NipTransferResult sendOutboundTransfer(OutboundTransferRequestedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        return resultForMode(outboundMode.get(), "NIP-SESS-" + event.transferId());
    }

    @Override
    public NipTransferResult queryTransactionStatus(UUID transferId, String nipSessionId) {
        Objects.requireNonNull(transferId, "transferId must not be null");
        String resolvedSession = (nipSessionId == null || nipSessionId.isBlank())
                ? "NIP-SESS-" + transferId
                : nipSessionId;
        return resultForMode(tsqMode.get(), resolvedSession);
    }

    private static NipTransferResult resultForMode(Mode mode, String sessionId) {
        return switch (mode) {
            case SUCCESS -> new NipTransferResult(
                    NipTransferResult.Status.SUCCESS,
                    sessionId,
                    "00",
                    "Approved or completed successfully");
            case TIMEOUT -> new NipTransferResult(
                    NipTransferResult.Status.TIMEOUT,
                    sessionId,
                    "97",
                    "Timeout waiting for NIP processor response");
            case FAILED -> new NipTransferResult(
                    NipTransferResult.Status.FAILED,
                    sessionId,
                    "51",
                    "NIP transfer declined");
        };
    }
}
