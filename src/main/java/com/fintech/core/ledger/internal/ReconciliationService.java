package com.fintech.core.ledger.internal;

import com.fintech.core.audit.AuditPublicApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Service
class ReconciliationService {

    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final AuditPublicApi auditPublicApi;

    ReconciliationService(
            JdbcTemplate jdbcTemplate,
            JsonMapper jsonMapper,
            AuditPublicApi auditPublicApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
        this.auditPublicApi = auditPublicApi;
    }

    List<LedgerEntryBalanceMismatch> findLedgerEntryBalanceMismatches() {
        return jdbcTemplate.query(
                """
                SELECT a.id,
                       a.account_code,
                       a.balance AS account_balance,
                       COALESCE(SUM(CASE
                           WHEN a.account_class IN ('LIABILITY', 'REVENUE') THEN
                               CASE WHEN e.entry_type = 'CREDIT' THEN e.amount ELSE -e.amount END
                           ELSE
                               CASE WHEN e.entry_type = 'DEBIT' THEN e.amount ELSE -e.amount END
                       END), 0.0000) AS computed_balance
                FROM ledger.ledger_accounts a
                LEFT JOIN ledger.ledger_entries e ON e.ledger_account_id = a.id
                GROUP BY a.id, a.account_code, a.balance
                """,
                (rs, rowNum) -> {
                    BigDecimal accountBalance = rs.getBigDecimal("account_balance");
                    BigDecimal computedBalance = rs.getBigDecimal("computed_balance");
                    if (accountBalance.compareTo(computedBalance) != 0) {
                        return new LedgerEntryBalanceMismatch(
                                rs.getObject("id", UUID.class),
                                rs.getString("account_code"),
                                accountBalance,
                                computedBalance);
                    }
                    return null;
                });
    }

    String toJson(Object value) {
        return jsonMapper.writeValueAsString(value);
    }

    int insertReconciliationRunIfAbsent(
            UUID runId,
            Instant windowStart,
            Instant windowEnd,
            String status,
            int driftCount,
            String detailsJson,
            Instant createdAt) {
        return jdbcTemplate.update(
                """
                INSERT INTO ledger.reconciliation_runs
                    (id, run_window_start, run_window_end, status, drift_count, details, created_at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT (run_window_start, run_window_end) DO NOTHING
                """,
                runId,
                OffsetDateTime.ofInstant(windowStart, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(windowEnd, ZoneOffset.UTC),
                status,
                driftCount,
                detailsJson,
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
    }

    void recordDriftAudit(String detailsJson) {
        auditPublicApi.appendAuditEvent(
                "RECON",
                "SYSTEM",
                "RECONCILIATION_DRIFT_DETECTED",
                detailsJson);
    }

    record LedgerEntryBalanceMismatch(
            UUID accountId,
            String accountCode,
            BigDecimal accountBalance,
            BigDecimal computedBalance) {
    }
}
