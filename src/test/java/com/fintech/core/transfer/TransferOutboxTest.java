package com.fintech.core.transfer;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.ledger.LedgerPublicApi;
import com.fintech.core.payment.MockNipAdapter;
import com.fintech.core.payment.NameEnquiryResult;
import com.fintech.core.payment.PaymentGateway;
import com.fintech.core.transfer.internal.OutboxRelayService;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TransferOutboxTest extends IntegrationTestSupport {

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

    @Autowired
    private PaymentGateway paymentGateway;

    @Autowired
    private MockNipAdapter mockNipAdapter;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate;

    @Test
    void nipOutboundCommitsDebitPendingTransferOutboxAndEventPublicationAtomicallyEvenIfDownstreamFails()
            throws Exception {
        String password = "StrongPassword123!";
        String tellerEmail = "teller-outbox-" + UUID.randomUUID() + "@fintech.ng";
        String custEmail = "cust-outbox-" + UUID.randomUUID() + "@fintech.ng";

        UUID tellerId = register(tellerEmail, password);
        UUID custId = register(custEmail, password);
        jdbcTemplate.update("UPDATE auth.app_users SET role = 'TELLER' WHERE id = ?", tellerId);

        String tellerToken = login(tellerEmail, password);
        String custToken = login(custEmail, password);

        long walletId = createWallet(tellerToken, custId);
        fundWallet(tellerToken, walletId, "300.00");

        NameEnquiryResult neq = paymentGateway.nameEnquiry("058", "0123456789");
        assertThat(neq.valid()).isTrue();

        UUID suspenseAccountId = ledgerPublicApi.getSystemAccountId("NIP_SUSPENSE_CLEARING_NGN");
        var suspenseBefore = ledgerPublicApi.getLedgerBalance(suspenseAccountId);

        try {
            // Simulate downstream NIP failure / timeout
            mockNipAdapter.setMode(MockNipAdapter.Mode.TIMEOUT);

            MvcResult res = mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "transferType":"NIP_OUTBOUND",
                                      "sourceWalletId":%d,
                                      "destBankCode":"058",
                                      "destAccountNumber":"0123456789",
                                      "nameEnquiryRef":"%s",
                                      "amount":125.00,
                                      "currency":"NGN",
                                      "description":"Outbox atomicity test"
                                    }
                                    """.formatted(walletId, neq.nameEnquiryRef())))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.transferType").value("NIP_OUTBOUND"))
                    .andReturn();

            UUID transferId = UUID.fromString(
                    jsonMapper.readTree(res.getResponse().getContentAsString()).get("transferId").asText());

            // 1. Transfer row committed (initially PENDING; async timeout listener may move it to PENDING_RECONCILIATION)
            String dbStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM transfer.transfers WHERE id = ?",
                    String.class, transferId);
            assertThat(dbStatus).isIn("PENDING", "PENDING_RECONCILIATION");

            // 2. Customer wallet & ledger debited; NIP_SUSPENSE_CLEARING_NGN credited
            var walletAfter = walletPublicApi.findById(walletId).orElseThrow();
            assertThat(walletAfter.balance()).isEqualByComparingTo("175.00");
            assertThat(ledgerPublicApi.getLedgerBalance(walletAfter.ledgerAccountId()))
                    .isEqualByComparingTo("175.00");
            assertThat(ledgerPublicApi.getLedgerBalance(suspenseAccountId))
                    .isEqualByComparingTo(suspenseBefore.subtract(new java.math.BigDecimal("125.00")));

            Integer journalEntriesCount = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                      FROM ledger.ledger_entries e
                      JOIN ledger.journals j ON j.id = e.journal_id
                     WHERE j.reference_id = ?
                    """, Integer.class, transferId.toString());
            assertThat(journalEntriesCount).isEqualTo(2);

            // 3. Outbox event persisted atomically with PENDING status and drained to PUBLISHED by OutboxRelayService
            String outboxStatusBefore = jdbcTemplate.queryForObject(
                    "SELECT status FROM transfer.outbox_events WHERE aggregate_id = ? AND event_type = ?",
                    String.class, transferId.toString(), OutboundTransferRequestedEvent.class.getName());
            assertThat(outboxStatusBefore).isIn("PENDING", "PUBLISHED");

            outboxRelayService.relayPendingOutboxEvents();
            String outboxStatusAfter = jdbcTemplate.queryForObject(
                    "SELECT status FROM transfer.outbox_events WHERE aggregate_id = ? AND event_type = ?",
                    String.class, transferId.toString(), OutboundTransferRequestedEvent.class.getName());
            assertThat(outboxStatusAfter).isEqualTo("PUBLISHED");

            // Deterministic check of PENDING -> PUBLISHED transition via OutboxRelayService
            UUID syntheticOutboxId = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO transfer.outbox_events (
                        id, aggregate_type, aggregate_id, event_type, payload, status, retry_count, next_attempt_at, created_at
                    ) VALUES (?, 'TRANSFER', ?, ?, CAST(? AS jsonb), 'PENDING', 0, now() - interval '1 second', now())
                    """,
                    syntheticOutboxId,
                    "synthetic-" + syntheticOutboxId,
                    OutboundTransferRequestedEvent.class.getName(),
                    "{\"transferId\":\"" + transferId + "\"}");
            int relayed = outboxRelayService.relayPendingOutboxEvents();
            assertThat(relayed).isGreaterThanOrEqualTo(1);
            String syntheticStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM transfer.outbox_events WHERE id = ?",
                    String.class, syntheticOutboxId);
            assertThat(syntheticStatus).isEqualTo("PUBLISHED");

        // Verify real RabbitMQ delivery of the synthetic outbox row (drain any earlier test messages first)
        boolean seenSynthetic = false;
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            org.springframework.amqp.core.Message brokerMessage = rabbitTemplate.receive(
                    com.fintech.core.transfer.internal.RabbitOutboxConfig.OUTBOX_QUEUE, 500L);
            if (brokerMessage == null) {
                continue;
            }
            if (syntheticOutboxId.toString().equals(brokerMessage.getMessageProperties().getMessageId())) {
                seenSynthetic = true;
                break;
            }
        }
        assertThat(seenSynthetic).isTrue();
            Integer publicationCount = jdbcTemplate.queryForObject("""
                    SELECT (
                        (SELECT COUNT(*) FROM public.event_publication WHERE serialized_event LIKE ?)
                        +
                        (SELECT COUNT(*) FROM public.event_publication_archive WHERE serialized_event LIKE ?)
                    )
                    """, Integer.class, "%" + transferId + "%", "%" + transferId + "%");
            assertThat(publicationCount).isGreaterThanOrEqualTo(1);
        } finally {
            mockNipAdapter.reset();
        }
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
