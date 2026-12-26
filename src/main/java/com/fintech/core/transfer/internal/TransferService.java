package com.fintech.core.transfer.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.Role;
import com.fintech.core.ledger.EntryType;
import com.fintech.core.ledger.JournalLine;
import com.fintech.core.ledger.LedgerPublicApi;
import com.fintech.core.ledger.PostingCommand;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import com.fintech.core.shared.Money;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.NameEnquiryValidatorPort;
import com.fintech.core.transfer.OutboundTransferRequestedEvent;
import com.fintech.core.transfer.TransferCompletedEvent;
import com.fintech.core.transfer.TransferPublicApi;
import com.fintech.core.transfer.TransferStatus;
import com.fintech.core.transfer.internal.TransferDtos.CreateTransferRequest;
import com.fintech.core.transfer.internal.TransferDtos.TransferResponse;
import com.fintech.core.wallet.WalletPublicApi;
import com.fintech.core.wallet.WalletSummary;
import jakarta.persistence.EntityManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class TransferService implements TransferPublicApi {

    private static final BigDecimal ZERO_FEE = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_EVEN);

    private final TransferRepository transferRepository;
    private final EntityManager entityManager;
    private final WalletPublicApi walletPublicApi;
    private final LedgerPublicApi ledgerPublicApi;
    private final NameEnquiryValidatorPort nameEnquiryValidatorPort;
    private final AuditPublicApi auditPublicApi;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final JsonMapper jsonMapper;

    public TransferService(
            TransferRepository transferRepository,
            EntityManager entityManager,
            WalletPublicApi walletPublicApi,
            LedgerPublicApi ledgerPublicApi,
            NameEnquiryValidatorPort nameEnquiryValidatorPort,
            AuditPublicApi auditPublicApi,
            ApplicationEventPublisher applicationEventPublisher,
            JsonMapper jsonMapper) {
        this.transferRepository = transferRepository;
        this.entityManager = entityManager;
        this.walletPublicApi = walletPublicApi;
        this.ledgerPublicApi = ledgerPublicApi;
        this.nameEnquiryValidatorPort = nameEnquiryValidatorPort;
        this.auditPublicApi = auditPublicApi;
        this.applicationEventPublisher = applicationEventPublisher;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public TransferResponse execute(
            AuthenticatedActor actor,
            String idempotencyKey,
            CreateTransferRequest request,
            Money normalizedMoney) {
        if (request.transferType() == TransferType.INTERNAL) {
            return executeInternal(actor, idempotencyKey, request, normalizedMoney);
        }
        return executeNipOutbound(actor, idempotencyKey, request, normalizedMoney);
    }

    @Transactional(readOnly = true)
    public TransferResponse getTransfer(UUID transferId, AuthenticatedActor actor) {
        TransferEntity transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new ResourceForbiddenException("Access denied"));
        if (actor.role() == Role.CUSTOMER && !transfer.getActorId().equals(actor.userId())) {
            throw new ResourceForbiddenException("Access denied");
        }
        return TransferResponse.fromEntity(transfer);
    }

    @Override
    @Transactional
    public void markCompletedFromNip(UUID transferId, String nipSessionId) {
        Instant now = Instant.now();
        int updated = transferRepository.markCompletedFromNip(transferId, now);
        if (updated == 0) {
            TransferEntity existing = transferRepository.findById(transferId)
                    .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
            if (existing.getStatus() == TransferStatus.COMPLETED) {
                return;
            }
            throw new IdempotencyConflictException(
                    "Cannot mark transfer completed from state " + existing.getStatus());
        }

        TransferEntity transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));

        TransferCompletedEvent event = new TransferCompletedEvent(
                transfer.getId(),
                transfer.getActorId(),
                transfer.getSourceWalletId(),
                null,
                transfer.getAmount(),
                transfer.getCurrency(),
                now);
        entityManager.persist(new OutboxEventEntity(
                UUID.randomUUID(),
                "TRANSFER",
                transfer.getId().toString(),
                TransferCompletedEvent.class.getName(),
                serializeJson(event),
                "PENDING",
                now));
        applicationEventPublisher.publishEvent(event);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("transferId", transfer.getId().toString());
        auditPayload.put("nipSessionId", PiiMasker.sanitizeLog(nipSessionId));
        auditPayload.put("amount", transfer.getAmount().toPlainString());
        auditPayload.put("currency", transfer.getCurrency().name());
        auditPublicApi.appendAuditEvent(
                transferAuditShardKey(transfer.getSourceWalletId()),
                transfer.getActorId().toString(),
                "NIP_TRANSFER_COMPLETED",
                serializeJson(auditPayload));
    }

    @Override
    @Transactional
    public void markPendingReconciliation(UUID transferId, String reason) {
        Instant now = Instant.now();
        int updated = transferRepository.markPendingReconciliation(transferId, now);
        if (updated == 0) {
            TransferEntity existing = transferRepository.findById(transferId)
                    .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
            if (existing.getStatus() == TransferStatus.PENDING_RECONCILIATION
                    || existing.getStatus() == TransferStatus.COMPLETED
                    || existing.getStatus() == TransferStatus.FAILED_REFUNDED) {
                return;
            }
            throw new IdempotencyConflictException(
                    "Cannot mark transfer pending reconciliation from state " + existing.getStatus());
        }

        TransferEntity transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("transferId", transfer.getId().toString());
        auditPayload.put("reason", PiiMasker.sanitizeLog(reason));
        auditPublicApi.appendAuditEvent(
                transferAuditShardKey(transfer.getSourceWalletId()),
                transfer.getActorId().toString(),
                "NIP_TRANSFER_PENDING_RECONCILIATION",
                serializeJson(auditPayload));
    }

    @Override
    @Transactional
    public void refundFailedNipTransfer(UUID transferId, String reason) {
        Instant now = Instant.now();
        int updated = transferRepository.markFailedRefunded(transferId, now);
        if (updated == 0) {
            TransferEntity existing = transferRepository.findById(transferId)
                    .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
            if (existing.getStatus() == TransferStatus.FAILED_REFUNDED) {
                return;
            }
            throw new IdempotencyConflictException(
                    "Cannot refund transfer from state " + existing.getStatus());
        }

        TransferEntity transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
        WalletSummary sourceWallet = walletPublicApi.lockForUpdate(transfer.getSourceWalletId());

        UUID suspenseAccountId = ledgerPublicApi.getSystemAccountId(
                "NIP_SUSPENSE_CLEARING_" + transfer.getCurrency().name());
        Money refundMoney = Money.ofPositive(transfer.getAmount(), transfer.getCurrency());

        ledgerPublicApi.postBalancedJournal(new PostingCommand(
                "REV-" + transfer.getId(),
                "NIP_REFUND",
                "NIP failed refund: " + PiiMasker.sanitizeLog(reason),
                List.of(
                        new JournalLine(suspenseAccountId, EntryType.DEBIT, refundMoney),
                        new JournalLine(sourceWallet.ledgerAccountId(), EntryType.CREDIT, refundMoney))));

        walletPublicApi.applyBalanceDelta(sourceWallet.id(), refundMoney.amount());

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("transferId", transfer.getId().toString());
        auditPayload.put("reason", PiiMasker.sanitizeLog(reason));
        auditPayload.put("amount", refundMoney.amount().toPlainString());
        auditPayload.put("currency", refundMoney.currency().name());
        auditPublicApi.appendAuditEvent(
                transferAuditShardKey(sourceWallet.id()),
                transfer.getActorId().toString(),
                "NIP_TRANSFER_FAILED_REFUNDED",
                serializeJson(auditPayload));
    }

    @Override
    @Transactional(readOnly = true)
    public void verifyNipSettlementAmount(UUID transferId, BigDecimal amount, com.fintech.core.shared.CurrencyCode currency) {
        if (transferId == null || amount == null || currency == null || amount.signum() <= 0) {
            throw new BadRequestException("Invalid settlement amount verification input");
        }
        TransferEntity transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new BadRequestException("Transfer not found: " + transferId));
        if (transfer.getCurrency() != currency || transfer.getAmount().compareTo(amount) != 0) {
            throw new IdempotencyConflictException(
                    "NIP webhook amount/currency mismatch for transfer " + transferId);
        }
    }

    private TransferResponse executeInternal(
            AuthenticatedActor actor,
            String idempotencyKey,
            CreateTransferRequest request,
            Money normalizedMoney) {
        Long srcId = request.sourceWalletId();
        Long dstId = request.destWalletId();
        Long firstId = Math.min(srcId, dstId);
        Long secondId = Math.max(srcId, dstId);

        WalletSummary first = walletPublicApi.lockForUpdateAndVerifyActive(firstId);
        WalletSummary second = walletPublicApi.lockForUpdateAndVerifyActive(secondId);

        WalletSummary sourceWallet = first.id().equals(srcId) ? first : second;
        WalletSummary destWallet = first.id().equals(dstId) ? first : second;

        if (sourceWallet.currency() != request.currency() || destWallet.currency() != request.currency()) {
            throw new BadRequestException("Currency mismatch between transfer and wallets");
        }
        if (sourceWallet.balance().compareTo(normalizedMoney.amount()) < 0) {
            throw new InsufficientFundsException("Insufficient wallet balance");
        }

        UUID transferId = UUID.randomUUID();
        Instant now = Instant.now();
        String description = hasText(request.description())
                ? PiiMasker.sanitizeLog(request.description())
                : "Internal transfer " + transferId;

        ledgerPublicApi.postBalancedJournal(new PostingCommand(
                transferId.toString(),
                "INTERNAL_TRANSFER",
                description,
                List.of(
                        new JournalLine(sourceWallet.ledgerAccountId(), EntryType.DEBIT, normalizedMoney),
                        new JournalLine(destWallet.ledgerAccountId(), EntryType.CREDIT, normalizedMoney))));

        walletPublicApi.applyBalanceDelta(sourceWallet.id(), normalizedMoney.amount().negate());
        walletPublicApi.applyBalanceDelta(destWallet.id(), normalizedMoney.amount());

        TransferEntity saved = new TransferEntity(
                transferId,
                idempotencyKey,
                actor.userId(),
                TransferType.INTERNAL,
                sourceWallet.id(),
                destWallet.id(),
                null,
                null,
                normalizedMoney.amount(),
                ZERO_FEE,
                normalizedMoney.currency(),
                TransferStatus.COMPLETED,
                now);
        entityManager.persist(saved);

        TransferCompletedEvent event = new TransferCompletedEvent(
                transferId,
                actor.userId(),
                sourceWallet.id(),
                destWallet.id(),
                normalizedMoney.amount(),
                normalizedMoney.currency(),
                now);
        entityManager.persist(new OutboxEventEntity(
                UUID.randomUUID(),
                "TRANSFER",
                transferId.toString(),
                TransferCompletedEvent.class.getName(),
                serializeJson(event),
                "PENDING",
                now));
        applicationEventPublisher.publishEvent(event);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("transferId", transferId.toString());
        auditPayload.put("sourceWalletId", sourceWallet.id());
        auditPayload.put("destWalletId", destWallet.id());
        auditPayload.put("amount", normalizedMoney.amount().toPlainString());
        auditPayload.put("currency", normalizedMoney.currency().name());
        auditPublicApi.appendAuditEvent(
                transferAuditShardKey(sourceWallet.id()),
                actor.userId().toString(),
                "INTERNAL_TRANSFER_COMPLETED",
                serializeJson(auditPayload));

        return TransferResponse.fromEntity(saved);
    }

    private TransferResponse executeNipOutbound(
            AuthenticatedActor actor,
            String idempotencyKey,
            CreateTransferRequest request,
            Money normalizedMoney) {
        String bankCode = request.destBankCode().trim();
        String accountNumber = request.destAccountNumber().trim();
        String nameEnquiryRef = request.nameEnquiryRef().trim();

        if (!nameEnquiryValidatorPort.isValidNameEnquiryRef(nameEnquiryRef, bankCode, accountNumber)) {
            throw new BadRequestException("Invalid or expired name enquiry reference");
        }

        WalletSummary sourceWallet = walletPublicApi.lockForUpdateAndVerifyActive(request.sourceWalletId());
        if (sourceWallet.currency() != request.currency()) {
            throw new BadRequestException("Currency mismatch between transfer and source wallet");
        }
        if (sourceWallet.balance().compareTo(normalizedMoney.amount()) < 0) {
            throw new InsufficientFundsException("Insufficient wallet balance");
        }

        UUID transferId = UUID.randomUUID();
        Instant now = Instant.now();
        UUID suspenseAccountId = ledgerPublicApi.getSystemAccountId(
                "NIP_SUSPENSE_CLEARING_" + normalizedMoney.currency().name());
        String description = hasText(request.description())
                ? PiiMasker.sanitizeLog(request.description())
                : "NIP outbound transfer " + transferId;

        ledgerPublicApi.postBalancedJournal(new PostingCommand(
                transferId.toString(),
                "NIP_OUTBOUND",
                description,
                List.of(
                        new JournalLine(sourceWallet.ledgerAccountId(), EntryType.DEBIT, normalizedMoney),
                        new JournalLine(suspenseAccountId, EntryType.CREDIT, normalizedMoney))));

        walletPublicApi.applyBalanceDelta(sourceWallet.id(), normalizedMoney.amount().negate());

        TransferEntity saved = new TransferEntity(
                transferId,
                idempotencyKey,
                actor.userId(),
                TransferType.NIP_OUTBOUND,
                sourceWallet.id(),
                null,
                bankCode,
                accountNumber,
                normalizedMoney.amount(),
                ZERO_FEE,
                normalizedMoney.currency(),
                TransferStatus.PENDING,
                now);
        entityManager.persist(saved);

        OutboundTransferRequestedEvent event = new OutboundTransferRequestedEvent(
                transferId,
                actor.userId(),
                sourceWallet.id(),
                bankCode,
                accountNumber,
                nameEnquiryRef,
                normalizedMoney.amount(),
                normalizedMoney.currency());
        entityManager.persist(new OutboxEventEntity(
                UUID.randomUUID(),
                "TRANSFER",
                transferId.toString(),
                OutboundTransferRequestedEvent.class.getName(),
                serializeJson(event),
                "PENDING",
                now));
        applicationEventPublisher.publishEvent(event);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("transferId", transferId.toString());
        auditPayload.put("sourceWalletId", sourceWallet.id());
        auditPayload.put("destBankCode", bankCode);
        auditPayload.put("destAccountMasked", PiiMasker.maskAccountNumber(accountNumber));
        auditPayload.put("amount", normalizedMoney.amount().toPlainString());
        auditPayload.put("currency", normalizedMoney.currency().name());
        auditPublicApi.appendAuditEvent(
                transferAuditShardKey(sourceWallet.id()),
                actor.userId().toString(),
                "NIP_OUTBOUND_INITIATED",
                serializeJson(auditPayload));

        return TransferResponse.fromEntity(saved);
    }

    private static String transferAuditShardKey(Long sourceWalletId) {
        return "TRANSFER-" + Math.floorMod(sourceWalletId.hashCode(), 16);
    }

    private String serializeJson(Object value) {
        return jsonMapper.writeValueAsString(value);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
