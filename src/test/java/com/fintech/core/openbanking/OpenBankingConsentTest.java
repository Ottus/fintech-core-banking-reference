package com.fintech.core.openbanking;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.audit.AuditPublicApi;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OpenBankingConsentTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AuditPublicApi auditPublicApi;

    @Test
    void grantedConsentPermitsMaskedSummaryAndWritesAuditTrail() throws Exception {
        UserSession customer = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletId = createAndFundWallet(adminToken, customer.userId(), "2500.00");

        MvcResult createResult = mockMvc.perform(post("/api/v1/openbanking/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tppId":"tpp-mono-001","scopes":"accounts:read balance:read"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode consentJson = jsonMapper.readTree(createResult.getResponse().getContentAsString());
        UUID consentId = UUID.fromString(consentJson.get("consentId").asText());
        String maskedToken = consentJson.get("providerTokenMasked").asText();
        assertThat(consentJson.get("status").asText()).isEqualTo("GRANTED");
        assertThat(maskedToken).startsWith("mono_*");

        MvcResult summaryByHeader = mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode summaryJson = jsonMapper.readTree(summaryByHeader.getResponse().getContentAsString());
        assertThat(summaryJson.get("consentId").asText()).isEqualTo(consentId.toString());
        assertThat(summaryJson.get("walletId").asLong()).isEqualTo(walletId);
        assertThat(summaryJson.get("currency").asText()).isEqualTo("NGN");
        assertThat(new BigDecimal(summaryJson.get("availableBalance").asText()))
                .isEqualByComparingTo("2500.00");
        assertThat(summaryJson.get("maskedAccountReference").asText()).startsWith("****");
        assertThat(summaryJson.get("maskedProviderToken").asText()).isEqualTo(maskedToken);
        assertThat(summaryJson.get("providerName").asText()).isEqualTo("MONO_OPEN_BANKING");
        assertThat(summaryJson.get("tppId").asText()).isEqualTo("tpp-mono-001");

        // Also supports consentId query parameter
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .queryParam("consentId", consentId.toString()))
                .andExpect(status().isOk());

        Integer grantAuditCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM audit.audit_logs
                WHERE shard_key = 'openbanking' AND actor_id = ? AND action = 'OPENBANKING_CONSENT_GRANTED'
                """,
                Integer.class,
                customer.userId().toString());
        assertThat(grantAuditCount).isNotNull().isGreaterThanOrEqualTo(1);
        assertThat(auditPublicApi.verifyChain("openbanking")).isTrue();
    }

    @Test
    void revokedConsentReturns403AndLogsAuditTrail() throws Exception {
        UserSession customer = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletId = createAndFundWallet(adminToken, customer.userId(), "1000.00");

        UUID consentId = createConsent(customer.accessToken(), "tpp-mono-revoke");

        MvcResult revokeResult = mockMvc.perform(post("/api/v1/openbanking/consents/{id}/revoke", consentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode revokedJson = jsonMapper.readTree(revokeResult.getResponse().getContentAsString());
        assertThat(revokedJson.get("status").asText()).isEqualTo("REVOKED");
        assertThat(revokedJson.get("revokedAt").isNull()).isFalse();

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .queryParam("consentId", consentId.toString()))
                .andExpect(status().isForbidden());

        Integer revokeAuditCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM audit.audit_logs
                WHERE shard_key = 'openbanking' AND actor_id = ? AND action = 'OPENBANKING_CONSENT_REVOKED'
                """,
                Integer.class,
                customer.userId().toString());
        assertThat(revokeAuditCount).isNotNull().isGreaterThanOrEqualTo(1);
        assertThat(auditPublicApi.verifyChain("openbanking")).isTrue();
    }

    @Test
    void adminCanRevokeCustomerConsentAndBlocksFurtherReads() throws Exception {
        UserSession customer = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletId = createAndFundWallet(adminToken, customer.userId(), "750.00");

        UUID consentId = createConsent(customer.accessToken(), "tpp-admin-revoke");

        MvcResult revokeResult = mockMvc.perform(post("/api/v1/openbanking/consents/{id}/revoke", consentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(jsonMapper.readTree(revokeResult.getResponse().getContentAsString()).get("status").asText())
                .isEqualTo("REVOKED");

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void expiredConsentReturns403() throws Exception {
        UserSession customer = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletId = createAndFundWallet(adminToken, customer.userId(), "500.00");

        UUID consentId = createConsent(customer.accessToken(), "tpp-expired");

        // Case 1: expires_at is in the past while status is still GRANTED
        jdbcTemplate.update(
                "UPDATE openbanking.consents SET expires_at = now() - interval '5 minutes' WHERE id = ?",
                consentId);

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isForbidden());

        // Case 2: explicit EXPIRED status
        jdbcTemplate.update(
                "UPDATE openbanking.consents SET status = 'EXPIRED' WHERE id = ?",
                consentId);

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void crossCustomerMissingAndNonExistentIdentifiersReturn403() throws Exception {
        UserSession customerA = registerAndLoginCustomer();
        UserSession customerB = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletA = createAndFundWallet(adminToken, customerA.userId(), "1200.00");
        long walletB = createAndFundWallet(adminToken, customerB.userId(), "800.00");

        UUID consentA = createConsent(customerA.accessToken(), "tpp-bola-a");
        UUID consentB = createConsent(customerB.accessToken(), "tpp-bola-b");
        UUID nonExistentConsent = UUID.randomUUID();

        // Missing consent header/param -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerA.accessToken()))
                .andExpect(status().isForbidden());

        // Non-existent consentId -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerA.accessToken())
                        .header("X-Consent-Id", nonExistentConsent.toString()))
                .andExpect(status().isForbidden());

        // Non-existent walletId -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", 999999999L)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerA.accessToken())
                        .header("X-Consent-Id", consentA.toString()))
                .andExpect(status().isForbidden());

        // Customer B using Customer A's consent on Customer B's wallet -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletB)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerB.accessToken())
                        .header("X-Consent-Id", consentA.toString()))
                .andExpect(status().isForbidden());

        // Customer A using Customer A's consent on Customer B's wallet -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletB)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerA.accessToken())
                        .header("X-Consent-Id", consentA.toString()))
                .andExpect(status().isForbidden());

        // Customer B using Customer B's consent on Customer A's wallet -> 403
        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerB.accessToken())
                        .header("X-Consent-Id", consentB.toString()))
                .andExpect(status().isForbidden());

        // Customer B revoking Customer A's consent -> 403
        mockMvc.perform(post("/api/v1/openbanking/consents/{id}/revoke", consentA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerB.accessToken()))
                .andExpect(status().isForbidden());

        // Revoking non-existent consent -> 403
        mockMvc.perform(post("/api/v1/openbanking/consents/{id}/revoke", nonExistentConsent)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerA.accessToken()))
                .andExpect(status().isForbidden());
    }

    @Test
    void consentMissingAccountsReadScopeReturns403() throws Exception {
        UserSession customer = registerAndLoginCustomer();
        String adminToken = registerAndLoginAdmin();
        long walletId = createAndFundWallet(adminToken, customer.userId(), "500.00");

        MvcResult createResult = mockMvc.perform(post("/api/v1/openbanking/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tppId":"tpp-wrong-scope","scopes":"payments:write balance:read"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID consentId = UUID.fromString(
                jsonMapper.readTree(createResult.getResponse().getContentAsString()).get("consentId").asText());

        mockMvc.perform(get("/api/v1/openbanking/accounts/{walletId}/summary", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("X-Consent-Id", consentId.toString()))
                .andExpect(status().isForbidden());
    }

    private UUID createConsent(String customerToken, String tppId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/openbanking/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tppId":"%s","scopes":"accounts:read"}
                                """.formatted(tppId)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(jsonMapper.readTree(res.getResponse().getContentAsString()).get("consentId").asText());
    }

    private UserSession registerAndLoginCustomer() throws Exception {
        String email = "ob-cust-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode loginJson = jsonMapper.readTree(loginResult.getResponse().getContentAsString());
        return new UserSession(
                UUID.fromString(loginJson.get("userId").asText()),
                loginJson.get("accessToken").asText());
    }

    private String registerAndLoginAdmin() throws Exception {
        String email = "ob-admin-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";
        MvcResult regResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID userId = UUID.fromString(
                jsonMapper.readTree(regResult.getResponse().getContentAsString()).get("userId").asText());

        jdbcTemplate.update("UPDATE auth.app_users SET role = 'ADMIN' WHERE id = ?", userId);

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private long createAndFundWallet(String adminToken, UUID ownerUserId, String amount) throws Exception {
        MvcResult createWalletRes = mockMvc.perform(post("/api/v1/wallets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerUserId":"%s","currency":"NGN"}
                                """.formatted(ownerUserId)))
                .andExpect(status().isCreated())
                .andReturn();
        long walletId = jsonMapper.readTree(createWalletRes.getResponse().getContentAsString()).get("id").asLong();

        String refId = "ob-fund-" + UUID.randomUUID();
        UUID approvalId = createApprovedWalletFund(
                mockMvc, jsonMapper, jdbcTemplate, adminToken, walletId, amount, "NGN", refId);
        mockMvc.perform(post("/api/v1/wallets/{id}/fund", walletId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":%s,"currency":"NGN","referenceId":"%s","description":"OpenBanking test funding","approvalId":"%s"}
                                """.formatted(amount, refId, approvalId)))
                .andExpect(status().isOk());
        return walletId;
    }

    private record UserSession(UUID userId, String accessToken) {
    }
}
