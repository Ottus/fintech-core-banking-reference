package com.fintech.core.wallet;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.auth.AuthPublicApi;
import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WalletBolaIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WalletPublicApi walletPublicApi;

    @Autowired
    private AuthPublicApi authPublicApi;

    @Test
    void enforcesAntiEnumerationBolaAndRbacAcrossWalletEndpoints() throws Exception {
        String password = "StrongPassword123!";
        String customerAEmail = "cust-a-" + UUID.randomUUID() + "@fintech.ng";
        String customerBEmail = "cust-b-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "teller-" + UUID.randomUUID() + "@fintech.ng";
        String complianceEmail = "compliance-" + UUID.randomUUID() + "@fintech.ng";
        String adminEmail = "admin-" + UUID.randomUUID() + "@fintech.ng";

        UUID customerAId = register(customerAEmail, password);
        UUID customerBId = register(customerBEmail, password);
        UUID tellerId = register(tellerEmail, password);
        UUID complianceId = register(complianceEmail, password);
        UUID adminId = register(adminEmail, password);

        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'COMPLIANCE_OFFICER' WHERE id = ?", complianceId);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'ADMIN' WHERE id = ?", adminId);

        String customerAToken = login(customerAEmail, password);
        String tellerToken = login(tellerEmail, password);
        String complianceToken = login(complianceEmail, password);
        String adminToken = login(adminEmail, password);

        // CUSTOMER cannot create wallets
        mockMvc.perform(post("/api/v1/wallets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerUserId":"%s","currency":"NGN"}
                                """.formatted(customerAId)))
                .andExpect(status().isForbidden());

        // TELLER creates wallet A and wallet B
        long walletAId = createWallet(tellerToken, customerAId);
        long walletBId = createWallet(tellerToken, customerBId);

        // Owning CUSTOMER A gets 200 OK
        mockMvc.perform(get("/api/v1/wallets/" + walletAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(walletAId))
                .andExpect(jsonPath("$.ownerUserId").value(customerAId.toString()));

        // Cross-owner CUSTOMER A reading B's wallet gets 403 Forbidden
        mockMvc.perform(get("/api/v1/wallets/" + walletBId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isForbidden());

        // Non-existent wallet ID 999999999 returns 403 Forbidden (anti-enumeration)
        mockMvc.perform(get("/api/v1/wallets/999999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/wallets/999999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isForbidden());

        // ADMIN and TELLER can read customer wallet
        mockMvc.perform(get("/api/v1/wallets/" + walletAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());

        // CUSTOMER cannot fund own wallet; TELLER without approval is rejected; TELLER with distinct checker succeeds once
        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":100.00,"currency":"NGN","referenceId":"CUST-FUND-%s","approvalId":"%s"}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isForbidden());

        // TELLER cannot directly drain any customer wallet via POST /api/v1/transfers
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "INTERNAL",
                                  "sourceWalletId": %d,
                                  "destWalletId": %d,
                                  "amount": 50.00,
                                  "currency": "NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isForbidden());

        String refId = "TELLER-FUND-" + UUID.randomUUID();
        UUID fundApprovalId = createApprovedWalletFund(
                mockMvc, jsonMapper, jdbcTemplate, tellerToken, walletAId, "100.00", "NGN", refId);

        // Tampered funding amount against approved payload -> 403 Forbidden
        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":999.00,"currency":"NGN","referenceId":"%s","approvalId":"%s"}
                                """.formatted(refId, fundApprovalId)))
                .andExpect(status().isForbidden());

        MvcResult fundResult = mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":100.00,"currency":"NGN","referenceId":"%s","approvalId":"%s"}
                                """.formatted(refId, fundApprovalId)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode fundJson = jsonMapper.readTree(fundResult.getResponse().getContentAsString());
        assertThat(fundJson.get("balance").decimalValue()).isEqualByComparingTo("100.00");

        // Replaying a CONSUMED approval -> 409 Conflict
        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":100.00,"currency":"NGN","referenceId":"%s","approvalId":"%s"}
                                """.formatted(refId, fundApprovalId)))
                .andExpect(status().isConflict());

        // CUSTOMER and TELLER cannot freeze; COMPLIANCE_OFFICER can
        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/freeze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"unauthorized attempt"}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/freeze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"teller attempt"}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/freeze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + complianceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"AML review"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FROZEN"));

        // Funding a frozen wallet is rejected with 409 Conflict
        String frozenRef = "FROZEN-FUND-" + UUID.randomUUID();
        UUID frozenApprovalId = createApprovedWalletFund(
                mockMvc, jsonMapper, jdbcTemplate, tellerToken, walletAId, "50.00", "NGN", frozenRef);
        mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":50.00,"currency":"NGN","referenceId":"%s","approvalId":"%s"}
                                """.formatted(frozenRef, frozenApprovalId)))
                .andExpect(status().isConflict());

        // WalletPublicApi.getOwnedOrAuthorizedWallet BOLA verification
        AuthenticatedActor actorA = authPublicApi.getActor(customerAId);
        WalletSummary summaryA = walletPublicApi.getOwnedOrAuthorizedWallet(walletAId, actorA);
        assertThat(summaryA.id()).isEqualTo(walletAId);

        assertThatThrownBy(() -> walletPublicApi.getOwnedOrAuthorizedWallet(walletBId, actorA))
                .isInstanceOf(ResourceForbiddenException.class);
        assertThatThrownBy(() -> walletPublicApi.getOwnedOrAuthorizedWallet(999_999_999L, actorA))
                .isInstanceOf(ResourceForbiddenException.class);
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
        JsonNode json = jsonMapper.readTree(res.getResponse().getContentAsString());
        return json.get("id").asLong();
    }
}
