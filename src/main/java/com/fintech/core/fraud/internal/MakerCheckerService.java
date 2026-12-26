package com.fintech.core.fraud.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.fraud.ApprovalGrantedEvent;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class MakerCheckerService {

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
        validateJson(payloadJson);
        long effectiveTtl = ttlSeconds == null ? DEFAULT_TTL_SECONDS : ttlSeconds;
        if (effectiveTtl <= 0 || effectiveTtl > MAX_TTL_SECONDS) {
            throw new BadRequestException("ttlSeconds must be between 1 and " + MAX_TTL_SECONDS);
        }

        Instant now = Instant.now();
        ApprovalRequestEntity entity = new ApprovalRequestEntity(
                UUID.randomUUID(),
                actionType.trim(),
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

    private void validateJson(String payloadJson) {
        try {
            jsonMapper.readTree(payloadJson);
        } catch (Exception ex) {
            throw new BadRequestException("payloadJson must be valid JSON");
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
