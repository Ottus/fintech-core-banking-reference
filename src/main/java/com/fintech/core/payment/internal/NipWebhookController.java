package com.fintech.core.payment.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.TransferPublicApi;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments/webhooks")
public class NipWebhookController {

    private static final long MAX_TIMESTAMP_DRIFT_SECONDS = 300L;
    private static final String DEFAULT_DEV_WEBHOOK_SECRET = "dev_nip_webhook_secret_change_me";
    private static final HexFormat HEX = HexFormat.of();

    private final WebhookEventRepository webhookEventRepository;
    private final NipTransactionRepository nipTransactionRepository;
    private final TransferPublicApi transferPublicApi;
    private final AuditPublicApi auditPublicApi;
    private final JsonMapper jsonMapper;
    private final Environment environment;
    private final String webhookSecret;

    public NipWebhookController(
            WebhookEventRepository webhookEventRepository,
            NipTransactionRepository nipTransactionRepository,
            TransferPublicApi transferPublicApi,
            AuditPublicApi auditPublicApi,
            JsonMapper jsonMapper,
            Environment environment,
            @Value("${app.payment.nip-webhook-secret:" + DEFAULT_DEV_WEBHOOK_SECRET + "}") String webhookSecret) {
        this.webhookEventRepository = webhookEventRepository;
        this.nipTransactionRepository = nipTransactionRepository;
        this.transferPublicApi = transferPublicApi;
        this.auditPublicApi = auditPublicApi;
        this.jsonMapper = jsonMapper;
        this.environment = environment;
        this.webhookSecret = webhookSecret;
    }

    @PostConstruct
    void validateProductionSecret() {
        if (environment.acceptsProfiles(Profiles.of("prod"))
                && (webhookSecret == null || webhookSecret.isBlank()
                || DEFAULT_DEV_WEBHOOK_SECRET.equals(webhookSecret))) {
            throw new IllegalStateException("Production profile requires app.payment.nip-webhook-secret");
        }
    }

