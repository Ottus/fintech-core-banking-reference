package com.fintech.core.wallet.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.auth.AuthPublicApi;
import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.Role;
import com.fintech.core.fraud.MakerCheckerApi;
import com.fintech.core.ledger.AccountClass;
import com.fintech.core.ledger.EntryType;
import com.fintech.core.ledger.JournalLine;
import com.fintech.core.ledger.LedgerPublicApi;
import com.fintech.core.ledger.PostingCommand;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import com.fintech.core.shared.Money;
import com.fintech.core.wallet.WalletPublicApi;
import com.fintech.core.wallet.WalletStatus;
import com.fintech.core.wallet.WalletSummary;
import com.fintech.core.wallet.internal.WalletDtos.CreateWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.FreezeWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.FundWalletRequest;
import com.fintech.core.wallet.internal.WalletDtos.WalletResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class WalletService implements WalletPublicApi {

    private final WalletRepository walletRepository;
    private final AuthPublicApi authPublicApi;
    private final LedgerPublicApi ledgerPublicApi;
    private final MakerCheckerApi makerCheckerApi;
    private final AuditPublicApi auditPublicApi;
    private final JsonMapper jsonMapper;

    public WalletService(
            WalletRepository walletRepository,
            AuthPublicApi authPublicApi,
            LedgerPublicApi ledgerPublicApi,
            MakerCheckerApi makerCheckerApi,
            AuditPublicApi auditPublicApi,
            JsonMapper jsonMapper) {
        this.walletRepository = walletRepository;
        this.authPublicApi = authPublicApi;
        this.ledgerPublicApi = ledgerPublicApi;
        this.makerCheckerApi = makerCheckerApi;
        this.auditPublicApi = auditPublicApi;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public WalletResponse createWallet(CreateWalletRequest request, AuthenticatedActor actor) {
        Objects.requireNonNull(request, "CreateWalletRequest must not be null");
        Objects.requireNonNull(actor, "AuthenticatedActor must not be null");

        AuthenticatedActor owner = authPublicApi.getActor(request.ownerUserId());
        UUID publicId = UUID.randomUUID();
        String accountCode = "WALLET_" + publicId;
        UUID ledgerAccountId = ledgerPublicApi.createLedgerAccount(
                accountCode,
                AccountClass.LIABILITY,
                request.currency(),
                false);

        BigDecimal initialBalance = BigDecimal.ZERO.setScale(request.currency().scale(), RoundingMode.HALF_EVEN);
        WalletEntity entity = new WalletEntity(
                publicId,
                owner.userId(),
                ledgerAccountId,
                request.currency(),
                initialBalance,
                WalletStatus.ACTIVE,
                owner.kycTier(),
                Instant.now());
        walletRepository.saveAndFlush(entity);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("walletId", entity.getId());
        auditPayload.put("publicId", entity.getPublicId().toString());
        auditPayload.put("ownerUserId", entity.getOwnerUserId().toString());
        auditPayload.put("ledgerAccountId", entity.getLedgerAccountId().toString());
        auditPayload.put("currency", entity.getCurrency().name());
        auditPublicApi.appendAuditEvent(
                walletAuditShardKey(entity.getId()),
                actor.userId().toString(),
                "WALLET_CREATED",
                jsonMapper.writeValueAsString(auditPayload));

        return toResponse(entity);
    }

    @Transactional
    public WalletResponse fundWallet(Long walletId, FundWalletRequest request, AuthenticatedActor actor) {
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(request, "FundWalletRequest must not be null");
        Objects.requireNonNull(actor, "AuthenticatedActor must not be null");

        Money amount = Money.ofPositive(request.amount(), request.currency());
        String normalizedRef = request.referenceId().trim();
        makerCheckerApi.consumeApprovedRequest(
                request.approvalId(),
                "WALLET_FUND",
                String.valueOf(walletId),
                payloadJson -> verifyApprovedFundingPayload(payloadJson, amount, request.currency(), normalizedRef));

        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));

        if (wallet.getStatus() != WalletStatus.ACTIVE) {
            throw new IdempotencyConflictException("Wallet is not active");
        }
        if (wallet.getCurrency() != request.currency()) {
            throw new BadRequestException("Funding currency does not match wallet currency");
        }

        UUID settlementAccountId = resolveSettlementAccountId(request.currency());
        String description = (request.description() != null && !request.description().isBlank())
                ? request.description().trim()
                : "Wallet funding";

        UUID journalId = ledgerPublicApi.postBalancedJournal(new PostingCommand(
                normalizedRef,
                "WALLET_FUNDING",
                description,
                List.of(
                        new JournalLine(settlementAccountId, EntryType.DEBIT, amount),
                        new JournalLine(wallet.getLedgerAccountId(), EntryType.CREDIT, amount))));

        BigDecimal updatedBalance = wallet.getBalance()
                .add(amount.amount())
                .setScale(wallet.getCurrency().scale(), RoundingMode.HALF_EVEN);
        wallet.setBalance(updatedBalance);
        walletRepository.saveAndFlush(wallet);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("walletId", wallet.getId());
        auditPayload.put("journalId", journalId.toString());
        auditPayload.put("referenceId", request.referenceId().trim());
        auditPayload.put("amount", amount.amount().toPlainString());
        auditPayload.put("currency", amount.currency().name());
        auditPublicApi.appendAuditEvent(
                walletAuditShardKey(wallet.getId()),
                actor.userId().toString(),
                "WALLET_FUNDED",
                jsonMapper.writeValueAsString(auditPayload));

        return toResponse(wallet);
    }

    @Transactional(readOnly = true)
    public WalletResponse getWallet(Long walletId, AuthenticatedActor actor) {
        WalletSummary summary = getOwnedOrAuthorizedWallet(walletId, actor);
        WalletEntity entity = walletRepository.findById(summary.id())
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        return toResponse(entity);
    }

    @Transactional
    public WalletResponse freezeWallet(Long walletId, FreezeWalletRequest request, AuthenticatedActor actor) {
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(actor, "AuthenticatedActor must not be null");

        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        if (wallet.getStatus() == WalletStatus.CLOSED) {
            throw new IdempotencyConflictException("Closed wallet cannot be frozen");
        }

        wallet.setStatus(WalletStatus.FROZEN);
        walletRepository.saveAndFlush(wallet);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("walletId", wallet.getId());
        auditPayload.put("reason", request != null && request.reason() != null ? request.reason() : "");
        auditPublicApi.appendAuditEvent(
                walletAuditShardKey(wallet.getId()),
                actor.userId().toString(),
                "WALLET_FROZEN",
                jsonMapper.writeValueAsString(auditPayload));

        return toResponse(wallet);
    }

    @Transactional
    public void unfreezeWallet(Long walletId, UUID checkerId, UUID approvalId) {
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(checkerId, "checkerId must not be null");
        Objects.requireNonNull(approvalId, "approvalId must not be null");

        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        if (wallet.getStatus() == WalletStatus.CLOSED) {
            throw new IdempotencyConflictException("Closed wallet cannot be unfrozen");
        }

        wallet.setStatus(WalletStatus.ACTIVE);
        walletRepository.saveAndFlush(wallet);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("walletId", wallet.getId());
        auditPayload.put("approvalId", approvalId.toString());
        auditPublicApi.appendAuditEvent(
                walletAuditShardKey(wallet.getId()),
                checkerId.toString(),
                "WALLET_UNFROZEN",
                jsonMapper.writeValueAsString(auditPayload));
    }

    @Override
    @Transactional(readOnly = true)
    public WalletSummary getOwnedOrAuthorizedWallet(Long walletId, AuthenticatedActor actor) {
        if (walletId == null || actor == null) {
            throw new ResourceForbiddenException("Wallet access denied");
        }
        WalletEntity wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));

        boolean authorized = actor.role() == Role.ADMIN
                || actor.role() == Role.TELLER
                || (actor.role() == Role.CUSTOMER && wallet.getOwnerUserId().equals(actor.userId()));
        if (!authorized) {
            throw new ResourceForbiddenException("Wallet access denied");
        }
        return toSummary(wallet);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<WalletSummary> findById(Long walletId) {
        if (walletId == null) {
            return Optional.empty();
        }
        return walletRepository.findById(walletId).map(WalletService::toSummary);
    }

    @Override
    @Transactional
    public WalletSummary lockForUpdate(Long walletId) {
        if (walletId == null) {
            throw new ResourceForbiddenException("Wallet access denied");
        }
        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        return toSummary(wallet);
    }

    @Override
    @Transactional
    public WalletSummary lockForUpdateAndVerifyActive(Long walletId) {
        if (walletId == null) {
            throw new ResourceForbiddenException("Wallet access denied");
        }
        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        if (wallet.getStatus() != WalletStatus.ACTIVE) {
            throw new IdempotencyConflictException("Wallet is not active: " + wallet.getStatus());
        }
        return toSummary(wallet);
    }

    @Override
    @Transactional
    public void applyBalanceDelta(Long walletId, BigDecimal signedDelta) {
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(signedDelta, "signedDelta must not be null");

        WalletEntity wallet = walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new ResourceForbiddenException("Wallet access denied"));
        BigDecimal newBalance = wallet.getBalance()
                .add(signedDelta)
                .setScale(wallet.getCurrency().scale(), RoundingMode.HALF_EVEN);
        if (newBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new InsufficientFundsException("Insufficient wallet balance");
        }
        wallet.setBalance(newBalance);
        walletRepository.saveAndFlush(wallet);
    }

    private void verifyApprovedFundingPayload(
            String payloadJson,
            Money expectedAmount,
            CurrencyCode expectedCurrency,
            String expectedRefId) {
        try {
            var node = jsonMapper.readTree(payloadJson);
            BigDecimal approvedAmount = node.path("amount").decimalValue();
            String approvedCurrency = node.path("currency").asText();
            String approvedRefId = node.path("referenceId").asText();
            if (approvedAmount == null
                    || approvedAmount.compareTo(expectedAmount.amount()) != 0
                    || !expectedCurrency.name().equals(approvedCurrency)
                    || !expectedRefId.equals(approvedRefId)) {
                throw new ResourceForbiddenException("Approval payload does not match funding request");
            }
        } catch (ResourceForbiddenException ex) {
            throw ex;
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException ex) {
            throw new ResourceForbiddenException("Approval payload could not be verified");
        }
    }

    private static String walletAuditShardKey(Long walletId) {
        return "WALLET-" + Math.floorMod(walletId.hashCode(), 16);
    }

    private UUID resolveSettlementAccountId(CurrencyCode currency) {
        try {
            return ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_" + currency.name());
        } catch (IllegalStateException ex) {
            throw new BadRequestException("Unsupported settlement currency: " + currency);
        }
    }

    private static WalletSummary toSummary(WalletEntity entity) {
        return new WalletSummary(
                entity.getId(),
                entity.getPublicId(),
                entity.getOwnerUserId(),
                entity.getLedgerAccountId(),
                entity.getCurrency(),
                entity.getBalance(),
                entity.getStatus(),
                entity.getKycTier());
    }

    private static WalletResponse toResponse(WalletEntity entity) {
        return new WalletResponse(
                entity.getId(),
                entity.getPublicId(),
                entity.getOwnerUserId(),
                entity.getLedgerAccountId(),
                entity.getCurrency(),
                entity.getBalance(),
                entity.getStatus(),
                entity.getKycTier(),
                entity.getCreatedAt());
    }
}
