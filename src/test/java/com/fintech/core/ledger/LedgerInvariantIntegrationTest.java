package com.fintech.core.ledger;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import com.fintech.core.shared.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LedgerInvariantIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private LedgerPublicApi ledgerPublicApi;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void forbidMutationBlocksUpdateAndDeleteOnJournalsAndLedgerEntries() {
        UUID settlementId = ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN");
        UUID liabilityId = ledgerPublicApi.createLedgerAccount(
                "TEST_IMMUTABLE_" + UUID.randomUUID(),
                AccountClass.LIABILITY,
                CurrencyCode.NGN,
                false);

        UUID journalId = ledgerPublicApi.postBalancedJournal(new PostingCommand(
                "REF-" + UUID.randomUUID(),
                "TEST_POSTING",
                "Immutability test",
                List.of(
                        new JournalLine(settlementId, EntryType.DEBIT, Money.ofPositive("100.00", CurrencyCode.NGN)),
                        new JournalLine(liabilityId, EntryType.CREDIT, Money.ofPositive("100.00", CurrencyCode.NGN)))));

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger.ledger_entries SET amount = 999.0000 WHERE journal_id = ?",
                journalId))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("Append-only table");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM ledger.ledger_entries WHERE journal_id = ?",
                journalId))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("Append-only table");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger.journals SET description = 'tampered' WHERE id = ?",
                journalId))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("Append-only table");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM ledger.journals WHERE id = ?",
                journalId))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("Append-only table");
    }

    @Test
    void trgJournalZeroSumRejectsUnbalancedAndSingleLegJournalsAtCommit() {
        UUID settlementId = ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN");
        UUID liabilityId = ledgerPublicApi.createLedgerAccount(
                "TEST_ZEROSUM_" + UUID.randomUUID(),
                AccountClass.LIABILITY,
                CurrencyCode.NGN,
                false);

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        // Single-leg journal must fail deferred constraint trigger at COMMIT
        UUID singleLegJournalId = UUID.randomUUID();
        assertThatThrownBy(() -> txTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "INSERT INTO ledger.journals (id, reference_id, journal_type, currency, description) VALUES (?, ?, 'TEST', 'NGN', 'single-leg')",
                    singleLegJournalId, "REF-" + singleLegJournalId);
            jdbcTemplate.update(
                    "INSERT INTO ledger.ledger_entries (id, journal_id, ledger_account_id, entry_type, amount, currency) VALUES (?, ?, ?, 'DEBIT', 50.0000, 'NGN')",
                    UUID.randomUUID(), singleLegJournalId, settlementId);
        })).isInstanceOf(DataAccessException.class);

        // Unbalanced two-leg journal must fail deferred constraint trigger at COMMIT
        UUID unbalancedJournalId = UUID.randomUUID();
        assertThatThrownBy(() -> txTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "INSERT INTO ledger.journals (id, reference_id, journal_type, currency, description) VALUES (?, ?, 'TEST', 'NGN', 'unbalanced')",
                    unbalancedJournalId, "REF-" + unbalancedJournalId);
            jdbcTemplate.update(
                    "INSERT INTO ledger.ledger_entries (id, journal_id, ledger_account_id, entry_type, amount, currency) VALUES (?, ?, ?, 'DEBIT', 100.0000, 'NGN')",
                    UUID.randomUUID(), unbalancedJournalId, settlementId);
            jdbcTemplate.update(
                    "INSERT INTO ledger.ledger_entries (id, journal_id, ledger_account_id, entry_type, amount, currency) VALUES (?, ?, ?, 'CREDIT', 90.0000, 'NGN')",
                    UUID.randomUUID(), unbalancedJournalId, liabilityId);
        })).isInstanceOf(DataAccessException.class);

        // Service-level validation checks
        assertThatThrownBy(() -> ledgerPublicApi.postBalancedJournal(new PostingCommand(
                "REF-UNBALANCED",
                "TEST",
                "Service check",
                List.of(
                        new JournalLine(settlementId, EntryType.DEBIT, Money.ofPositive("100.00", CurrencyCode.NGN)),
                        new JournalLine(liabilityId, EntryType.CREDIT, Money.ofPositive("99.00", CurrencyCode.NGN))))))
                .isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> ledgerPublicApi.postBalancedJournal(new PostingCommand(
                "REF-OVERDRAFT",
                "TEST",
                "Negative check",
                List.of(
                        new JournalLine(liabilityId, EntryType.DEBIT, Money.ofPositive("10.00", CurrencyCode.NGN)),
                        new JournalLine(settlementId, EntryType.CREDIT, Money.ofPositive("10.00", CurrencyCode.NGN))))))
                .isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void appRuntimeRoleCannotExecuteDdlOrMutateLedgerEntries() throws SQLException {
        String jdbcUrl = IntegrationTestSupport.ContainersConfig.POSTGRES.getJdbcUrl();
        try (Connection conn = DriverManager.getConnection(jdbcUrl, "app_runtime_role", "test_runtime_secret_123");
             Statement stmt = conn.createStatement()) {

            assertThatThrownBy(() -> stmt.execute("CREATE TABLE ledger.illegal_table (id INT)"))
                    .isInstanceOf(SQLException.class);

            assertThatThrownBy(() -> stmt.executeUpdate("UPDATE ledger.ledger_entries SET amount = 1.0000"))
                    .isInstanceOf(SQLException.class);

            assertThatThrownBy(() -> stmt.executeUpdate("DELETE FROM ledger.ledger_entries"))
                    .isInstanceOf(SQLException.class);

            assertThatThrownBy(() -> stmt.executeUpdate("DELETE FROM ledger.journals"))
                    .isInstanceOf(SQLException.class);

            assertThat(stmt.executeQuery("SELECT COUNT(*) FROM ledger.ledger_accounts").next()).isTrue();
        }
    }

    @Test
    void fundWalletKeepsWalletBalanceSynchronizedWithLedgerAccountBalance() throws Exception {
        String customerEmail = "cust-ledger-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "teller-ledger-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";

        UUID customerId = registerAndGetUserId(customerEmail, password);
        UUID tellerId = registerAndGetUserId(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = loginAndGetAccessToken(tellerEmail, password);
        BigDecimal settlementBefore = ledgerPublicApi.getLedgerBalance(
                ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN"));

        MvcResult createWalletRes = mockMvc.perform(post("/api/v1/wallets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"ownerUserId":"%s","currency":"NGN"}
                                """.formatted(customerId)))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode walletJson = jsonMapper.readTree(createWalletRes.getResponse().getContentAsString());
        long walletId = walletJson.get("id").asLong();
        UUID ledgerAccountId = UUID.fromString(walletJson.get("ledgerAccountId").asText());

        String fundRef = "FUND-" + UUID.randomUUID();
        UUID fundApprovalId = createApprovedWalletFund(
                mockMvc, jsonMapper, jdbcTemplate, tellerToken, walletId, "250.50", "NGN", fundRef);
        MvcResult fundRes = mockMvc.perform(post("/api/v1/wallets/" + walletId + "/fund")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":250.50,"currency":"NGN","referenceId":"%s","description":"Cash deposit","approvalId":"%s"}
                                """.formatted(fundRef, fundApprovalId)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode fundedJson = jsonMapper.readTree(fundRes.getResponse().getContentAsString());
        BigDecimal walletBalance = fundedJson.get("balance").decimalValue();
        BigDecimal ledgerBalance = ledgerPublicApi.getLedgerBalance(ledgerAccountId);
        BigDecimal settlementAfter = ledgerPublicApi.getLedgerBalance(
                ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN"));

        assertThat(walletBalance).isEqualByComparingTo("250.50");
        assertThat(ledgerBalance).isEqualByComparingTo(walletBalance);
        assertThat(settlementAfter.subtract(settlementBefore)).isEqualByComparingTo("250.50");

        BigDecimal dbWalletBalance = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                walletId);
        BigDecimal dbLedgerBalance = jdbcTemplate.queryForObject(
                "SELECT balance FROM ledger.ledger_accounts WHERE id = ?",
                BigDecimal.class,
                ledgerAccountId);
        assertThat(dbWalletBalance).isEqualByComparingTo(dbLedgerBalance);
    }

    @Test
    void duplicateReferenceIdAndJournalTypeIsRejected() {
        UUID settlementId = ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN");
        UUID liabilityId = ledgerPublicApi.createLedgerAccount(
                "TEST_DEDUP_" + UUID.randomUUID(),
                AccountClass.LIABILITY,
                CurrencyCode.NGN,
                false);
        String refId = "FEE-" + UUID.randomUUID();
        PostingCommand command = new PostingCommand(
                refId,
                "FEE",
                "Duplicate journal guard test",
                List.of(
                        new JournalLine(settlementId, EntryType.DEBIT, Money.ofPositive("25.00", CurrencyCode.NGN)),
                        new JournalLine(liabilityId, EntryType.CREDIT, Money.ofPositive("25.00", CurrencyCode.NGN))));

        ledgerPublicApi.postBalancedJournal(command);

        assertThatThrownBy(() -> ledgerPublicApi.postBalancedJournal(command))
                .isInstanceOf(IdempotencyConflictException.class);
        assertThat(ledgerPublicApi.getLedgerBalance(liabilityId)).isEqualByComparingTo("25.0000");
    }

    @Test
    void databaseRejectsMismatchedCurrencyEntryViaCompositeForeignKey() {
        UUID settlementNgn = ledgerPublicApi.getSystemAccountId("SETTLEMENT_MAIN_NGN");
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        UUID journalId = UUID.randomUUID();

        assertThatThrownBy(() -> txTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "INSERT INTO ledger.journals (id, reference_id, journal_type, currency, description) VALUES (?, ?, 'TEST', 'NGN', 'fx mismatch')",
                    journalId, "FX-" + journalId);
            jdbcTemplate.update(
                    "INSERT INTO ledger.ledger_entries (id, journal_id, ledger_account_id, entry_type, amount, currency) VALUES (?, ?, ?, 'DEBIT', 10.0000, 'USD')",
                    UUID.randomUUID(), journalId, settlementNgn);
        })).isInstanceOf(DataAccessException.class);
    }

    private UUID registerAndGetUserId(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(jsonMapper.readTree(res.getResponse().getContentAsString()).get("userId").asText());
    }

    private String loginAndGetAccessToken(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
