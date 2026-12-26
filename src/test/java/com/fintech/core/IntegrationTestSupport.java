package com.fintech.core;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestSupport.ContainersConfig.class)
public abstract class IntegrationTestSupport {

    /**
     * Creates and approves a single-use WALLET_FUND maker-checker request using a distinct ADMIN checker.
     */
    protected UUID createApprovedWalletFund(
            MockMvc mockMvc,
            JsonMapper jsonMapper,
            JdbcTemplate jdbcTemplate,
            String makerToken,
            long walletId,
            String amount,
            String currency,
            String referenceId) throws Exception {
        String checkerEmail = "mc-checker-" + UUID.randomUUID() + "@fintech.ng";
        String checkerPassword = "StrongPassword123!";
        MvcResult regRes = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(checkerEmail, checkerPassword)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID checkerId = UUID.fromString(
                jsonMapper.readTree(regRes.getResponse().getContentAsString()).get("userId").asText());
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'ADMIN' WHERE id = ?", checkerId);

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(checkerEmail, checkerPassword)))
                .andExpect(status().isOk())
                .andReturn();
        String checkerToken = jsonMapper.readTree(loginRes.getResponse().getContentAsString())
                .get("accessToken").asText();

        String innerPayload = "{\\\"amount\\\":" + amount
                + ",\\\"currency\\\":\\\"" + currency
                + "\\\",\\\"referenceId\\\":\\\"" + referenceId + "\\\"}";
        MvcResult createRes = mockMvc.perform(post("/api/v1/approvals")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + makerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "actionType": "WALLET_FUND",
                                  "targetId": "%d",
                                  "payloadJson": "%s",
                                  "ttlSeconds": 600
                                }
                                """.formatted(walletId, innerPayload)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID approvalId = UUID.fromString(
                jsonMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + checkerToken))
                .andExpect(status().isOk());
        return approvalId;
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class ContainersConfig {

        public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
                .withDatabaseName("fintech_core")
                .withUsername("flyway_migrator")
                .withPassword("test_migrator_secret_123");

        public static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
                .withExposedPorts(6379)
                .withCommand("redis-server", "--maxmemory-policy", "noeviction", "--appendonly", "yes");

        public static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

        static {
            POSTGRES.start();
            REDIS.start();
            RABBITMQ.start();
        }

        @Bean(destroyMethod = "")
        @ServiceConnection
        public PostgreSQLContainer postgresContainer() {
            return POSTGRES;
        }

        @Bean(destroyMethod = "")
        @ServiceConnection(name = "redis")
        public GenericContainer<?> redisContainer() {
            return REDIS;
        }

        @Bean(destroyMethod = "")
        @ServiceConnection
        public RabbitMQContainer rabbitMqContainer() {
            return RABBITMQ;
        }
    }
}
