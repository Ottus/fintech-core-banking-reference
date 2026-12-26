package com.fintech.core.payment.internal;

import com.fintech.core.payment.NipTransferResult;
import com.fintech.core.payment.PaymentGateway;
import com.fintech.core.payment.internal.PaymentAuditService.PaymentAuditEvent;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.TransferPublicApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class NipSettlementPoller {

    private static final Logger log = LoggerFactory.getLogger(NipSettlementPoller.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int BATCH_SIZE = 50;
    private static final int MAX_TSQ_ATTEMPTS = 20;
    private static final long CLAIM_LEASE_SECONDS = 60L;
    private static final long BASE_BACKOFF_MILLIS = 2_000L;
    private static final int MAX_BACKOFF_SHIFT = 6;

    private final NipTransactionRepository nipTransactionRepository;
    private final PaymentGateway paymentGateway;
    private final TransferPublicApi transferPublicApi;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate requiresNewTx;

    public NipSettlementPoller(
            NipTransactionRepository nipTransactionRepository,
            PaymentGateway paymentGateway,
            TransferPublicApi transferPublicApi,
            ApplicationEventPublisher eventPublisher,
            PlatformTransactionManager transactionManager) {
        this.nipTransactionRepository = nipTransactionRepository;
        this.paymentGateway = paymentGateway;
        this.transferPublicApi = transferPublicApi;
        this.eventPublisher = eventPublisher;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${app.payment.tsq-poll-interval-ms:5000}")
    public void pollDueTransactions() {
        pollDueTransactionsAsOf(Instant.now());
    }

    public int pollDueTransactionsAsOf(Instant asOf) {
        List<ClaimedTsq> claimed = claimDueTransactions(asOf);
        int processed = 0;
        for (ClaimedTsq candidate : claimed) {
            processSingleTsq(candidate.nipTxId(), candidate.transferId(), candidate.nipSessionId());
            processed++;
        }
        return processed;
    }

    private List<ClaimedTsq> claimDueTransactions(Instant asOf) {
        List<ClaimedTsq> result = requiresNewTx.execute(status -> {
            List<UUID> dueIds = nipTransactionRepository.findDueIdsForTsqSkipLocked(
                    asOf, MAX_TSQ_ATTEMPTS, BATCH_SIZE);
            if (dueIds.isEmpty()) {
                return List.of();
            }
            Instant leaseUntil = asOf.plusSeconds(CLAIM_LEASE_SECONDS);
            List<ClaimedTsq> claims = new java.util.ArrayList<>(dueIds.size());
            for (UUID id : dueIds) {
                NipTransactionEntity tx = nipTransactionRepository.findById(id).orElse(null);
                if (tx == null) {
                    continue;
                }
                // Advance next_tsq_at lease inside the SKIP LOCKED transaction so concurrent pods skip this row
                // without holding a DB row lock across the outbound HTTP TSQ call.
                tx.setNextTsqAt(leaseUntil);
                nipTransactionRepository.save(tx);
                claims.add(new ClaimedTsq(tx.getId(), tx.getTransferId(), tx.getNipSessionId()));
            }
            return claims;
        });
        return result != null ? result : List.of();
    }

    private record ClaimedTsq(UUID nipTxId, UUID transferId, String nipSessionId) {
    }

    private void processSingleTsq(UUID nipTxId, UUID transferId, String nipSessionId) {
        NipTransferResult result;
        try {
            result = paymentGateway.queryTransactionStatus(transferId, nipSessionId);
        } catch (Exception ex) {
            log.warn("NIP TSQ exception transferId={} type={}",
                    PiiMasker.sanitizeLog(transferId.toString()),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
            result = new NipTransferResult(
                    NipTransferResult.Status.TIMEOUT,
                    nipSessionId,
                    "97",
                    "TSQ error: " + ex.getClass().getSimpleName());
        }

        NipTransferResult finalResult = result;
        requiresNewTx.executeWithoutResult(status -> applyTsqOutcome(nipTxId, finalResult));
    }

    private void applyTsqOutcome(UUID nipTxId, NipTransferResult result) {
        NipTransactionEntity tx = nipTransactionRepository.findByIdForUpdate(nipTxId).orElse(null);
        if (tx == null) {
            return;
        }
        if (tx.getStatus() != NipTransactionStatus.PENDING
                && tx.getStatus() != NipTransactionStatus.PENDING_RECONCILIATION) {
            return;
        }

        Instant now = Instant.now();
        int nextAttempt = tx.getAttemptCount() + 1;
        tx.setAttemptCount(nextAttempt);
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
                transferPublicApi.markCompletedFromNip(tx.getTransferId(), tx.getNipSessionId());
                eventPublisher.publishEvent(new PaymentAuditEvent(
                        "SYSTEM",
                        "NIP_TSQ_CONFIRMED_SUCCESS",
                        "{\"transferId\":\"" + tx.getTransferId() + "\"}"));
            }
            case FAILED -> {
                String reason = truncate(result.message(), 255);
                tx.setStatus(NipTransactionStatus.FAILED);
                tx.setNextTsqAt(null);
                tx.setLastError(reason);
                nipTransactionRepository.save(tx);
                transferPublicApi.refundFailedNipTransfer(tx.getTransferId(), reason);
                eventPublisher.publishEvent(new PaymentAuditEvent(
                        "SYSTEM",
                        "NIP_TSQ_FAILED_REFUNDED",
                        "{\"transferId\":\"" + tx.getTransferId() + "\"}"));
            }
            case TIMEOUT -> {
                if (nextAttempt >= MAX_TSQ_ATTEMPTS) {
                    // Stop unbounded polling and escalate for manual operations reconciliation.
                    tx.setStatus(NipTransactionStatus.PENDING_RECONCILIATION);
                    tx.setNextTsqAt(null);
                    tx.setLastError(truncate("TSQ retry cap reached (" + MAX_TSQ_ATTEMPTS + "): " + result.message(), 255));
                    nipTransactionRepository.save(tx);
                    log.error("NIP TSQ exhausted max attempts transferId={} attempts={} — escalated for manual review",
                            PiiMasker.sanitizeLog(tx.getTransferId().toString()),
                            nextAttempt);
                    eventPublisher.publishEvent(new PaymentAuditEvent(
                            "SYSTEM",
                            "NIP_TSQ_ESCALATED_MANUAL_REVIEW",
                            "{\"transferId\":\"" + tx.getTransferId() + "\",\"attempts\":" + nextAttempt + "}"));
                } else {
                    long backoffMs = BASE_BACKOFF_MILLIS * (1L << Math.min(nextAttempt, MAX_BACKOFF_SHIFT));
                    long jitterMs = SECURE_RANDOM.nextLong(100L, 1000L);
                    tx.setStatus(NipTransactionStatus.PENDING_RECONCILIATION);
                    tx.setNextTsqAt(now.plusMillis(backoffMs + jitterMs));
                    tx.setLastError(truncate(result.message(), 255));
                    nipTransactionRepository.save(tx);
                }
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
