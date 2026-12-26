package com.fintech.core.payment.internal;

import com.fintech.core.payment.NipTransferResult;
import com.fintech.core.payment.PaymentGateway;
import com.fintech.core.payment.internal.PaymentAuditService.PaymentAuditEvent;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.OutboundTransferRequestedEvent;
import com.fintech.core.transfer.TransferPublicApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
public class NipOutboundListener {

    private static final Logger log = LoggerFactory.getLogger(NipOutboundListener.class);
    private static final long IN_FLIGHT_TSQ_GRACE_SECONDS = 60L;
    private static final long INITIAL_TSQ_DELAY_MILLIS = 1_000L;

    private final PaymentGateway paymentGateway;
    private final NipTransactionRepository nipTransactionRepository;
    private final TransferPublicApi transferPublicApi;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate requiresNewTx;

    public NipOutboundListener(
            PaymentGateway paymentGateway,
            NipTransactionRepository nipTransactionRepository,
            TransferPublicApi transferPublicApi,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager) {
        this.paymentGateway = paymentGateway;
        this.nipTransactionRepository = nipTransactionRepository;
        this.transferPublicApi = transferPublicApi;
        this.eventPublisher = eventPublisher;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @ApplicationModuleListener
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onOutboundTransferRequested(OutboundTransferRequestedEvent event) {
        boolean shouldDispatch = Boolean.TRUE.equals(requiresNewTx.execute(status -> ensurePendingRecord(event)));
        if (!shouldDispatch) {
            return;
        }

        NipTransferResult result;
        String failureReason = null;
        try {
            result = paymentGateway.sendOutboundTransfer(event);
        } catch (Exception ex) {
            log.warn("NIP outbound call threw exception transferId={} type={}",
                    PiiMasker.sanitizeLog(event.transferId().toString()),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
            result = new NipTransferResult(
                    NipTransferResult.Status.TIMEOUT,
                    null,
                    "97",
                    "Outbound gateway exception: " + ex.getClass().getSimpleName());
            failureReason = result.message();
        }

        NipTransferResult finalResult = result;
        String finalReason = failureReason != null ? failureReason : result.message();
        requiresNewTx.executeWithoutResult(status -> applyOutboundOutcome(event, finalResult, finalReason));
    }

    private boolean ensurePendingRecord(OutboundTransferRequestedEvent event) {
        Optional<NipTransactionEntity> existing = nipTransactionRepository.findByTransferIdForUpdate(event.transferId());
        if (existing.isPresent()) {
            NipTransactionEntity tx = existing.get();
            if (tx.getStatus() == NipTransactionStatus.PENDING) {
                tx.setNextTsqAt(Instant.now().plusSeconds(IN_FLIGHT_TSQ_GRACE_SECONDS));
                nipTransactionRepository.save(tx);
                return true;
            }
            return false;
        }

        Instant now = Instant.now();
        NipTransactionEntity entity = new NipTransactionEntity(
                UUID.randomUUID(),
                event.transferId(),
                null,
                event.nameEnquiryRef(),
                event.destBankCode(),
                event.destAccountNumber(),
                event.amount(),
                event.currency(),
                NipTransactionStatus.PENDING,
                0,
                now.plusSeconds(IN_FLIGHT_TSQ_GRACE_SECONDS),
                null,
                now,
                now);
        try {
            nipTransactionRepository.saveAndFlush(entity);
            return true;
        } catch (DataIntegrityViolationException ex) {
            Optional<NipTransactionEntity> raced = nipTransactionRepository.findByTransferId(event.transferId());
            return raced.isPresent() && raced.get().getStatus() == NipTransactionStatus.PENDING;
        }
    }

    private void applyOutboundOutcome(
            OutboundTransferRequestedEvent event,
            NipTransferResult result,
            String reason) {
        NipTransactionEntity tx = nipTransactionRepository.findByTransferIdForUpdate(event.transferId())
                .orElseThrow(() -> new IllegalStateException(
                        "Missing nip_transactions row for transferId=" + event.transferId()));

        if (tx.getStatus() == NipTransactionStatus.SUCCESS || tx.getStatus() == NipTransactionStatus.FAILED) {
            return;
        }

        Instant now = Instant.now();
        tx.setAttemptCount(tx.getAttemptCount() + 1);
        tx.setUpdatedAt(now);
        if (result.nipSessionId() != null && !result.nipSessionId().isBlank()) {
            tx.setNipSessionId(result.nipSessionId());
        }

        switch (result.status()) {
            case SUCCESS -> {
                tx.setStatus(NipTransactionStatus.SUCCESS);
                tx.setNextTsqAt(null);
                tx.setLastError(null);
                nipTransactionRepository.save(tx);
                transferPublicApi.markCompletedFromNip(event.transferId(), tx.getNipSessionId());
                eventPublisher.publishEvent(new PaymentAuditEvent(
                        event.actorId().toString(),
                        "NIP_OUTBOUND_COMPLETED",
                        "{\"transferId\":\"" + event.transferId() + "\",\"nipSessionId\":\""
                                + PiiMasker.sanitizeLog(tx.getNipSessionId()) + "\"}"));
            }
            case TIMEOUT -> {
                tx.setStatus(NipTransactionStatus.PENDING_RECONCILIATION);
                tx.setNextTsqAt(now.plusMillis(INITIAL_TSQ_DELAY_MILLIS));
                tx.setLastError(truncate(reason, 255));
                nipTransactionRepository.save(tx);
                transferPublicApi.markPendingReconciliation(event.transferId(), truncate(reason, 255));
                eventPublisher.publishEvent(new PaymentAuditEvent(
                        event.actorId().toString(),
                        "NIP_OUTBOUND_TIMEOUT",
                        "{\"transferId\":\"" + event.transferId() + "\"}"));
            }
            case FAILED -> {
                tx.setStatus(NipTransactionStatus.PENDING_RECONCILIATION);
                tx.setNextTsqAt(now);
                tx.setLastError(truncate(reason, 255));
                nipTransactionRepository.save(tx);
                transferPublicApi.markPendingReconciliation(event.transferId(), truncate(reason, 255));
                tx.setStatus(NipTransactionStatus.FAILED);
                tx.setNextTsqAt(null);
                nipTransactionRepository.save(tx);
                transferPublicApi.refundFailedNipTransfer(event.transferId(), truncate(reason, 255));
                eventPublisher.publishEvent(new PaymentAuditEvent(
                        event.actorId().toString(),
                        "NIP_OUTBOUND_FAILED_REFUNDED",
                        "{\"transferId\":\"" + event.transferId() + "\"}"));
            }
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String sanitized = PiiMasker.sanitizeLog(value);
        return sanitized.length() <= maxLen ? sanitized : sanitized.substring(0, maxLen);
    }
}
