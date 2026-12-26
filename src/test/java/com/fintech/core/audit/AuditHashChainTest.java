package com.fintech.core.audit;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.audit.internal.AuditChainService.AuditExportRow;
import com.fintech.core.audit.internal.SafeCsvExporter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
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

class AuditHashChainTest extends IntegrationTestSupport {

    @Autowired
    private AuditPublicApi auditPublicApi;

    @Autowired
    private SafeCsvExporter safeCsvExporter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void sequentialAndConcurrentAppendsProduceGapFreeChainAndDetectTampering() throws Exception {
        String seqShard = "SEQ_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        for (int i = 1; i <= 50; i++) {
            auditPublicApi.appendAuditEvent(
                    seqShard,
                    "actor-" + i,
                    "TRANSFER_POSTED",
                    "{\"seq\":" + i + "}");
        }

        assertThat(auditPublicApi.verifyChain(seqShard)).isTrue();
        List<Long> seqNumbers = jdbcTemplate.queryForList(
                "SELECT shard_seq FROM audit.audit_logs WHERE shard_key = ? ORDER BY shard_seq ASC",
                Long.class,
                seqShard);
        assertThat(seqNumbers).hasSize(50);
        for (int i = 0; i < 50; i++) {
            assertThat(seqNumbers.get(i)).isEqualTo(i + 1L);
        }

        // 20 concurrent threads hitting a brand-new shard_key (verifies first-insert race safety)
        String concShard = "CONC_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int idx = i;
            tasks.add(() -> {
                ready.countDown();
                start.await();
                auditPublicApi.appendAuditEvent(
                        concShard,
                        "thread-actor-" + idx,
                        "CONCURRENT_ACTION",
                        "{\"thread\":" + idx + "}");
                return null;
            });
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<Void> future : futures) {
                future.get();
            }
        }

        assertThat(auditPublicApi.verifyChain(concShard)).isTrue();
        List<Long> concSeqs = jdbcTemplate.queryForList(
                "SELECT shard_seq FROM audit.audit_logs WHERE shard_key = ? ORDER BY shard_seq ASC",
                Long.class,
                concShard);
        assertThat(concSeqs).hasSize(threads);
        for (int i = 0; i < threads; i++) {
            assertThat(concSeqs.get(i)).isEqualTo(i + 1L);
        }

        // Direct UPDATE/DELETE is blocked by trg_audit_logs_immutable
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit.audit_logs SET actor_id = 'HACKED' WHERE shard_key = ? AND shard_seq = 25",
                seqShard))
                .isInstanceOf(DataAccessException.class);

        // Temporarily disable trigger as Testcontainers superuser, tamper intermediate row, re-enable trigger
        try {
            jdbcTemplate.execute("ALTER TABLE audit.audit_logs DISABLE TRIGGER trg_audit_logs_immutable");
            int updated = jdbcTemplate.update(
                    "UPDATE audit.audit_logs SET actor_id = 'TAMPERED_ACTOR' WHERE shard_key = ? AND shard_seq = 25",
                    seqShard);
            assertThat(updated).isEqualTo(1);
        } finally {
            jdbcTemplate.execute("ALTER TABLE audit.audit_logs ENABLE TRIGGER trg_audit_logs_immutable");
        }

        assertThat(auditPublicApi.verifyChain(seqShard)).isFalse();
    }

    @Test
    void safeCsvExporterNeutralizesFormulaInjectionAndEnforcesComplianceRbac() throws Exception {
        List<AuditExportRow> maliciousRows = List.of(
                new AuditExportRow(
                        UUID.randomUUID(),
                        "EXPORT",
                        1L,
                        "0".repeat(64),
                        "a".repeat(64),
                        "=CMD|'/C calc'!A0",
                        "+1+1",
                        "b".repeat(64),
                        Instant.parse("2026-01-01T00:00:00Z")),
                new AuditExportRow(
                        UUID.randomUUID(),
                        "EXPORT",
                        2L,
                        "a".repeat(64),
                        "c".repeat(64),
                        "-2+3",
                        "@SUM(1,1)",
                        "d".repeat(64),
                        Instant.parse("2026-01-01T00:01:00Z")),
                new AuditExportRow(
                        UUID.randomUUID(),
                        "EXPORT",
                        3L,
                        "c".repeat(64),
                        "e".repeat(64),
                        "\t=1+1",
                        "\r=1+1",
                        "f".repeat(64),
                        Instant.parse("2026-01-01T00:02:00Z")));

        String csv = safeCsvExporter.export(maliciousRows);
        assertThat(csv).contains("'=CMD|'/C calc'!A0");
        assertThat(csv).contains("'+1+1");
        assertThat(csv).contains("'-2+3");
        assertThat(csv).contains("'@SUM(1,1)");
        assertThat(csv).contains("'\t=1+1");
        assertThat(csv).contains("'\r=1+1");

        // Endpoint RBAC: CUSTOMER receives 403, COMPLIANCE_OFFICER receives 200 CSV
        String customerEmail = "csv-cust-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";
        String customerToken = registerAndLogin(customerEmail, password, null);

        mockMvc.perform(get("/api/v1/admin/audit/export")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        String officerEmail = "csv-officer-" + UUID.randomUUID() + "@fintech.ng";
        String officerToken = registerAndLogin(officerEmail, password, "COMPLIANCE_OFFICER");

        String shard = "CSV_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        auditPublicApi.appendAuditEvent(shard, "=HYPERLINK(\"http://evil\")", "CSV_TEST", "{}");

        MvcResult exportResult = mockMvc.perform(get("/api/v1/admin/audit/export")
                        .param("shardKey", shard)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andReturn();

        String body = exportResult.getResponse().getContentAsString();
        assertThat(body).contains("'=HYPERLINK(");
        assertThat(exportResult.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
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
