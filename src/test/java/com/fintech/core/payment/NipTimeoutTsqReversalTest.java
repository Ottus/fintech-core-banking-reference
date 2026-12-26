package com.fintech.core.payment;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.payment.internal.NipOutboundListener;
import com.fintech.core.payment.internal.NipSettlementPoller;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.transfer.OutboundTransferRequestedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NipTimeoutTsqReversalTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockNipAdapter mockNipAdapter;

    @Autowired
    private NipSettlementPoller nipSettlementPoller;

    @Autowired
    private NipOutboundListener nipOutboundListener;

    @MockitoSpyBean
    private MockNipAdapter spyNipAdapter;

    @AfterEach
    void resetNipAdapter() {
        mockNipAdapter.reset();
    }

    @Test
    void nipTimeoutEntersPendingReconciliationAndTsqFailedReversesWithNewJournal() throws Exception {
        String password = "StrongPassword123!";
        String customerEmail = "nip-tsq-" + UUID.randomUUID() + "@fintech.ng";
        String tellerEmail = "nip-teller-" + UUID.randomUUID() + "@fintech.ng";

        UUID customerId = register(customerEmail, password);
        UUID tellerId = register(tellerEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String customerToken = login(customerEmail, password);
        String tellerToken = login(tellerEmail, password);

        long walletId = createWallet(tellerToken, customerId);
        fundWallet(tellerToken, walletId, "1000.00");

        mockNipAdapter.setOutboundMode(MockNipAdapter.Mode.TIMEOUT);

        UUID idempotencyKey = UUID.randomUUID();
        MvcResult transferRes = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transferType": "NIP_OUTBOUND",
                                  "sourceWalletId": %d,
                                  "destBankCode": "058",
                                  "destAccountNumber": "0123456789",
                                  "nameEnquiryRef": "NEQ-058-0123456789",
                                  "amount": 250.00,
                                  "currency": "NGN",
                                  "description": "NIP timeout reversal test"
                                }
                                """.formatted(walletId)))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode transferJson = jsonMapper.readTree(transferRes.getResponse().getContentAsString());
        UUID transferId = UUID.fromString(transferJson.get("transferId").asText());

        awaitStatus("SELECT status FROM transfer.transfers WHERE id = ?", transferId, "PENDING_RECONCILIATION");
        awaitStatus("SELECT status FROM payment.nip_transactions WHERE transfer_id = ?", transferId, "PENDING_RECONCILIATION");

        BigDecimal balanceAfterDebit = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                walletId);
        assertThat(balanceAfterDebit).isEqualByComparingTo("750.00");

        UUID walletLedgerId = jdbcTemplate.queryForObject(
                "SELECT ledger_account_id FROM wallet.wallets WHERE id = ?",
                UUID.class,
                walletId);
        UUID originalDebitJournalId = jdbcTemplate.queryForObject(
                "SELECT id FROM ledger.journals WHERE reference_id = ?",
                UUID.class,
                transferId.toString());

        List<Map<String, Object>> originalDebitRows = jdbcTemplate.queryForList(
                """
                SELECT id, entry_type, amount
                FROM ledger.ledger_entries
                WHERE journal_id = ? AND ledger_account_id = ?
                """,
                originalDebitJournalId,
                walletLedgerId);
        assertThat(originalDebitRows).hasSize(1);
        UUID originalDebitEntryId = (UUID) originalDebitRows.getFirst().get("id");
        assertThat(originalDebitRows.getFirst().get("entry_type")).isEqualTo("DEBIT");
        assertThat((BigDecimal) originalDebitRows.getFirst().get("amount")).isEqualByComparingTo("250.0000");

        // Switch TSQ response to FAILED and execute TSQ poll
        mockNipAdapter.setTsqMode(MockNipAdapter.Mode.FAILED);
        int polled = nipSettlementPoller.pollDueTransactionsAsOf(Instant.now().plusSeconds(60));
        assertThat(polled).isGreaterThanOrEqualTo(1);

        String finalTransferStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM transfer.transfers WHERE id = ?",
                String.class,
                transferId);
        assertThat(finalTransferStatus).isEqualTo("FAILED_REFUNDED");

        String finalNipStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM payment.nip_transactions WHERE transfer_id = ?",
                String.class,
                transferId);
        assertThat(finalNipStatus).isEqualTo("FAILED");

        BigDecimal restoredBalance = jdbcTemplate.queryForObject(
                "SELECT balance FROM wallet.wallets WHERE id = ?",
                BigDecimal.class,
                walletId);
        assertThat(restoredBalance).isEqualByComparingTo("1000.00");

        BigDecimal restoredLedgerBalance = jdbcTemplate.queryForObject(
                "SELECT balance FROM ledger.ledger_accounts WHERE id = ?",
                BigDecimal.class,
                walletLedgerId);
        assertThat(restoredLedgerBalance).isEqualByComparingTo("1000.0000");

        // Verify original debit row remains untouched AND reversing double-entry journal exists
        Map<String, Object> untouchedOriginalDebit = jdbcTemplate.queryForMap(
                "SELECT id, entry_type, amount FROM ledger.ledger_entries WHERE id = ?",
                originalDebitEntryId);
        assertThat(untouchedOriginalDebit.get("entry_type")).isEqualTo("DEBIT");
        assertThat((BigDecimal) untouchedOriginalDebit.get("amount")).isEqualByComparingTo("250.0000");

        UUID refundJournalId = jdbcTemplate.queryForObject(
                "SELECT id FROM ledger.journals WHERE reference_id = ? AND journal_type = 'NIP_REFUND'",
                UUID.class,
                "REV-" + transferId);
        List<Map<String, Object>> refundEntries = jdbcTemplate.queryForList(
                "SELECT entry_type, amount FROM ledger.ledger_entries WHERE journal_id = ? AND ledger_account_id = ?",
                refundJournalId,
                walletLedgerId);
        assertThat(refundEntries).hasSize(1);
        assertThat(refundEntries.getFirst().get("entry_type")).isEqualTo("CREDIT");
        assertThat((BigDecimal) refundEntries.getFirst().get("amount")).isEqualByComparingTo("250.0000");
    }

    @Test
    void outboundListenerRetryDoesNotRedispatchAndPollerCapsAtMaxAttempts() {
        UUID transferId = UUID.randomUUID();
        UUID nipTxId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO payment.nip_transactions (
                    id, transfer_id, nip_session_id, name_enquiry_ref, dest_bank_code, dest_account_number,
                    amount, currency, status, attempt_count, next_tsq_at, created_at, updated_at
                ) VALUES (?, ?, 'NIP-RETRY-1', 'NEQ-1', '058', '0123456789',
                          100.00, 'NGN', 'PENDING', 19, now() - interval '10 seconds', now(), now())
                """, nipTxId, transferId);

        try {
            clearInvocations(spyNipAdapter);
            nipOutboundListener.onOutboundTransferRequested(new OutboundTransferRequestedEvent(
                    transferId,
                    UUID.randomUUID(),
                    1L,
                    "058",
                    "0123456789",
                    "NEQ-1",
                    new BigDecimal("100.00"),
                    CurrencyCode.NGN));
            verify(spyNipAdapter, never()).sendOutboundTransfer(any());

            // Attempt 20 hits MAX_TSQ_ATTEMPTS on TIMEOUT, stops polling (next_tsq_at = NULL), and escalates.
            mockNipAdapter.setTsqMode(MockNipAdapter.Mode.TIMEOUT);
            Instant pollAt = Instant.now();
            int firstPoll = nipSettlementPoller.pollDueTransactionsAsOf(pollAt);
            assertThat(firstPoll).isGreaterThanOrEqualTo(1);

            Map<String, Object> escalated = jdbcTemplate.queryForMap(
                    "SELECT attempt_count, next_tsq_at, status, last_error FROM payment.nip_transactions WHERE id = ?",
                    nipTxId);
            assertThat(escalated.get("attempt_count")).isEqualTo(20);
            assertThat(escalated.get("next_tsq_at")).isNull();
            assertThat(escalated.get("status")).isEqualTo("PENDING_RECONCILIATION");
            assertThat(String.valueOf(escalated.get("last_error"))).contains("TSQ retry cap reached (20)");

            // Subsequent poll must NOT pick up the escalated row again.
            clearInvocations(spyNipAdapter);
            nipSettlementPoller.pollDueTransactionsAsOf(pollAt.plusSeconds(3600));
            verify(spyNipAdapter, never()).queryTransactionStatus(transferId, "NIP-RETRY-1");
        } finally {
            jdbcTemplate.update(
                    "UPDATE payment.nip_transactions SET status = 'FAILED', next_tsq_at = NULL WHERE id = ?",
                    nipTxId);
        }
    }

    @Test
    void skipLockedClaimLeasePreventsImmediateDoublePoll() {
        UUID transferId = UUID.randomUUID();
        UUID nipTxId = UUID.randomUUID();
        Instant asOf = Instant.now();
        jdbcTemplate.update("""
                INSERT INTO payment.nip_transactions (
                    id, transfer_id, nip_session_id, name_enquiry_ref, dest_bank_code, dest_account_number,
                    amount, currency, status, attempt_count, next_tsq_at, created_at, updated_at
                ) VALUES (?, ?, 'NIP-LEASE-1', 'NEQ-2', '058', '0123456789',
                          50.00, 'NGN', 'PENDING_RECONCILIATION', 1, ?, now(), now())
                """, nipTxId, transferId, java.sql.Timestamp.from(asOf.minusSeconds(5)));

        try {
            mockNipAdapter.setTsqMode(MockNipAdapter.Mode.TIMEOUT);
            nipSettlementPoller.pollDueTransactionsAsOf(asOf);

            // Immediately polling again at the same asOf must skip the row because next_tsq_at moved forward.
            clearInvocations(spyNipAdapter);
            nipSettlementPoller.pollDueTransactionsAsOf(asOf);
            verify(spyNipAdapter, never()).queryTransactionStatus(transferId, "NIP-LEASE-1");
        } finally {
            jdbcTemplate.update(
                    "UPDATE payment.nip_transactions SET status = 'FAILED', next_tsq_at = NULL WHERE id = ?",
                    nipTxId);
        }
    }

    private void awaitStatus(String sql, UUID id, String expectedStatus) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        String latest = null;
        while (Instant.now().isBefore(deadline)) {
            List<String> rows = jdbcTemplate.queryForList(sql, String.class, id);
            if (!rows.isEmpty()) {
                latest = rows.getFirst();
                if (expectedStatus.equals(latest)) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        assertThat(latest).isEqualTo(expectedStatus);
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
