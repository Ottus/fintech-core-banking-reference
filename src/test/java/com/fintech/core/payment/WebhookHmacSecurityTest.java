package com.fintech.core.payment;

import com.fintech.core.IntegrationTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WebhookHmacSecurityTest extends IntegrationTestSupport {

    private static final HexFormat HEX = HexFormat.of();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockNipAdapter mockNipAdapter;

    @Value("${app.payment.nip-webhook-secret:dev_nip_webhook_secret_change_me}")
    private String webhookSecret;

    @AfterEach
    void resetNipAdapter() {
        mockNipAdapter.reset();
    }

    @Test
    void rejectsForgedHmacStaleTimestampAndReplayedEventWhileAcceptingValidWebhook() throws Exception {
        String password = "StrongPassword123!";
        String customerEmail = "nip-wh-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "nip-wh-teller-" + UUID.randomUUID() + "@fintech.ng";

        UUID customerId = register(customerEmail, password);
        UUID tellerId = register(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String customerToken = login(customerEmail, password);
        String tellerToken = login(tellerEmail, password);

        long walletId = createWallet(tellerToken, customerId);
        fundWallet(tellerToken, walletId, "500.00");

        // Hold outbound transfer in PENDING_RECONCILIATION so webhook can settle it
        mockNipAdapter.setOutboundMode(MockNipAdapter.Mode.TIMEOUT);

        MvcResult transferRes = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "NIP_OUTBOUND",
                                  "sourceWalletId": %d,
                                  "destBankCode": "058",
                                  "destAccountNumber": "0123456789",
                                  "nameEnquiryRef": "NEQ-058-0123456789",
                                  "amount": 100.00,
                                  "currency": "NGN",
                                  "description": "Webhook HMAC test"
                                }
                                """.formatted(walletId)))
                .andExpect(status().isAccepted())
                .andReturn();

        UUID transferId = UUID.fromString(
                jsonMapper.readTree(transferRes.getResponse().getContentAsString()).get("transferId").asText());

        awaitTransferStatus(transferId, "PENDING_RECONCILIATION");

        String webhookEventId = "wh-evt-" + UUID.randomUUID();
        String tamperedBody = """
                {"webhookEventId":"wh-tampered-%s","transferId":"%s","nipSessionId":"NIP-WH-001","status":"SUCCESS","amount":999.00,"currency":"NGN","reason":"Tampered"}
                """.formatted(UUID.randomUUID(), transferId).trim();
        long freshTs = Instant.now().getEpochSecond();
        String tamperedSig = signHmac(webhookSecret, freshTs + "." + tamperedBody);
        mockMvc.perform(post("/api/v1/payments/webhooks/nip")
                        .header("X-Nip-Timestamp", String.valueOf(freshTs))
                        .header("X-Nip-Signature", tamperedSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tamperedBody))
                .andExpect(status().isConflict());

        String rawBody = """
                {"webhookEventId":"%s","transferId":"%s","nipSessionId":"NIP-WH-001","status":"SUCCESS","amount":100.00,"currency":"NGN","reason":"Settled"}
                """.formatted(webhookEventId, transferId).trim();

        // 1. Forged HMAC -> 401
        mockMvc.perform(post("/api/v1/payments/webhooks/nip")
                        .header("X-Nip-Timestamp", String.valueOf(freshTs))
                        .header("X-Nip-Signature", "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized());

        // 2. Stale timestamp (> 5 minutes old) with valid signature -> 401
        long staleTs = Instant.now().getEpochSecond() - 360L;
        String staleSig = signHmac(webhookSecret, staleTs + "." + rawBody);
        mockMvc.perform(post("/api/v1/payments/webhooks/nip")
                        .header("X-Nip-Timestamp", String.valueOf(staleTs))
                        .header("X-Nip-Signature", staleSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized());

        // Transfer must still be PENDING_RECONCILIATION
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.transfers WHERE id = ?",
                String.class,
                transferId)).isEqualTo("PENDING_RECONCILIATION");

        // 3. Valid signature & fresh timestamp -> 200 OK
        String validSig = signHmac(webhookSecret, freshTs + "." + rawBody);
        mockMvc.perform(post("/api/v1/payments/webhooks/nip")
                        .header("X-Nip-Timestamp", String.valueOf(freshTs))
                        .header("X-Nip-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.transfers WHERE id = ?",
                String.class,
                transferId)).isEqualTo("COMPLETED");

        // 4. Replayed webhook_event_id with fresh timestamp & valid signature -> 409 Conflict
        long replayTs = Instant.now().getEpochSecond();
        String replaySig = signHmac(webhookSecret, replayTs + "." + rawBody);
        mockMvc.perform(post("/api/v1/payments/webhooks/nip")
                        .header("X-Nip-Timestamp", String.valueOf(replayTs))
                        .header("X-Nip-Signature", replaySig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isConflict());

        Integer receiptCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment.webhook_events WHERE webhook_event_id = ?",
                Integer.class,
                webhookEventId);
        assertThat(receiptCount).isEqualTo(1);
    }

    private void awaitTransferStatus(UUID transferId, String expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        String latest = null;
        while (Instant.now().isBefore(deadline)) {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT status FROM transfer.transfers WHERE id = ?",
                    String.class,
                    transferId);
            if (!rows.isEmpty()) {
                latest = rows.getFirst();
                if (expected.equals(latest)) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        assertThat(latest).isEqualTo(expected);
    }

    private static String signHmac(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HEX.formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }

    private UUID register(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(jsonMapper.readTree(res.getResponse().getContentAsString()).get("userId").asText());
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private long createWallet(String tellerToken, UUID ownerUserId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/wallets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerUserId":"%s","currency":"NGN"}
                                """.formatted(ownerUserId)))
                .andExpect(status().isCreated())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
    }

    private void fundWallet(String tellerToken, long walletId, String amount) throws Exception {
        String refId = "FUND-" + UUID.randomUUID();
        UUID approvalId = createApprovedWalletFund(
                mockMvc, jsonMapper, jdbcTemplate, tellerToken, walletId, amount, "NGN", refId);
        mockMvc.perform(post("/api/v1/wallets/" + walletId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":%s,"currency":"NGN","referenceId":"%s","approvalId":"%s"}
                                """.formatted(amount, refId, approvalId)))
                .andExpect(status().isOk());
    }
}
