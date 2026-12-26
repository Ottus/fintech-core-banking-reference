package com.fintech.core.transfer.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.fraud.VelocityReservation;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import com.fintech.core.shared.DomainExceptions.ServiceUnavailableException;
import com.fintech.core.shared.Money;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.internal.IdempotencyService.ClaimResult;
import com.fintech.core.transfer.internal.TransferDtos.CreateTransferRequest;
import com.fintech.core.transfer.internal.TransferDtos.TransferResponse;
import com.fintech.core.wallet.WalletPublicApi;
import com.fintech.core.wallet.WalletSummary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

@Component
public class IdempotencyCoordinator {

    private static final int STRIPE_COUNT = 1024;
    private static final int MAX_INTEGER_DIGITS = 15;
    private static final ReentrantLock[] WALLET_STRIPE_LOCKS = createStripes();

    private final WalletPublicApi walletPublicApi;
    private final IdempotencyService idempotencyService;
    private final TransferGuardService transferGuardService;
    private final TransferService transferService;

    private static ReentrantLock[] createStripes() {
        ReentrantLock[] locks = new ReentrantLock[STRIPE_COUNT];
        for (int i = 0; i < STRIPE_COUNT; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    public IdempotencyCoordinator(
            WalletPublicApi walletPublicApi,
            IdempotencyService idempotencyService,
            TransferGuardService transferGuardService,
            TransferService transferService) {
        this.walletPublicApi = walletPublicApi;
        this.idempotencyService = idempotencyService;
        this.transferGuardService = transferGuardService;
        this.transferService = transferService;
    }

    public TransferOutcome initiateTransfer(
            AuthenticatedActor actor,
            String rawIdempotencyKey,
            CreateTransferRequest request) {
        Objects.requireNonNull(actor, "actor must not be null");
        String idempotencyKey = normalizeIdempotencyKey(rawIdempotencyKey);
        Money normalizedMoney = validateRequest(request);

        // Anti-enumeration BOLA + owner-only spend guard BEFORE claiming an idempotency record
        WalletSummary sourceWallet = walletPublicApi.getOwnedOrAuthorizedWallet(request.sourceWalletId(), actor);
        if (actor.role() != com.fintech.core.auth.Role.CUSTOMER
                || !sourceWallet.ownerUserId().equals(actor.userId())) {
            throw new ResourceForbiddenException("Wallet access denied");
        }

        String requestHash = RequestHasher.hash(actor.userId(), request, normalizedMoney);
        ClaimResult claim;
        try {
            claim = idempotencyService.tryClaim(actor.userId(), idempotencyKey, requestHash);
        } catch (TransientDataAccessException | DataAccessResourceFailureException ex) {
            throw new ServiceUnavailableException("Service temporarily unavailable; safe to retry", ex);
        }
        if (claim.replay()) {
            return TransferOutcome.replay(claim.httpStatus(), claim.responseSnapshot());
        }

        UUID claimToken = claim.claimToken();
        VelocityReservation velocityReservation = null;
        boolean transferCommitted = false;
        boolean rollbackConfirmed = false;
        boolean handled = false;
        try {
            velocityReservation = transferGuardService.checkPreExecutionGuards(
                    request.transferType(),
                    sourceWallet.ownerUserId(),
                    sourceWallet.kycTier(),
                    normalizedMoney.amount(),
                    request.currency());

            TransferResponse response = executeWithWalletStripeLock(actor, idempotencyKey, request, normalizedMoney);
            transferCommitted = true;

            int httpStatus = request.transferType() == TransferType.INTERNAL
                    ? HttpStatus.CREATED.value()
                    : HttpStatus.ACCEPTED.value();
            String snapshotJson = transferGuardService.serializeResponse(response);
            markCompletedWithRetry(actor.userId(), idempotencyKey, claimToken, httpStatus, snapshotJson);
            handled = true;
            return TransferOutcome.fresh(httpStatus, response);
        } catch (InsufficientFundsException ex) {
            if (!transferCommitted) {
                rollbackConfirmed = true;
                idempotencyService.markFailedTerminal(
                        actor.userId(),
                        idempotencyKey,
                        claimToken,
                        422,
                        transferGuardService.serializeProblem(422, "Unprocessable Entity", PiiMasker.sanitizeLog(ex.getMessage())));
            }
            handled = true;
            throw ex;
        } catch (BadRequestException ex) {
            if (!transferCommitted) {
                rollbackConfirmed = true;
                idempotencyService.markFailedTerminal(
                        actor.userId(),
                        idempotencyKey,
                        claimToken,
                        HttpStatus.BAD_REQUEST.value(),
                        transferGuardService.serializeProblem(400, "Bad Request", PiiMasker.sanitizeLog(ex.getMessage())));
            }
            handled = true;
            throw ex;
        } catch (ResourceForbiddenException ex) {
            if (!transferCommitted) {
                rollbackConfirmed = true;
                idempotencyService.markFailedTerminal(
                        actor.userId(),
                        idempotencyKey,
                        claimToken,
                        HttpStatus.FORBIDDEN.value(),
                        transferGuardService.serializeProblem(403, "Forbidden", "Access denied"));
            }
            handled = true;
            throw ex;
        } catch (IdempotencyConflictException ex) {
            if (!transferCommitted) {
                rollbackConfirmed = true;
                idempotencyService.markFailedTerminal(
                        actor.userId(),
                        idempotencyKey,
                        claimToken,
                        HttpStatus.CONFLICT.value(),
                        transferGuardService.serializeProblem(409, "Conflict", PiiMasker.sanitizeLog(ex.getMessage())));
            }
            handled = true;
            throw ex;
        } catch (ServiceUnavailableException ex) {
            if (!transferCommitted) {
                idempotencyService.releaseRetryableClaim(actor.userId(), idempotencyKey, claimToken);
            }
            handled = true;
            throw ex;
        } catch (TransientDataAccessException | DataAccessResourceFailureException ex) {
            if (!transferCommitted) {
                idempotencyService.releaseRetryableClaim(actor.userId(), idempotencyKey, claimToken);
            }
            handled = true;
            throw new ServiceUnavailableException("Service temporarily unavailable; safe to retry", ex);
        } finally {
            // Fail closed on ambiguous exceptions (e.g. TransientDataAccessException after DB commit):
            // only release the daily amount reservation when rollback is definitively confirmed.
            if (velocityReservation != null && rollbackConfirmed && !transferCommitted) {
                transferGuardService.releaseVelocityReservation(velocityReservation);
            }
            if (!handled && !transferCommitted) {
                idempotencyService.releaseRetryableClaim(actor.userId(), idempotencyKey, claimToken);
            }
        }
    }

    private void markCompletedWithRetry(
            UUID actorId, String idempotencyKey, UUID claimToken, int httpStatus, String snapshotJson) {
        try {
            idempotencyService.markCompleted(actorId, idempotencyKey, claimToken, httpStatus, snapshotJson);
        } catch (TransientDataAccessException | DataAccessResourceFailureException ex) {
            idempotencyService.markCompleted(actorId, idempotencyKey, claimToken, httpStatus, snapshotJson);
        }
    }

    private TransferResponse executeWithWalletStripeLock(
            AuthenticatedActor actor,
            String idempotencyKey,
            CreateTransferRequest request,
            Money normalizedMoney) {
        int s1 = stripeIndex(request.sourceWalletId());
        if (request.transferType() == TransferType.INTERNAL) {
            int s2 = stripeIndex(request.destWalletId());
            int first = Math.min(s1, s2);
            int second = Math.max(s1, s2);
            ReentrantLock firstLock = WALLET_STRIPE_LOCKS[first];
            ReentrantLock secondLock = WALLET_STRIPE_LOCKS[second];
            firstLock.lock();
            try {
                if (first != second) {
                    secondLock.lock();
                }
                try {
                    return transferService.execute(actor, idempotencyKey, request, normalizedMoney);
                } finally {
                    if (first != second) {
                        secondLock.unlock();
                    }
                }
            } finally {
                firstLock.unlock();
            }
        }
        ReentrantLock lock = WALLET_STRIPE_LOCKS[s1];
        lock.lock();
        try {
            return transferService.execute(actor, idempotencyKey, request, normalizedMoney);
        } finally {
            lock.unlock();
        }
    }

    private static int stripeIndex(Long walletId) {
        int h = Long.hashCode(walletId);
        h ^= (h >>> 16);
        return Math.floorMod(h, STRIPE_COUNT);
    }

    private static String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new BadRequestException("Idempotency-Key header is required");
        }
        try {
            return UUID.fromString(rawKey.trim()).toString();
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Idempotency-Key header must be a valid UUID");
        }
    }

