package com.fintech.core.fraud.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.fraud.ApprovalGrantedEvent;
import com.fintech.core.fraud.MakerCheckerApi;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class MakerCheckerService implements MakerCheckerApi {

    public static final String ACTION_UNFREEZE_WALLET = "UNFREEZE_WALLET";
    public static final String ACTION_WALLET_FUND = "WALLET_FUND";
    private static final Set<String> ALLOWED_ACTIONS = Set.of(ACTION_UNFREEZE_WALLET, ACTION_WALLET_FUND);

    private static final long DEFAULT_TTL_SECONDS = 900L;
    private static final long MAX_TTL_SECONDS = 86400L;

    private final ApprovalRequestRepository approvalRequestRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditPublicApi auditPublicApi;
    private final JsonMapper jsonMapper;

    public MakerCheckerService(
            ApprovalRequestRepository approvalRequestRepository,
            ApplicationEventPublisher eventPublisher,
            AuditPublicApi auditPublicApi,
            JsonMapper jsonMapper) {
        this.approvalRequestRepository = approvalRequestRepository;
        this.eventPublisher = eventPublisher;
        this.auditPublicApi = auditPublicApi;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public ApprovalResponse createApprovalRequest(
            UUID makerId,
            String actionType,
            String targetId,
            String payloadJson,
            Long ttlSeconds) {
        String normalizedAction = actionType.trim();
        if (!ALLOWED_ACTIONS.contains(normalizedAction)) {
            throw new BadRequestException("Unsupported approval actionType: " + normalizedAction);
        }
        JsonNode parsedPayload = validateJson(payloadJson);
        if (ACTION_WALLET_FUND.equals(normalizedAction)) {
            validateWalletFundPayload(targetId.trim(), parsedPayload);
        }
        long effectiveTtl = ttlSeconds == null ? DEFAULT_TTL_SECONDS : ttlSeconds;
        if (effectiveTtl <= 0 || effectiveTtl > MAX_TTL_SECONDS) {
            throw new BadRequestException("ttlSeconds must be between 1 and " + MAX_TTL_SECONDS);
        }

        Instant now = Instant.now();
        ApprovalRequestEntity entity = new ApprovalRequestEntity(
                UUID.randomUUID(),
                normalizedAction,
                targetId.trim(),
                payloadJson.trim(),
                makerId,
                ApprovalStatus.PENDING,
                now.plusSeconds(effectiveTtl),
                now);

        ApprovalRequestEntity saved = approvalRequestRepository.saveAndFlush(entity);
        auditPublicApi.appendAuditEvent(
                "FRAUD",
                makerId.toString(),
                "APPROVAL_REQUEST_CREATED",
                jsonMapper.writeValueAsString(Map.of(
                        "approvalId", saved.getId().toString(),
                        "actionType", saved.getActionType(),
                        "targetId", saved.getTargetId())));

        return ApprovalResponse.from(saved);
    }

    @Transactional
    public ApprovalResponse approveRequest(UUID approvalId, UUID checkerId) {
        ApprovalRequestEntity entity = approvalRequestRepository.findByIdForUpdate(approvalId)
                .orElseThrow(() -> new BadRequestException("Approval request not found"));

        if (entity.getMakerId().equals(checkerId)) {
            throw new ResourceForbiddenException("Maker cannot approve their own request");
        }

        if (entity.getStatus() != ApprovalStatus.PENDING) {
            throw new IdempotencyConflictException(
                    "Approval request is already in status " + entity.getStatus());
        }

        Instant now = Instant.now();
        if (!entity.getExpiresAt().isAfter(now)) {
            throw new IdempotencyConflictException("Approval request has expired");
        }

        entity.setCheckerId(checkerId);
        entity.setStatus(ApprovalStatus.APPROVED);
        entity.setDecidedAt(now);

        ApprovalRequestEntity saved = approvalRequestRepository.saveAndFlush(entity);

        eventPublisher.publishEvent(new ApprovalGrantedEvent(
                saved.getId(),
                saved.getActionType(),
                saved.getTargetId(),
                saved.getPayload(),
                saved.getMakerId(),
                saved.getCheckerId(),
                now));

        auditPublicApi.appendAuditEvent(
                "FRAUD",
                checkerId.toString(),
                "APPROVAL_GRANTED",
                jsonMapper.writeValueAsString(Map.of(
                        "approvalId", saved.getId().toString(),
                        "makerId", saved.getMakerId().toString(),
                        "checkerId", saved.getCheckerId().toString())));

        return ApprovalResponse.from(saved);
    }

    @Override
    @Transactional
    public void consumeApprovedRequest(
            UUID approvalId,
            String expectedActionType,
            String expectedTargetId,
            Consumer<String> payloadValidator) {
        if (approvalId == null) {
            throw new ResourceForbiddenException("Maker-checker approvalId is required");
        }
        ApprovalRequestEntity entity = approvalRequestRepository.findByIdForUpdate(approvalId)
                .orElseThrow(() -> new ResourceForbiddenException("Approval request not found"));

        if (!entity.getActionType().equals(expectedActionType)
                || !entity.getTargetId().equals(expectedTargetId)) {
            throw new ResourceForbiddenException("Approval does not match target action or resource");
        }
        if (entity.getStatus() != ApprovalStatus.APPROVED) {
            throw new IdempotencyConflictException(
                    "Approval request is not usable in status " + entity.getStatus());
        }
        if (entity.getCheckerId() == null || entity.getMakerId().equals(entity.getCheckerId())) {
            throw new ResourceForbiddenException("Approval lacks distinct maker and checker");
        }
        Instant now = Instant.now();
        if (!entity.getExpiresAt().isAfter(now)) {
            throw new IdempotencyConflictException("Approval request has expired");
        }

        if (payloadValidator != null) {
            payloadValidator.accept(entity.getPayload());
        }

        entity.setStatus(ApprovalStatus.CONSUMED);
        entity.setConsumedAt(now);
        approvalRequestRepository.saveAndFlush(entity);

        auditPublicApi.appendAuditEvent(
                "FRAUD",
                entity.getCheckerId().toString(),
                "APPROVAL_CONSUMED",
                jsonMapper.writeValueAsString(Map.of(
                        "approvalId", entity.getId().toString(),
                        "actionType", entity.getActionType(),
                        "targetId", entity.getTargetId())));
    }

    private JsonNode validateJson(String payloadJson) {
        try {
            return jsonMapper.readTree(payloadJson);
        } catch (Exception ex) {
            throw new BadRequestException("payloadJson must be valid JSON");
        }
    }

    private static void validateWalletFundPayload(String targetId, JsonNode payload) {
        try {
            long walletId = Long.parseLong(targetId);
            if (walletId <= 0) {
                throw new BadRequestException("WALLET_FUND targetId must be a positive wallet ID");
            }
        } catch (NumberFormatException ex) {
            throw new BadRequestException("WALLET_FUND targetId must be a numeric wallet ID");
        }
        JsonNode amountNode = payload.get("amount");
        JsonNode currencyNode = payload.get("currency");
        JsonNode refNode = payload.get("referenceId");
        if (amountNode == null || amountNode.isNull() || !amountNode.isNumber()) {
            throw new BadRequestException("WALLET_FUND payload requires numeric amount");
        }
        BigDecimal amount = amountNode.decimalValue();
        if (amount.signum() <= 0) {
            throw new BadRequestException("WALLET_FUND payload amount must be positive");
        }
        if (currencyNode == null || currencyNode.isNull() || currencyNode.asText().isBlank()) {
            throw new BadRequestException("WALLET_FUND payload requires currency");
        }
        try {
            CurrencyCode.valueOf(currencyNode.asText().trim());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("WALLET_FUND payload currency is unsupported");
        }
        if (refNode == null || refNode.isNull() || refNode.asText().isBlank()) {
            throw new BadRequestException("WALLET_FUND payload requires referenceId");
        }
    }

    public record ApprovalResponse(
            UUID id,
            String actionType,
            String targetId,
            String payloadJson,
            UUID makerId,
            UUID checkerId,
            ApprovalStatus status,
            Instant expiresAt,
            Instant createdAt,
            Instant decidedAt) {

        static ApprovalResponse from(ApprovalRequestEntity entity) {
            return new ApprovalResponse(
                    entity.getId(),
                    entity.getActionType(),
                    entity.getTargetId(),
                    entity.getPayload(),
                    entity.getMakerId(),
                    entity.getCheckerId(),
                    entity.getStatus(),
                    entity.getExpiresAt(),
                    entity.getCreatedAt(),
                    entity.getDecidedAt());
        }
    }
}
