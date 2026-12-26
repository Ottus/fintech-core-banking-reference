package com.fintech.core.fraud;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.auth.KycTier;
import com.fintech.core.fraud.internal.RedisVelocityLimiter;
import com.fintech.core.shared.CurrencyCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FraudVelocityFailClosedTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private RedisVelocityLimiter redisVelocityLimiter;

    @Test
    void redisOutageFailsClosedWith503ZeroDebitsAndRetryableIdempotency() throws Exception {
        String password = "StrongPassword123!";
        String senderEmail = "fraud-failclosed-" + UUID.randomUUID() + "@fintech.ng";
        String receiverEmail = "fraud-recv-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "fraud-teller-" + UUID.randomUUID() + "@fintech.ng";

        UUID senderId = register(senderEmail, password);
        UUID receiverId = register(receiverEmail, password);
        UUID tellerId = register(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String senderToken = login(senderEmail, password);
        String tellerToken = login(tellerEmail, password);

        long srcWalletId = createWallet(tellerToken, senderId);
        long dstWalletId = createWallet(tellerToken, receiverId);
        fundWallet(tellerToken, srcWalletId, "1000.00");

        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
                {
                  "transferType": "INTERNAL",
                  "sourceWalletId": %d,
                  "destWalletId": %d,
                  "amount": 100.00,
                  "currency": "NGN",
                  "description": "Redis outage fail closed test"
                }
                """.formatted(srcWalletId, dstWalletId);

        try {
            doThrow(new RedisConnectionFailureException("Simulated Redis outage"))
                    .when(stringRedisTemplate)
                    .execute(any(), anyList(), any(), any(), any(), any(), any(), any());

            mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                            .header("Idempotency-Key", idempotencyKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            reset(stringRedisTemplate);
        }

        // Zero committed debits
        BigDecimal balanceAfterOutage = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                srcWalletId);
        assertThat(balanceAfterOutage).isEqualByComparingTo("1000.00");

        Integer transferCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transfer.transfers WHERE actor_id = ?",
                Integer.class,
                senderId);
        assertThat(transferCount).isEqualTo(0);

        String idemStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.idempotency_records WHERE actor_id = ? AND idempotency_key = ?",
                String.class,
                senderId,
                idempotencyKey);
        assertThat(idemStatus).isEqualTo("RETRYABLE");

        // Retrying with the SAME Idempotency-Key after Redis recovers succeeds cleanly
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());

        BigDecimal balanceAfterRetry = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                srcWalletId);
        assertThat(balanceAfterRetry).isEqualByComparingTo("900.00");
    }

    @Test
    void exceedingVelocityCapsBlocksTransferAndCreatesAmlAlert() throws Exception {
        String password = "StrongPassword123!";
        String senderEmail = "fraud-cap-" + UUID.randomUUID() + "@fintech.ng";
        String receiverEmail = "fraud-cap-recv-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "fraud-cap-teller-" + UUID.randomUUID() + "@fintech.ng";

        UUID senderId = register(senderEmail, password);
        UUID receiverId = register(receiverEmail, password);
        UUID tellerId = register(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String senderToken = login(senderEmail, password);
        String tellerToken = login(tellerEmail, password);

        long srcWalletId = createWallet(tellerToken, senderId);
        long dstWalletId = createWallet(tellerToken, receiverId);
        fundWallet(tellerToken, srcWalletId, "500000.00");

        // Single transaction limit for TIER_1 is 50000.00 NGN -> 60000.00 must be blocked
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "INTERNAL",
                                  "sourceWalletId": %d,
                                  "destWalletId": %d,
                                  "amount": 60000.00,
                                  "currency": "NGN",
                                  "description": "Exceeds single tx cap"
                                }
                                """.formatted(srcWalletId, dstWalletId)))
                .andExpect(status().is(422));

        // Daily cap for TIER_1 is 300000.00 NGN: 6 x 45000.00 = 270000.00 succeed, 7th (315000.00) blocked
        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "transferType": "INTERNAL",
                                      "sourceWalletId": %d,
                                      "destWalletId": %d,
                                      "amount": 45000.00,
                                      "currency": "NGN",
                                      "description": "Within daily cap %d"
                                    }
                                    """.formatted(srcWalletId, dstWalletId, i)))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "INTERNAL",
                                  "sourceWalletId": %d,
                                  "destWalletId": %d,
                                  "amount": 45000.00,
                                  "currency": "NGN",
                                  "description": "Exceeds daily cap"
                                }
                                """.formatted(srcWalletId, dstWalletId)))
                .andExpect(status().is(422));

        BigDecimal remainingBalance = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                srcWalletId);
        assertThat(remainingBalance).isEqualByComparingTo("230000.00");

        Integer alertCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fraud.aml_alerts WHERE actor_id = ?",
                Integer.class,
                senderId);
        assertThat(alertCount).isGreaterThanOrEqualTo(2);
    }

    @Test
    void failedInsufficientFundsReleasesRedisVelocityReservation() throws Exception {
        String password = "StrongPassword123!";
        String senderEmail = "fraud-rel-" + UUID.randomUUID() + "@fintech.ng";
        String receiverEmail = "fraud-rel-recv-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "fraud-rel-teller-" + UUID.randomUUID() + "@fintech.ng";

        UUID senderId = register(senderEmail, password);
        UUID receiverId = register(receiverEmail, password);
        UUID tellerId = register(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String senderToken = login(senderEmail, password);
        String tellerToken = login(tellerEmail, password);

        long srcWalletId = createWallet(tellerToken, senderId);
        long dstWalletId = createWallet(tellerToken, receiverId);
        fundWallet(tellerToken, srcWalletId, "1000.00");

        // Attempt 45000.00 (passes single-tx cap of 50000 and reserves Redis velocity) -> fails 422 in Postgres
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "INTERNAL",
                                  "sourceWalletId": %d,
                                  "destWalletId": %d,
                                  "amount": 45000.00,
                                  "currency": "NGN"
                                }
                                """.formatted(srcWalletId, dstWalletId)))
                .andExpect(status().is(422));

        // Compensating Lua release must clear the aborted daily amount reservation
        // while keeping the hourly attempt count burned (prevents unlimited 422 balance-probing).
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + senderToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "INTERNAL",
                                  "sourceWalletId": %d,
                                  "destWalletId": %d,
                                  "amount": 500.00,
                                  "currency": "NGN"
                                }
                                """.formatted(srcWalletId, dstWalletId)))
                .andExpect(status().isCreated());

        Instant now = Instant.now();
        long epochHour = now.getEpochSecond() / 3600L;
        long epochDay = now.getEpochSecond() / 86400L;
        String dailyMinorUnits = stringRedisTemplate.opsForValue()
                .get(RedisVelocityLimiter.dailyBucketKey(senderId, CurrencyCode.NGN, epochDay));
        String hourlyCount = stringRedisTemplate.opsForValue()
                .get(RedisVelocityLimiter.hourlyBucketKey(senderId, CurrencyCode.NGN, epochHour));
        assertThat(dailyMinorUnits).isEqualTo("50000");
        assertThat(hourlyCount).isEqualTo("2");
    }

    @Test
    void releaseReservationIsIdempotentAndIsolatedToOriginalUtcBucket() {
        UUID actorId = UUID.randomUUID();
        Instant yesterday = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 86400L - 1L) * 86400L + 100L);
        Instant today = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 86400L) * 86400L + 100L);

        VelocityReservation yesterdayRes = redisVelocityLimiter.reserveTransferAt(
                actorId, KycTier.TIER_1, new BigDecimal("400.00"), CurrencyCode.NGN, yesterday);
        VelocityReservation todayRes1 = redisVelocityLimiter.reserveTransferAt(
                actorId, KycTier.TIER_1, new BigDecimal("1000.00"), CurrencyCode.NGN, today);
        redisVelocityLimiter.reserveTransferAt(
                actorId, KycTier.TIER_1, new BigDecimal("500.00"), CurrencyCode.NGN, today);

        // Simulate yesterday's key having expired before a stalled worker executes release.
        stringRedisTemplate.delete(yesterdayRes.dailyBucketKey());
        redisVelocityLimiter.releaseReservation(yesterdayRes);

        // Today's bucket MUST remain completely untouched (1500.00 NGN = 150000 kobo).
        String todayKey = RedisVelocityLimiter.dailyBucketKey(
                actorId, CurrencyCode.NGN, today.getEpochSecond() / 86400L);
        assertThat(stringRedisTemplate.opsForValue().get(todayKey)).isEqualTo("150000");

        // Double-releasing todayRes1 must subtract 1000.00 NGN ONLY once (leaving 500.00 NGN = 50000 kobo).
        redisVelocityLimiter.releaseReservation(todayRes1);
        redisVelocityLimiter.releaseReservation(todayRes1);
        assertThat(stringRedisTemplate.opsForValue().get(todayKey)).isEqualTo("50000");

        // Hourly count for today must remain 2 (neither release refunds attempt count).
        String todayHourKey = RedisVelocityLimiter.hourlyBucketKey(
                actorId, CurrencyCode.NGN, today.getEpochSecond() / 3600L);
        assertThat(stringRedisTemplate.opsForValue().get(todayHourKey)).isEqualTo("2");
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
