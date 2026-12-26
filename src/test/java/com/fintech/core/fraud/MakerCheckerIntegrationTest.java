package com.fintech.core.fraud;

import com.fintech.core.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RecordApplicationEvents
class MakerCheckerIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEvents applicationEvents;

    @Test
    void enforcesMakerCheckerSeparationInJavaAndDbAndHandlesExpiryAndApprovalEvent() throws Exception {
        String password = "StrongPassword123!";
        String admin1Email = "mc-admin1-" + UUID.randomUUID() + "@fintech.ng";
        String admin2Email = "mc-admin2-" + UUID.randomUUID() + "@fintech.ng";
        String customerEmail = "mc-cust-" + UUID.randomUUID() + "@fintech.ng";

        UUID admin1Id = register(admin1Email, password);
        UUID admin2Id = register(admin2Email, password);
        UUID customerId = register(customerEmail, password);

        jdbcTemplate.update("UPDATE auth.app_users SET role = 'ADMIN' WHERE id IN (?, ?)", admin1Id, admin2Id);

        String admin1Token = login(admin1Email, password);
        String admin2Token = login(admin2Email, password);

        long walletId = createWallet(admin1Token, customerId);
        mockMvc.perform(post("/api/v1/wallets/" + walletId + "/freeze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"Maker checker test freeze"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FROZEN"));

        // 1. Admin1 (maker) creates approval request to unfreeze wallet
        MvcResult createRes = mockMvc.perform(post("/api/v1/approvals")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "actionType": "UNFREEZE_WALLET",
                                  "targetId": "%d",
                                  "payloadJson": "{\\"reason\\":\\"Verified KYC\\"}",
                                  "ttlSeconds": 600
                                }
                                """.formatted(walletId)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode createdJson = jsonMapper.readTree(createRes.getResponse().getContentAsString());
        UUID approvalId = UUID.fromString(createdJson.get("id").asText());

        // 2. Maker approving own request is rejected in Java (403 Forbidden)
        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token))
                .andExpect(status().isForbidden());

        // 3. Direct SQL self-approval is blocked by PG CHECK (checker_id IS NULL OR maker_id <> checker_id)
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE fraud.approval_requests SET checker_id = maker_id, status = 'APPROVED' WHERE id = ?",
                approvalId))
                .isInstanceOf(DataIntegrityViolationException.class);

        // 4. Second ADMIN (admin2) succeeds and emits ApprovalGrantedEvent
        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.checkerId").value(admin2Id.toString()));

        List<ApprovalGrantedEvent> grantedEvents = applicationEvents.stream(ApprovalGrantedEvent.class)
                .filter(e -> e.approvalId().equals(approvalId))
                .toList();
        assertThat(grantedEvents).hasSize(1);
        assertThat(grantedEvents.getFirst().makerId()).isEqualTo(admin1Id);
        assertThat(grantedEvents.getFirst().checkerId()).isEqualTo(admin2Id);
        assertThat(grantedEvents.getFirst().actionType()).isEqualTo("UNFREEZE_WALLET");

        // WalletApprovalListener reacts to ApprovalGrantedEvent and unfreezes wallet
        awaitWalletStatus(walletId, "ACTIVE");

        // 5. Expired approval request is rejected with 409 Conflict
        MvcResult expiredCreateRes = mockMvc.perform(post("/api/v1/approvals")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "actionType": "UNFREEZE_WALLET",
                                  "targetId": "%d",
                                  "payloadJson": "{\\"reason\\":\\"Expired check\\"}",
                                  "ttlSeconds": 60
                                }
                                """.formatted(walletId)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID expiredApprovalId = UUID.fromString(
                jsonMapper.readTree(expiredCreateRes.getResponse().getContentAsString()).get("id").asText());

        jdbcTemplate.update(
                "UPDATE fraud.approval_requests SET expires_at = now() - interval '5 minutes' WHERE id = ?",
                expiredApprovalId);

        mockMvc.perform(post("/api/v1/approvals/" + expiredApprovalId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin2Token))
                .andExpect(status().isConflict());

        // 6. Unknown actionType is rejected by allowlist with 400 Bad Request
        mockMvc.perform(post("/api/v1/approvals")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "actionType": "ARBITRARY_BYPASS",
                                  "targetId": "%d",
                                  "payloadJson": "{}"
                                }
                                """.formatted(walletId)))
                .andExpect(status().isBadRequest());
    }

    private void awaitWalletStatus(long walletId, String expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        String latest = null;
        while (Instant.now().isBefore(deadline)) {
            latest = jdbcTemplate.queryForObject(
                    "SELECT status FROM wallet.wallets WHERE id = ?",
                    String.class,
                    walletId);
            if (expected.equals(latest)) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(latest).isEqualTo(expected);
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

    private long createWallet(String adminToken, UUID ownerUserId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/wallets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerUserId":"%s","currency":"NGN"}
                                """.formatted(ownerUserId)))
                .andExpect(status().isCreated())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
    }
}
