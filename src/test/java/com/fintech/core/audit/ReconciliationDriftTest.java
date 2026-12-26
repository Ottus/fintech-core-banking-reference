package com.fintech.core.audit;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.ledger.AccountClass;
import com.fintech.core.ledger.LedgerPublicApi;
import com.fintech.core.ledger.internal.ReconciliationJob;
import com.fintech.core.ledger.internal.ReconciliationRunEntity;
import com.fintech.core.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReconciliationDriftTest extends IntegrationTestSupport {

    @Autowired
    private ReconciliationJob reconciliationJob;

    @Autowired
    private LedgerPublicApi ledgerPublicApi;

    @Autowired
    private AuditPublicApi auditPublicApi;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void detectsWalletVsLedgerAndNipSettlementDriftAndIsIdempotent() throws Exception {
        // Isolated historical windows so other tests' rows never interfere with NIP window queries
        Instant cleanStart = Instant.parse("2024-01-10T00:00:00Z");
        Instant cleanEnd = Instant.parse("2024-01-10T00:15:00Z");

        // 1. Clean baseline run + idempotency check
        ReconciliationRunEntity cleanRun1 = reconciliationJob.reconcile(cleanStart, cleanEnd);
        ReconciliationRunEntity cleanRun2 = reconciliationJob.reconcile(cleanStart, cleanEnd);
        assertThat(cleanRun2.getId()).isEqualTo(cleanRun1.getId());

        Integer cleanCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger.reconciliation_runs WHERE run_window_start = ? AND run_window_end = ?",
                Integer.class,
                OffsetDateTime.ofInstant(cleanStart, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(cleanEnd, ZoneOffset.UTC));
        assertThat(cleanCount).isEqualTo(1);

        // 2. Inject wallet-vs-ledger drift AND NIP settlement drifts
        UUID ownerUserId = UUID.randomUUID();
        UUID ledgerAccountId = ledgerPublicApi.createLedgerAccount(
                "RECON_WALLET_" + UUID.randomUUID(),
                AccountClass.LIABILITY,
                CurrencyCode.NGN,
                false);

        Long walletId = jdbcTemplate.queryForObject(
                """
                INSERT INTO wallet.wallets
                    (public_id, owner_user_id, ledger_account_id, currency, balance, status, kyc_tier, created_at, version)
                VALUES (?, ?, ?, 'NGN', 500.00, 'ACTIVE', 'TIER_1', now(), 0)
                RETURNING id
                """,
                Long.class,
                UUID.randomUUID(),
                ownerUserId,
                ledgerAccountId);
        assertThat(walletId).isNotNull();

        Instant driftStart = Instant.parse("2024-02-15T10:00:00Z");
        Instant driftEnd = Instant.parse("2024-02-15T10:15:00Z");
        OffsetDateTime insideWindow = OffsetDateTime.ofInstant(Instant.parse("2024-02-15T10:05:00Z"), ZoneOffset.UTC);

        // NIP Drift A: Completed NIP transfer in transfer.transfers with NO external payment.nip_transactions row
        UUID missingExternalTransferId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO transfer.transfers
                    (id, idempotency_key, actor_id, transfer_type, source_wallet_id, dest_wallet_id,
                     dest_bank_code, dest_account_number, amount, fee, currency, status, fencing_token,
                     created_at, updated_at, version)
                VALUES (?, ?, ?, 'NIP_OUTBOUND', ?, NULL, '058', '0123456789', 1500.00, 0.00, 'NGN', 'COMPLETED', 0,
                        ?, ?, 0)
                """,
                missingExternalTransferId,
                "recon-missing-ext-" + UUID.randomUUID(),
                ownerUserId,
                walletId,
                insideWindow,
                insideWindow);

        // NIP Drift B: Amount mismatch between transfer.transfers (2000.00) and payment.nip_transactions (1900.00)
        UUID amountMismatchTransferId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO transfer.transfers
                    (id, idempotency_key, actor_id, transfer_type, source_wallet_id, dest_wallet_id,
                     dest_bank_code, dest_account_number, amount, fee, currency, status, fencing_token,
                     created_at, updated_at, version)
                VALUES (?, ?, ?, 'NIP_OUTBOUND', ?, NULL, '058', '0123456789', 2000.00, 0.00, 'NGN', 'COMPLETED', 0,
                        ?, ?, 0)
                """,
                amountMismatchTransferId,
                "recon-amt-mismatch-" + UUID.randomUUID(),
                ownerUserId,
                walletId,
                insideWindow,
                insideWindow);
        jdbcTemplate.update(
                """
                INSERT INTO payment.nip_transactions
                    (id, transfer_id, nip_session_id, name_enquiry_ref, dest_bank_code, dest_account_number,
                     amount, currency, status, attempt_count, created_at, updated_at)
                VALUES (?, ?, ?, ?, '058', '0123456789', 1900.00, 'NGN', 'SUCCESS', 1, ?, ?)
                """,
                UUID.randomUUID(),
                amountMismatchTransferId,
                "NIP-SESS-" + UUID.randomUUID(),
                "NE-REF-" + UUID.randomUUID(),
                insideWindow,
                insideWindow);

        // NIP Drift C: Settled external record in payment.nip_transactions with no matching COMPLETED internal transfer
        UUID unmatchedExternalTransferId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO payment.nip_transactions
                    (id, transfer_id, nip_session_id, name_enquiry_ref, dest_bank_code, dest_account_number,
                     amount, currency, status, attempt_count, created_at, updated_at)
                VALUES (?, ?, ?, ?, '058', '0123456789', 750.00, 'NGN', 'SUCCESS', 1, ?, ?)
                """,
                UUID.randomUUID(),
                unmatchedExternalTransferId,
                "NIP-SESS-" + UUID.randomUUID(),
                "NE-REF-" + UUID.randomUUID(),
                insideWindow,
                insideWindow);

        try {
            ReconciliationRunEntity driftRun = reconciliationJob.reconcile(driftStart, driftEnd);
            assertThat(driftRun.getStatus()).isEqualTo("DRIFT_DETECTED");
            assertThat(driftRun.getDriftCount()).isGreaterThanOrEqualTo(4);
            assertThat(driftRun.getDetails())
                    .contains("WALLET_VS_LEDGER_MISMATCH")
                    .contains("MISSING_EXTERNAL_SETTLEMENT")
                    .contains("NIP_SETTLEMENT_MISMATCH")
                    .contains("UNMATCHED_EXTERNAL_SETTLEMENT")
                    .contains(missingExternalTransferId.toString())
                    .contains(amountMismatchTransferId.toString())
                    .contains(unmatchedExternalTransferId.toString());

            // Audit hash chain on RECON shard must record the drift and remain valid
            assertThat(auditPublicApi.verifyChain("RECON")).isTrue();
            Integer reconAuditCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM audit.audit_logs WHERE shard_key = 'RECON' AND action = 'RECONCILIATION_DRIFT_DETECTED'",
                    Integer.class);
            assertThat(reconAuditCount).isGreaterThanOrEqualTo(1);

            // Re-running the same window is idempotent
            ReconciliationRunEntity rerun = reconciliationJob.reconcile(driftStart, driftEnd);
            assertThat(rerun.getId()).isEqualTo(driftRun.getId());
            assertThat(rerun.getDriftCount()).isEqualTo(driftRun.getDriftCount());

            Integer runRows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM ledger.reconciliation_runs WHERE run_window_start = ? AND run_window_end = ?",
                    Integer.class,
                    OffsetDateTime.ofInstant(driftStart, ZoneOffset.UTC),
                    OffsetDateTime.ofInstant(driftEnd, ZoneOffset.UTC));
            assertThat(runRows).isEqualTo(1);

            // Endpoint RBAC + idempotent HTTP trigger
            String customerToken = registerAndLogin("recon-cust-" + UUID.randomUUID() + "@fintech.ng", "StrongPassword123!", null);
            mockMvc.perform(post("/api/v1/admin/reconciliation/run")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"windowStart":"%s","windowEnd":"%s"}
                                    """.formatted(driftStart, driftEnd)))
                    .andExpect(status().isForbidden());

            String adminToken = registerAndLogin("recon-admin-" + UUID.randomUUID() + "@fintech.ng", "StrongPassword123!", "ADMIN");
            MvcResult apiResult = mockMvc.perform(post("/api/v1/admin/reconciliation/run")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"windowStart":"%s","windowEnd":"%s"}
                                    """.formatted(driftStart, driftEnd)))
                    .andExpect(status().isOk())
                    .andReturn();

            UUID apiRunId = UUID.fromString(
                    jsonMapper.readTree(apiResult.getResponse().getContentAsString()).get("id").asString());
            assertThat(apiRunId).isEqualTo(driftRun.getId());
        } finally {
            // Restore injected wallet balance to match ledger_account (0.00) so shared DB stays clean
            jdbcTemplate.update(
                    "UPDATE wallet.wallets SET balance = ? WHERE id = ?",
                    BigDecimal.ZERO.setScale(2),
                    walletId);
        }
    }

    private String registerAndLogin(String email, String password, String promoteRole) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());

        if (promoteRole != null) {
            jdbcTemplate.update(
                    "UPDATE auth.app_users SET role = ? WHERE email = ?",
                    promoteRole,
                    email);
        }

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();

        return jsonMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("accessToken").asString();
    }
}
