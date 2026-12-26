package com.fintech.core.transfer;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.ledger.LedgerPublicApi;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TransferConcurrencyMatrixTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WalletPublicApi walletPublicApi;

    @Autowired
    private LedgerPublicApi ledgerPublicApi;

    @Test
    void hundredConcurrentWithdrawalsAgainst500ProduceExact50SuccessAnd50InsufficientFunds() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-conc-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-conc-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-conc-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custAToken = login(custAEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "500.00");

        int threads = 100;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> tasks = new ArrayList<>(threads);

        for (int i = 0; i < threads; i++) {
            String key = UUID.randomUUID().toString();
            tasks.add(() -> {
                ready.countDown();
                start.await();
                MvcResult res = mockMvc.perform(post("/api/v1/transfers")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                                .header("Idempotency-Key", key)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {
                                          "transferType":"INTERNAL",
                                          "sourceWalletId":%d,
                                          "destWalletId":%d,
                                          "amount":10.00,
                                          "currency":"NGN",
                                          "description":"Concurrent withdrawal"
                                        }
                                        """.formatted(walletAId, walletBId)))
                        .andReturn();
                return res.getResponse().getStatus();
            });
        }

        List<Integer> statuses = new ArrayList<>(threads);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>(threads);
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        long createdCount = statuses.stream().filter(s -> s == 201).count();
        long unprocessableCount = statuses.stream().filter(s -> s == 422).count();
        long serverErrors = statuses.stream().filter(s -> s >= 500).count();

        assertThat(createdCount).isEqualTo(50L);
        assertThat(unprocessableCount).isEqualTo(50L);
        assertThat(serverErrors).isZero();

        var walletA = walletPublicApi.findById(walletAId).orElseThrow();
        var walletB = walletPublicApi.findById(walletBId).orElseThrow();
        assertThat(walletA.balance()).isEqualByComparingTo("0.00");
        assertThat(walletB.balance()).isEqualByComparingTo("500.00");
        assertThat(ledgerPublicApi.getLedgerBalance(walletA.ledgerAccountId())).isEqualByComparingTo("0.00");
        assertThat(ledgerPublicApi.getLedgerBalance(walletB.ledgerAccountId())).isEqualByComparingTo("500.00");
    }

    @Test
    void simultaneousOppositeCrossTransfersHaveZeroDeadlocksAndConserveTotalBalance() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-cross-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-cross-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-cross-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custAToken = login(custAEmail, password);
        String custBToken = login(custBEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "1000.00");
        fundWallet(tellerToken, walletBId, "1000.00");

        int perDirection = 50;
        int totalThreads = perDirection * 2;
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> tasks = new ArrayList<>(totalThreads);

        for (int i = 0; i < perDirection; i++) {
            String keyAB = UUID.randomUUID().toString();
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/transfers")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                                .header("Idempotency-Key", keyAB)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {
                                          "transferType":"INTERNAL",
                                          "sourceWalletId":%d,
                                          "destWalletId":%d,
                                          "amount":5.00,
                                          "currency":"NGN"
                                        }
                                        """.formatted(walletAId, walletBId)))
                        .andReturn().getResponse().getStatus();
            });

            String keyBA = UUID.randomUUID().toString();
            tasks.add(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/transfers")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + custBToken)
                                .header("Idempotency-Key", keyBA)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {
                                          "transferType":"INTERNAL",
                                          "sourceWalletId":%d,
                                          "destWalletId":%d,
                                          "amount":5.00,
                                          "currency":"NGN"
                                        }
                                        """.formatted(walletBId, walletAId)))
                        .andReturn().getResponse().getStatus();
            });
        }

        List<Integer> statuses = new ArrayList<>(totalThreads);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>(totalThreads);
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        assertThat(statuses).hasSize(totalThreads);
        assertThat(statuses).allMatch(s -> s == 201);

        var walletA = walletPublicApi.findById(walletAId).orElseThrow();
        var walletB = walletPublicApi.findById(walletBId).orElseThrow();
        BigDecimal total = walletA.balance().add(walletB.balance());
        assertThat(total).isEqualByComparingTo("2000.00");
        assertThat(walletA.balance()).isEqualByComparingTo("1000.00");
        assertThat(walletB.balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    void frozenWalletRaceNeverCompletesDebitAfterFreeze() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-frz-" + UUID.randomUUID() + "@fintech.ng";
        String complianceEmail = "comp-frz-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-frz-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-frz-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID complianceId = register(complianceEmail, password);
        UUID custAId = register(custAEmail, password);
        UUID custBId = register(custBEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'COMPLIANCE_OFFICER' WHERE id = ?", complianceId);

        String tellerToken = login(tellerEmail, password);
        String complianceToken = login(complianceEmail, password);
        String custAToken = login(custAEmail, password);

        long walletAId = createWallet(tellerToken, custAId);
        long walletBId = createWallet(tellerToken, custBId);
        fundWallet(tellerToken, walletAId, "500.00");

        int transferThreads = 20;
        int totalThreads = transferThreads + 1;
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> transferFutures = new ArrayList<>(transferThreads);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> freezeFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/wallets/" + walletAId + "/freeze")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + complianceToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"reason":"Concurrent freeze test"}
                                        """))
                        .andReturn().getResponse().getStatus();
            });

            for (int i = 0; i < transferThreads; i++) {
                String key = UUID.randomUUID().toString();
                transferFutures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mockMvc.perform(post("/api/v1/transfers")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                                    .header("Idempotency-Key", key)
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
                            .andReturn().getResponse().getStatus();
                }));
            }

            ready.await();
            start.countDown();

            assertThat(freezeFuture.get()).isEqualTo(200);
            List<Integer> transferStatuses = new ArrayList<>(transferThreads);
            for (Future<Integer> f : transferFutures) {
                transferStatuses.add(f.get());
            }

            assertThat(transferStatuses).noneMatch(s -> s >= 500);
            long succeeded = transferStatuses.stream().filter(s -> s == 201).count();
            long rejected = transferStatuses.stream().filter(s -> s == 409 || s == 422 || s == 403).count();
            assertThat(succeeded + rejected).isEqualTo(transferThreads);

            var walletA = walletPublicApi.findById(walletAId).orElseThrow();
            var walletB = walletPublicApi.findById(walletBId).orElseThrow();
            BigDecimal expectedTransferred = BigDecimal.valueOf(succeeded * 10L);
            assertThat(walletB.balance()).isEqualByComparingTo(expectedTransferred);
            assertThat(walletA.balance()).isEqualByComparingTo(new BigDecimal("500.00").subtract(expectedTransferred));
        }

        // Subsequent transfer after freeze is guaranteed rejected without debiting
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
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
                .andExpect(status().isConflict());
    }

    @Test
    void enforcesAntiEnumerationBolaOnTransferPostAndGet() throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-bola-" + UUID.randomUUID() + "@fintech.ng";
        String custAEmail = "cust-a-bola-" + UUID.randomUUID() + "@fintech.ng";
        String custBEmail = "cust-b-bola-" + UUID.randomUUID() + "@fintech.ng";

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

        // Customer A initiates valid transfer
        MvcResult created = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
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
                .andExpect(status().isCreated())
                .andReturn();
        String transferId = jsonMapper.readTree(created.getResponse().getContentAsString())
                .get("transferId").asText();

        // Owner gets 200
        mockMvc.perform(get("/api/v1/transfers/" + transferId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken))
                .andExpect(status().isOk());

        // Cross-owner GET returns 403
        mockMvc.perform(get("/api/v1/transfers/" + transferId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custBToken))
                .andExpect(status().isForbidden());

        // Non-existent transfer ID GET returns 403
        mockMvc.perform(get("/api/v1/transfers/" + UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custBToken))
                .andExpect(status().isForbidden());

        // POST with foreign sourceWalletId returns 403 without creating an idempotency record
        String foreignProbeKey = UUID.randomUUID().toString();
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custBToken)
                        .header("Idempotency-Key", foreignProbeKey)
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
                .andExpect(status().isForbidden());

        Integer probeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                Integer.class, custBId, foreignProbeKey);
        assertThat(probeCount).isZero();

        // POST with non-existent sourceWalletId returns 403
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType":"INTERNAL",
                                  "sourceWalletId":999999999,
                                  "destWalletId":%d,
                                  "amount":10.00,
                                  "currency":"NGN"
                                }
                                """.formatted(walletBId)))
                .andExpect(status().isForbidden());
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
