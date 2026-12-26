package com.fintech.core.auth;

import com.fintech.core.FintechCoreApplication;
import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthModuleIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private AuthPublicApi authPublicApi;

    @LocalServerPort
    private int appPort;

    @LocalManagementPort
    private int managementPort;

    @Test
    void registerRejectsRoleInjectionAndUnknownFields() throws Exception {
        String email1 = "role-inject-" + UUID.randomUUID() + "@fintech.ng";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","role":"ADMIN"}
                                """.formatted(email1)))
                .andExpect(status().isBadRequest());

        String email2 = "unknown-field-" + UUID.randomUUID() + "@fintech.ng";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","unexpectedField":"boom"}
                                """.formatted(email2)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownEmailLoginReturnsIdentical401AsWrongPassword() throws Exception {
        String existingEmail = "known-" + UUID.randomUUID() + "@fintech.ng";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!"}
                                """.formatted(existingEmail)))
                .andExpect(status().isCreated());

        String fixedCorrelationId = UUID.randomUUID().toString();
        MvcResult wrongPassword = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Correlation-ID", fixedCorrelationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"WrongPassword123!"}
                                """.formatted(existingEmail)))
                .andExpect(status().isUnauthorized())
                .andReturn();

        MvcResult unknownEmail = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Correlation-ID", fixedCorrelationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"unknown-%s@fintech.ng","password":"WrongPassword123!"}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertThat(unknownEmail.getResponse().getStatus()).isEqualTo(wrongPassword.getResponse().getStatus());
        assertThat(unknownEmail.getResponse().getContentAsString())
                .isEqualTo(wrongPassword.getResponse().getContentAsString());
    }

    @Test
    void concurrentOtpVerificationAllowsAtMostOneSuccessAndTracksAttempts() throws Exception {
        String email = "otp-race-" + UUID.randomUUID() + "@fintech.ng";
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

        String accessToken = jsonMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("accessToken").asText();

        MvcResult otpResult = mockMvc.perform(post("/api/v1/auth/step-up/otp")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"purpose":"HIGH_VALUE_TRANSFER"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode otpJson = jsonMapper.readTree(otpResult.getResponse().getContentAsString());
        String otpId = otpJson.get("otpId").asText();
        String code = otpJson.get("devCode").asText();
        assertThat(code).matches("^\\d{6}$");

        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                start.await();
                MvcResult res = mockMvc.perform(post("/api/v1/auth/step-up/otp/verify")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"otpId":"%s","code":"%s"}
                                        """.formatted(otpId, code)))
                        .andReturn();
                return res.getResponse().getStatus();
            });
        }

        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        long successCount = statuses.stream().filter(s -> s == 200).count();
        long conflictCount = statuses.stream().filter(s -> s == 409).count();
        assertThat(successCount).isEqualTo(1L);
        assertThat(conflictCount).isEqualTo(threads - 1L);
    }

    @Test
    void stepUpOtpRejectsSwappedBoundPayload() throws Exception {
        String email = "otp-bound-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());
        String accessToken = jsonMapper.readTree(mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("accessToken").asText();

        JsonNode otpJson = jsonMapper.readTree(mockMvc.perform(post("/api/v1/auth/step-up/otp")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"purpose":"HIGH_VALUE_TRANSFER","boundPayload":"5000.00:MOM"}
                                """))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String otpId = otpJson.get("otpId").asText();
        String code = otpJson.get("devCode").asText();

        // Tampered payload rejected
        mockMvc.perform(post("/api/v1/auth/step-up/otp/verify")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"otpId":"%s","code":"%s","boundPayload":"195000.00:ATTACKER"}
                                """.formatted(otpId, code)))
                .andExpect(status().isForbidden());

        // Original bound payload succeeds
        mockMvc.perform(post("/api/v1/auth/step-up/otp/verify")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"otpId":"%s","code":"%s","boundPayload":"5000.00:MOM"}
                                """.formatted(otpId, code)))
                .andExpect(status().isOk());
    }

    @Test
    void requireVerifiedNinEnforcesNinStatus() throws Exception {
        String verifiedEmail = "nin-ok-" + UUID.randomUUID() + "@fintech.ng";
        MvcResult verifiedRes = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!","nin":"98765432109"}
                                """.formatted(verifiedEmail)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID verifiedUserId = UUID.fromString(
                jsonMapper.readTree(verifiedRes.getResponse().getContentAsString()).get("userId").asText());

        authPublicApi.requireVerifiedNin(verifiedUserId);

        String unverifiedEmail = "nin-no-" + UUID.randomUUID() + "@fintech.ng";
        MvcResult unverifiedRes = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"StrongPassword123!"}
                                """.formatted(unverifiedEmail)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID unverifiedUserId = UUID.fromString(
                jsonMapper.readTree(unverifiedRes.getResponse().getContentAsString()).get("userId").asText());

        assertThatThrownBy(() -> authPublicApi.requireVerifiedNin(unverifiedUserId))
                .isInstanceOf(ResourceForbiddenException.class);
    }

    @Test
    void actuatorIsPortScopedAndDeniesAppPort() throws Exception {
        // App port via MockMvc (localPort != managementPort) denies /actuator/**
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isUnauthorized());

        HttpClient client = HttpClient.newHttpClient();

        // Real HTTP on app port denies /actuator/health
        HttpResponse<String> appHealth = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + appPort + "/actuator/health"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(appHealth.statusCode()).isIn(401, 403);

        // Real HTTP on management port permits GET /actuator/health
        HttpResponse<String> mgmtHealth = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + "/actuator/health"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(mgmtHealth.statusCode()).isEqualTo(200);
        assertThat(mgmtHealth.body()).contains("\"UP\"");

        // Real HTTP on management port requires ADMIN for /actuator/info and /actuator/prometheus
        HttpResponse<String> mgmtInfoUnauth = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + "/actuator/info"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(mgmtInfoUnauth.statusCode()).isEqualTo(401);
    }

    @Test
    void prodProfileFailsFastWithoutExternalRsaKeys() {
        String jdbcUrl = IntegrationTestSupport.ContainersConfig.POSTGRES.getJdbcUrl();
        String dbUser = IntegrationTestSupport.ContainersConfig.POSTGRES.getUsername();
        String dbPass = IntegrationTestSupport.ContainersConfig.POSTGRES.getPassword();
        String redisHost = IntegrationTestSupport.ContainersConfig.REDIS.getHost();
        int redisPort = IntegrationTestSupport.ContainersConfig.REDIS.getMappedPort(6379);
        String rabbitHost = IntegrationTestSupport.ContainersConfig.RABBITMQ.getHost();
        int rabbitPort = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAmqpPort();
        String rabbitUser = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAdminUsername();
        String rabbitPass = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAdminPassword();

        assertThatThrownBy(() -> new SpringApplicationBuilder(FintechCoreApplication.class)
                .profiles("prod")
                .web(WebApplicationType.NONE)
                .properties(
                        "DB_URL=" + jdbcUrl,
                        "DB_RUNTIME_USER=" + dbUser,
                        "DB_RUNTIME_PASSWORD=" + dbPass,
                        "REDIS_HOST=" + redisHost,
                        "REDIS_PORT=" + redisPort,
                        "RABBITMQ_HOST=" + rabbitHost,
                        "RABBITMQ_PORT=" + rabbitPort,
                        "RABBITMQ_USER=" + rabbitUser,
                        "RABBITMQ_PASSWORD=" + rabbitPass)
                .run())
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("Production profile requires app.security.jwt.key-id");
    }

    @Test
    void prodProfileFailsFastWithDefaultOrBlankNinHmacSecretAndSupportsEscapedPemNewlines() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair pair = kpg.generateKeyPair();
        String privPemEscaped = "-----BEGIN PRIVATE KEY-----\\n"
                + Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())
                + "\\n-----END PRIVATE KEY-----";
        String pubPemEscaped = "-----BEGIN PUBLIC KEY-----\\n"
                + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())
                + "\\n-----END PUBLIC KEY-----";

        String jdbcUrl = IntegrationTestSupport.ContainersConfig.POSTGRES.getJdbcUrl();
        String dbUser = IntegrationTestSupport.ContainersConfig.POSTGRES.getUsername();
        String dbPass = IntegrationTestSupport.ContainersConfig.POSTGRES.getPassword();
        String redisHost = IntegrationTestSupport.ContainersConfig.REDIS.getHost();
        int redisPort = IntegrationTestSupport.ContainersConfig.REDIS.getMappedPort(6379);
        String rabbitHost = IntegrationTestSupport.ContainersConfig.RABBITMQ.getHost();
        int rabbitPort = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAmqpPort();
        String rabbitUser = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAdminUsername();
        String rabbitPass = IntegrationTestSupport.ContainersConfig.RABBITMQ.getAdminPassword();

        // Default or unset NIN_HMAC_SECRET rejected in prod
        assertThatThrownBy(() -> new SpringApplicationBuilder(FintechCoreApplication.class)
                .profiles("prod")
                .web(WebApplicationType.NONE)
                .properties(
                        "DB_URL=" + jdbcUrl,
                        "DB_RUNTIME_USER=" + dbUser,
                        "DB_RUNTIME_PASSWORD=" + dbPass,
                        "REDIS_HOST=" + redisHost,
                        "REDIS_PORT=" + redisPort,
                        "RABBITMQ_HOST=" + rabbitHost,
                        "RABBITMQ_PORT=" + rabbitPort,
                        "RABBITMQ_USER=" + rabbitUser,
                        "RABBITMQ_PASSWORD=" + rabbitPass,
                        "JWT_KEY_ID=prod-rsa-1",
                        "JWT_PRIVATE_KEY_PEM=" + privPemEscaped,
                        "JWT_PUBLIC_KEY_PEM=" + pubPemEscaped,
                        "NIP_WEBHOOK_SECRET=prod-nip-webhook-secret-override-2026")
                .run())
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("nin-hmac-secret");

        // Hardcoded dev default ninHmacSecret explicitly rejected in prod
        assertThatThrownBy(() -> new SpringApplicationBuilder(FintechCoreApplication.class)
                .profiles("prod")
                .web(WebApplicationType.NONE)
                .properties(
                        "DB_URL=" + jdbcUrl,
                        "DB_RUNTIME_USER=" + dbUser,
                        "DB_RUNTIME_PASSWORD=" + dbPass,
                        "REDIS_HOST=" + redisHost,
                        "REDIS_PORT=" + redisPort,
                        "RABBITMQ_HOST=" + rabbitHost,
                        "RABBITMQ_PORT=" + rabbitPort,
                        "RABBITMQ_USER=" + rabbitUser,
                        "RABBITMQ_PASSWORD=" + rabbitPass,
                        "JWT_KEY_ID=prod-rsa-1",
                        "JWT_PRIVATE_KEY_PEM=" + privPemEscaped,
                        "JWT_PUBLIC_KEY_PEM=" + pubPemEscaped,
                        "NIN_HMAC_SECRET=dev-only-nin-hmac-secret-change-in-prod-2026",
                        "NIP_WEBHOOK_SECRET=prod-nip-webhook-secret-override-2026")
                .run())
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("nin-hmac-secret");

        // Valid prod keys (with literal \n escapes) + strong non-default ninHmacSecret succeeds
        try (var ctx = new SpringApplicationBuilder(FintechCoreApplication.class)
                .profiles("prod")
                .web(WebApplicationType.NONE)
                .properties(
                        "DB_URL=" + jdbcUrl,
                        "DB_RUNTIME_USER=" + dbUser,
                        "DB_RUNTIME_PASSWORD=" + dbPass,
                        "REDIS_HOST=" + redisHost,
                        "REDIS_PORT=" + redisPort,
                        "RABBITMQ_HOST=" + rabbitHost,
                        "RABBITMQ_PORT=" + rabbitPort,
                        "RABBITMQ_USER=" + rabbitUser,
                        "RABBITMQ_PASSWORD=" + rabbitPass,
                        "JWT_KEY_ID=prod-rsa-1",
                        "JWT_PRIVATE_KEY_PEM=" + privPemEscaped,
                        "JWT_PUBLIC_KEY_PEM=" + pubPemEscaped,
                        "NIN_HMAC_SECRET=prod-nin-hmac-secret-override-2026",
                        "NIP_WEBHOOK_SECRET=prod-nip-webhook-secret-override-2026")
                .run()) {
            assertThat(ctx.isRunning()).isTrue();
        }
    }
}
