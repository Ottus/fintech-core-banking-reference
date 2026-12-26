package com.fintech.core.openbanking.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.Role;
import com.fintech.core.openbanking.ConsentStatus;
import com.fintech.core.openbanking.OpenBankingDtos.AccountSummaryResponse;
import com.fintech.core.openbanking.OpenBankingDtos.ConsentResponse;
import com.fintech.core.openbanking.OpenBankingDtos.CreateConsentRequest;
import com.fintech.core.openbanking.OpenBankingDtos.ProviderAccountProjection;
import com.fintech.core.openbanking.OpenBankingDtos.ProviderConsentGrant;
import com.fintech.core.openbanking.OpenBankingProvider;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.wallet.WalletPublicApi;
import com.fintech.core.wallet.WalletSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class ConsentService {

    private static final Logger log = LoggerFactory.getLogger(ConsentService.class);
    private static final String AUDIT_SHARD_KEY = "openbanking";
    private static final long DEFAULT_CONSENT_TTL_DAYS = 90L;

    private final ConsentRepository consentRepository;
    private final OpenBankingProvider openBankingProvider;
    private final WalletPublicApi walletPublicApi;
    private final AuditPublicApi auditPublicApi;
    private final JsonMapper jsonMapper;

    public ConsentService(
            ConsentRepository consentRepository,
            OpenBankingProvider openBankingProvider,
            WalletPublicApi walletPublicApi,
            AuditPublicApi auditPublicApi,
            JsonMapper jsonMapper) {
        this.consentRepository = consentRepository;
        this.openBankingProvider = openBankingProvider;
        this.walletPublicApi = walletPublicApi;
        this.auditPublicApi = auditPublicApi;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public ConsentResponse createConsent(AuthenticatedActor actor, CreateConsentRequest request) {
        if (actor == null || actor.role() != Role.CUSTOMER) {
            throw new ResourceForbiddenException("Access denied");
        }

        Instant now = Instant.now();
        Instant expiresAt = request.expiresAt() != null
                ? request.expiresAt()
                : now.plus(DEFAULT_CONSENT_TTL_DAYS, ChronoUnit.DAYS);
        if (!expiresAt.isAfter(now)) {
            throw new BadRequestException("Consent expiry must be in the future");
        }

        String tppId = request.tppId().trim();
        String scopes = request.scopes().trim();
        UUID consentId = UUID.randomUUID();

        ProviderConsentGrant grant = openBankingProvider.registerConsent(
                consentId,
                actor.userId(),
                tppId,
                scopes);

        ConsentEntity entity = new ConsentEntity(
                consentId,
                actor.userId(),
                tppId,
                scopes,
                ConsentStatus.GRANTED,
                grant.providerTokenMasked(),
                expiresAt,
                null,
                now);
        consentRepository.saveAndFlush(entity);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("consentId", entity.getId().toString());
        auditPayload.put("customerUserId", entity.getCustomerUserId().toString());
        auditPayload.put("tppId", entity.getTppId());
        auditPayload.put("scopes", entity.getScopes());
        auditPayload.put("status", entity.getStatus().name());
        auditPayload.put("expiresAt", entity.getExpiresAt().toString());
        auditPublicApi.appendAuditEvent(
                AUDIT_SHARD_KEY,
                actor.userId().toString(),
                "OPENBANKING_CONSENT_GRANTED",
                serializeAuditPayload(auditPayload));

        log.info("Granted OpenBanking consentId={} actorId={} tppId={}",
                entity.getId().toString().replace('\r', ' ').replace('\n', ' '),
                actor.userId().toString().replace('\r', ' ').replace('\n', ' '),
                PiiMasker.sanitizeLog(entity.getTppId()).replace('\r', ' ').replace('\n', ' '));
        return toResponse(entity);
    }

    @Transactional
    public ConsentResponse revokeConsent(AuthenticatedActor actor, UUID consentId) {
        if (actor == null || consentId == null) {
            throw new ResourceForbiddenException("Access denied");
        }

        ConsentEntity entity = consentRepository.findByIdForUpdate(consentId)
                .orElseThrow(() -> new ResourceForbiddenException("Access denied"));

        boolean isAdmin = actor.role() == Role.ADMIN;
        boolean isOwnerCustomer = actor.role() == Role.CUSTOMER
                && entity.getCustomerUserId().equals(actor.userId());
        if (!isAdmin && !isOwnerCustomer) {
            throw new ResourceForbiddenException("Access denied");
        }

        if (entity.getStatus() != ConsentStatus.REVOKED) {
            Instant revokedAt = Instant.now();
            entity.revoke(revokedAt);
            openBankingProvider.revokeConsent(entity.getId(), entity.getTppId(), entity.getProviderTokenMasked());
            consentRepository.saveAndFlush(entity);

            Map<String, Object> auditPayload = new LinkedHashMap<>();
            auditPayload.put("consentId", entity.getId().toString());
            auditPayload.put("customerUserId", entity.getCustomerUserId().toString());
            auditPayload.put("tppId", entity.getTppId());
            auditPayload.put("status", entity.getStatus().name());
            auditPayload.put("revokedAt", revokedAt.toString());
            auditPublicApi.appendAuditEvent(
                    AUDIT_SHARD_KEY,
                    actor.userId().toString(),
                    "OPENBANKING_CONSENT_REVOKED",
                    serializeAuditPayload(auditPayload));

            log.info("Revoked OpenBanking consentId={} actorId={} role={}",
                    entity.getId().toString().replace('\r', ' ').replace('\n', ' '),
                    actor.userId().toString().replace('\r', ' ').replace('\n', ' '),
                    actor.role().name().replace('\r', ' ').replace('\n', ' '));
        }

        return toResponse(entity);
    }

    @Transactional(readOnly = true)
    public AccountSummaryResponse getAccountSummary(AuthenticatedActor actor, Long walletId, UUID consentId) {
        if (actor == null || actor.role() != Role.CUSTOMER || walletId == null || consentId == null) {
            throw new ResourceForbiddenException("Access denied");
        }

        WalletSummary wallet = walletPublicApi.getOwnedOrAuthorizedWallet(walletId, actor);
        if (!wallet.ownerUserId().equals(actor.userId())) {
            throw new ResourceForbiddenException("Access denied");
        }

        ConsentEntity consent = consentRepository.findById(consentId)
                .orElseThrow(() -> new ResourceForbiddenException("Access denied"));

        if (!consent.getCustomerUserId().equals(actor.userId())
                || !consent.getCustomerUserId().equals(wallet.ownerUserId())) {
            throw new ResourceForbiddenException("Access denied");
        }

        Instant now = Instant.now();
        if (consent.getStatus() != ConsentStatus.GRANTED || !consent.getExpiresAt().isAfter(now)) {
            throw new ResourceForbiddenException("Access denied");
        }
        if (!hasScope(consent.getScopes(), "accounts:read")) {
            throw new ResourceForbiddenException("Access denied");
        }

        ProviderAccountProjection projection = openBankingProvider.fetchMaskedAccountSummary(
                wallet,
                consent.getId(),
                consent.getTppId(),
                consent.getProviderTokenMasked());

        return new AccountSummaryResponse(
                consent.getId(),
                wallet.id(),
                wallet.publicId(),
                projection.maskedAccountReference(),
                projection.maskedProviderToken(),
                projection.providerName(),
                consent.getTppId(),
                consent.getScopes(),
                wallet.currency(),
                wallet.balance(),
                wallet.status().name(),
                wallet.kycTier().name(),
                now);
    }

    private static boolean hasScope(String scopes, String requiredScope) {
        if (scopes == null || scopes.isBlank()) {
            return false;
        }
        for (String token : scopes.trim().split("\\s+")) {
            if (requiredScope.equals(token)) {
                return true;
            }
        }
        return false;
    }

    private String serializeAuditPayload(Map<String, Object> payload) {
        try {
            return jsonMapper.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize OpenBanking audit payload", ex);
        }
    }

    private static ConsentResponse toResponse(ConsentEntity entity) {
        return new ConsentResponse(
                entity.getId(),
                entity.getCustomerUserId(),
                entity.getTppId(),
                entity.getScopes(),
                entity.getStatus(),
                entity.getProviderTokenMasked(),
                entity.getExpiresAt(),
                entity.getRevokedAt(),
                entity.getCreatedAt());
    }
}
