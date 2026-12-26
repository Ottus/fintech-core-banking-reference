package com.fintech.core.transfer;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.fraud.KillSwitchService;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.Money;
import com.fintech.core.transfer.internal.IdempotencyService;
import com.fintech.core.transfer.internal.RequestHasher;
import com.fintech.core.transfer.internal.TransferDtos.CreateTransferRequest;
import com.fintech.core.transfer.internal.TransferType;
import com.fintech.core.wallet.WalletPublicApi;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IdempotencyStormTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WalletPublicApi walletPublicApi;

    @Autowired
    private KillSwitchService killSwitchService;

    @Autowired
    private IdempotencyService idempotencyService;

    @Test
    void twentyParallelIdenticalRequestsCreateExactlyOneTransferAndTwoLedgerEntries() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-storm-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-storm-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-storm-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custAToken = login(custAEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "500.00");

        String sharedKey = UUID.randomUUID().toString();
        String payload = """
                {
                  "transferType":"INTERNAL",
                  "sourceWalletId":%d,
                  "destWalletId":%d,
                  "amount":50.00,
                  "currency":"NGN",
                  "description":"Idempotency storm"
                }
                """.formatted(walletAId, walletBId);

        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<MvcResult>> tasks = new ArrayList<>(threads);
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/transfers")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                                .header("Idempotency-Key", sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn();
            });
        }

        List<Integer> statuses = new ArrayList<>(threads);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<MvcResult>> futures = new ArrayList<>(threads);
            for (Callable<MvcResult> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<MvcResult> f : futures) {
                MvcResult res = f.get();
                statuses.add(res.getResponse().getStatus());
                assertThat(res.getResponse().getContentAsString()).doesNotContain("23505");
            }
        }

        assertThat(statuses).allMatch(s -> s == 201 || s == 409);
        assertThat(statuses).contains(201);

        Integer transferCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transfer.transfers WHERE actor_id = ? AND idempotency_key = ?",
                Integer.class, custAId, sharedKey);
        assertThat(transferCount).isEqualTo(1);

        UUID transferId = jdbcTemplate.queryForObject(
                "SELECT id FROM transfer.transfers WHERE actor_id = ? AND idempotency_key = ?",
                UUID.class, custAId, sharedKey);

        Integer entryCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM ledger.ledger_entries e
                  JOIN ledger.journals j ON j.id = e.journal_id
                 WHERE j.reference_id = ?
                """, Integer.class, transferId.toString());
        assertThat(entryCount).isEqualTo(2);

        assertThat(walletPublicApi.findById(walletAId).orElseThrow().balance()).isEqualByComparingTo("450.00");
        assertThat(walletPublicApi.findById(walletBId).orElseThrow().balance()).isEqualByComparingTo("50.00");

        // Post-completion replay returns cached 201 with identical transferId
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transferId").value(transferId.toString()));

        // Payload swap on same key returns 409 Conflict
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":75.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isConflict());
    }

    @Test
    void scopedIdempotencyAllowsDifferentActorsToReuseSameKeyIndependently() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-scope-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-scope-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-scope-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custAToken = login(custAEmail, password);
        String custBToken = login(custBEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "100.00");
        fundWallet(tellerToken, walletBId, "100.00");

        String sharedKey = UUID.randomUUID().toString();

        MvcResult resA = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":10.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isCreated())
                .andReturn();

        MvcResult resB = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custBToken)
                        .header("Idempotency-Key", sharedKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":20.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletBId, walletAId)))
                .andExpect(status().isCreated())
                .andReturn();

        String transferA = jsonMapper.readTree(resA.getResponse().getContentAsString()).get("transferId").asText();
        String transferB = jsonMapper.readTree(resB.getResponse().getContentAsString()).get("transferId").asText();
        assertThat(transferA).isNotEqualTo(transferB);
    }

    @Test
    void terminalFailureRecordsFailedRetryable503RecoversAndExpiredPendingLeaseRecovers() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-rec-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-rec-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-rec-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custAToken = login(custAEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "100.00");

        // 1. Terminal 422 records FAILED and replays 422 even if wallet is funded later
        String terminalKey = UUID.randomUUID().toString();
        String terminalPayload = """
                {
                  "transferType":"INTERNAL",
                  "sourceWalletId":%d,
                  "destWalletId":%d,
                  "amount":500.00,
                  "currency":"NGN"
                }
                """.formatted(walletAId, walletBId);

        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", terminalKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(terminalPayload))
                .andExpect(status().is(422));

        String terminalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, terminalKey);
        assertThat(terminalStatus).isEqualTo("FAILED");

        fundWallet(tellerToken, walletAId, "1000.00");
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", terminalKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(terminalPayload))
                .andExpect(status().is(422));

        // 2. 503 pre-commit failure sets RETRYABLE allowing safe retry
        String retryableKey = UUID.randomUUID().toString();
        String nipPayload = """
                {
                  "transferType":"NIP_OUTBOUND",
                  "sourceWalletId":%d,
                  "destBankCode":"058",
                  "destAccountNumber":"0123456789",
                  "nameEnquiryRef":"NEQ-058-0123456789",
                  "amount":50.00,
                  "currency":"NGN"
                }
                """.formatted(walletAId);

        try {
            killSwitchService.setNipOutboundHalted(true);
            mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                            .header("Idempotency-Key", retryableKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(nipPayload))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            killSwitchService.setNipOutboundHalted(false);
        }

        String retryStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, retryableKey);
        assertThat(retryStatus).isEqualTo("RETRYABLE");

        // 2b. Swapping payload on a RETRYABLE Idempotency-Key must be rejected with 409 Conflict
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", retryableKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"NIP_OUTBOUND",
                                  "sourceWalletId":%d,
                                  "destBankCode":"058",
                                  "destAccountNumber":"0123456789",
                                  "nameEnquiryRef":"NEQ-058-0123456789",
                                  "amount":99.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId)))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", retryableKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nipPayload))
                .andExpect(status().isAccepted());

        String afterRetryStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, retryableKey);
        assertThat(afterRetryStatus).isEqualTo("COMPLETED");

        // 3. Expired PENDING lease with matching payload hash recovers; stale fencing token cannot overwrite it
        String expiredKey = UUID.randomUUID().toString();
        String expiredPayloadHash = RequestHasher.hash(
                custAId,
                new CreateTransferRequest(
                        TransferType.INTERNAL,
                        walletAId,
                        walletBId,
                        null,
                        null,
                        null,
                        new BigDecimal("25.00"),
                        CurrencyCode.NGN,
                        null),
                Money.ofPositive("25.00", CurrencyCode.NGN));
        UUID staleToken = UUID.randomUUID();
        UUID activeToken = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO transfer.idempotency_records (
                    id, actor_id, idempotency_key, request_hash, status, claim_token, pending_expires_at, expires_at, created_at
                ) VALUES (
                    ?, ?, ?, ?, 'PENDING', ?, now() + interval '2 minutes', now() + interval '1 day', now() - interval '3 minutes'
                )
                """, UUID.randomUUID(), custAId, expiredKey, expiredPayloadHash, activeToken);

        // Stale paused worker attempting to release/fail/complete with old claim_token must have zero effect
        idempotencyService.releaseRetryableClaim(custAId, expiredKey, staleToken);
        idempotencyService.markFailedTerminal(custAId, expiredKey, staleToken, 422, "{}");
        String statusAfterStale = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, expiredKey);
        assertThat(statusAfterStale).isEqualTo("PENDING");

        jdbcTemplate.update("""
                UPDATE transfer.idempotency_records
                   SET pending_expires_at = now() - interval '2 minutes'
                 WHERE actor_id = ? AND idempotency_key = ?
                """, custAId, expiredKey);

        // Payload swap on expired PENDING lease must return 409 Conflict
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", expiredKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":99.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", expiredKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":25.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isCreated());

        String recoveredStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, expiredKey);
        assertThat(recoveredStatus).isEqualTo("COMPLETED");

        // 4. Expired PENDING lease when transfer row already committed heals to COMPLETED without double-debit
        String crashKey = UUID.randomUUID().toString();
        MvcResult committedRes = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", crashKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":15.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isCreated())
                .andReturn();
        String committedTransferId = jsonMapper.readTree(committedRes.getResponse().getContentAsString())
                .get("transferId").asText();
        var balanceBeforeRetry = walletPublicApi.findById(walletAId).orElseThrow().balance();

        jdbcTemplate.update("""
                UPDATE transfer.idempotency_records
                   SET status = 'PENDING',
                       http_status = NULL,
                       response_snapshot = NULL,
                       pending_expires_at = now() - interval '2 minutes'
                 WHERE actor_id = ? AND idempotency_key = ?
                """, custAId, crashKey);

        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", crashKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":15.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transferId").value(committedTransferId));

        assertThat(walletPublicApi.findById(walletAId).orElseThrow().balance())
                .isEqualByComparingTo(balanceBeforeRetry);
        String healedStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class, custAId, crashKey);
        assertThat(healedStatus).isEqualTo("COMPLETED");

        // 5. Monetary integer-digit bound (>= 10^15) returns 400 Bad Request instead of 500
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":%d,
                                  "destWalletId":%d,
                                  "amount":1000000000000000.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletAId, walletBId)))
                .andExpect(status().isBadRequest());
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