    private static Money validateRequest(CreateTransferRequest request) {
        if (request == null) {
            throw new BadRequestException("Request body must not be null");
        }
        Money normalizedMoney = Money.ofPositive(request.amount(), request.currency());
        int integerDigits = normalizedMoney.amount().precision() - normalizedMoney.amount().scale();
        if (integerDigits > MAX_INTEGER_DIGITS) {
            throw new BadRequestException("Amount exceeds maximum allowed digits");
        }

        if (request.transferType() == TransferType.INTERNAL) {
            if (request.destWalletId() == null) {
                throw new BadRequestException("destWalletId is required for INTERNAL transfers");
            }
            if (request.sourceWalletId().equals(request.destWalletId())) {
                throw new BadRequestException("sourceWalletId and destWalletId must be different");
            }
            if (hasText(request.destBankCode())
                    || hasText(request.destAccountNumber())
                    || hasText(request.nameEnquiryRef())) {
                throw new BadRequestException("NIP destination fields must be omitted for INTERNAL transfers");
            }
        } else if (request.transferType() == TransferType.NIP_OUTBOUND) {
            if (request.destWalletId() != null) {
                throw new BadRequestException("destWalletId must be omitted for NIP_OUTBOUND transfers");
            }
            if (!hasText(request.destBankCode())
                    || !hasText(request.destAccountNumber())
                    || !hasText(request.nameEnquiryRef())) {
                throw new BadRequestException(
                        "destBankCode, destAccountNumber, and nameEnquiryRef are required for NIP_OUTBOUND transfers");
            }
        } else {
            throw new BadRequestException("Unsupported transferType");
        }

        return normalizedMoney;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public record TransferOutcome(
            boolean replay,
            int httpStatus,
            TransferResponse freshResponse,
            String replayJson) {

        public static TransferOutcome fresh(int httpStatus, TransferResponse response) {
            return new TransferOutcome(false, httpStatus, response, null);
        }

        public static TransferOutcome replay(int httpStatus, String replayJson) {
            return new TransferOutcome(true, httpStatus, null, replayJson);
        }
    }
}