    @PostMapping("/nip")
    @Transactional
    public ResponseEntity<WebhookAckResponse> handleNipWebhook(
            @RequestHeader(value = "X-Nip-Timestamp", required = false) String timestampHeader,
            @RequestHeader(value = "X-Nip-Signature", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw new BadCredentialsException("Missing webhook payload");
        }
        if (timestampHeader == null || timestampHeader.isBlank()
                || signatureHeader == null || signatureHeader.isBlank()) {
            throw new BadCredentialsException("Missing webhook security headers");
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException ex) {
            throw new BadCredentialsException("Invalid webhook timestamp");
        }

        long drift = Math.abs(Instant.now().getEpochSecond() - timestampSeconds);
        if (drift > MAX_TIMESTAMP_DRIFT_SECONDS) {
            throw new BadCredentialsException("Stale webhook timestamp");
        }

        String rawBodyString = new String(rawBody, StandardCharsets.UTF_8);
        byte[] expectedHmac = computeHmacSha256(
                webhookSecret.getBytes(StandardCharsets.UTF_8),
                (timestampHeader.trim() + "." + rawBodyString).getBytes(StandardCharsets.UTF_8));
        byte[] providedHmac = decodeHexSignature(signatureHeader);

        if (!MessageDigest.isEqual(expectedHmac, providedHmac)) {
            throw new BadCredentialsException("Invalid webhook signature");
        }

        NipWebhookPayload payload;
        try {
            payload = jsonMapper.readValue(rawBody, NipWebhookPayload.class);
        } catch (Exception ex) {
            throw new BadRequestException("Malformed webhook JSON payload");
        }

        if (payload == null
                || payload.webhookEventId() == null || payload.webhookEventId().isBlank()
                || payload.transferId() == null
                || payload.status() == null || payload.status().isBlank()
                || payload.amount() == null || payload.amount().signum() <= 0
                || payload.currency() == null) {
            throw new BadRequestException("Missing required webhook fields");
        }

        // Cross-check settled amount and currency before accepting the webhook receipt or mutating transfer state.
        nipTransactionRepository.findByTransferIdForUpdate(payload.transferId()).ifPresent(tx -> {
            if (tx.getCurrency() != payload.currency() || tx.getAmount().compareTo(payload.amount()) != 0) {
                throw new IdempotencyConflictException(
                        "Webhook amount/currency mismatch for transfer " + payload.transferId());
            }
        });
        transferPublicApi.verifyNipSettlementAmount(payload.transferId(), payload.amount(), payload.currency());

        String normalizedEventId = payload.webhookEventId().trim();
        String payloadHash = sha256Hex(rawBody);
        try {
            webhookEventRepository.saveAndFlush(new WebhookEventEntity(
                    UUID.randomUUID(),
                    normalizedEventId,
                    payloadHash,
                    Instant.now()));
        } catch (DataIntegrityViolationException ex) {
            throw new IdempotencyConflictException("Duplicate webhook_event_id: " + normalizedEventId);
        }

        String rawStatus = payload.status().trim();
        String normalizedStatus;
        if ("SUCCESS".equals(rawStatus) || "success".equals(rawStatus)) {
            normalizedStatus = "SUCCESS";
            updateNipTransactionIfPresent(payload.transferId(), NipTransactionStatus.SUCCESS, payload.nipSessionId(), null);
            transferPublicApi.markCompletedFromNip(payload.transferId(), payload.nipSessionId());
        } else if ("FAILED".equals(rawStatus) || "failed".equals(rawStatus)) {
            normalizedStatus = "FAILED";
            String reason = payload.reason() == null || payload.reason().isBlank()
                    ? "Webhook reported NIP failure"
                    : payload.reason();
            updateNipTransactionIfPresent(payload.transferId(), NipTransactionStatus.FAILED, payload.nipSessionId(), reason);
            transferPublicApi.refundFailedNipTransfer(payload.transferId(), reason);
        } else {
            throw new BadRequestException("Unsupported NIP webhook status");
        }

        auditPublicApi.appendAuditEvent(
                "PAYMENT",
                "NIP_WEBHOOK",
                "NIP_WEBHOOK_PROCESSED",
                jsonMapper.writeValueAsString(Map.of(
                        "webhookEventId", normalizedEventId,
                        "transferId", payload.transferId().toString(),
                        "status", normalizedStatus)));

        return ResponseEntity.ok(new WebhookAckResponse(normalizedEventId, normalizedStatus));
    }

    private void updateNipTransactionIfPresent(
            UUID transferId,
            NipTransactionStatus status,
            String nipSessionId,
            String error) {
        nipTransactionRepository.findByTransferIdForUpdate(transferId).ifPresent(tx -> {
            if (tx.getStatus() == NipTransactionStatus.PENDING
                    || tx.getStatus() == NipTransactionStatus.PENDING_RECONCILIATION) {
                tx.setStatus(status);
                tx.setNextTsqAt(null);
                if (nipSessionId != null && !nipSessionId.isBlank()) {
                    tx.setNipSessionId(nipSessionId);
                }
                tx.setLastError(truncate(error, 255));
                tx.setUpdatedAt(Instant.now());
                nipTransactionRepository.save(tx);
            }
        });
    }

    private static byte[] computeHmacSha256(byte[] secret, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", ex);
        }
    }

    private static byte[] decodeHexSignature(String signatureHeader) {
        String normalized = signatureHeader.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256=")) {
            normalized = normalized.substring("sha256=".length());
        }
        if (normalized.length() != 64) {
            throw new BadCredentialsException("Invalid webhook signature format");
        }
        try {
            return HEX.parseHex(normalized);
        } catch (IllegalArgumentException ex) {
            throw new BadCredentialsException("Invalid webhook signature encoding");
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String sanitized = PiiMasker.sanitizeLog(value);
        return sanitized.length() <= maxLen ? sanitized : sanitized.substring(0, maxLen);
    }

    public record NipWebhookPayload(
            String webhookEventId,
            UUID transferId,
            String nipSessionId,
            String status,
            BigDecimal amount,
            CurrencyCode currency,
            String reason) {
    }

    public record WebhookAckResponse(String webhookEventId, String status) {
    }
}
