package com.fintech.core.ledger.internal;

import com.fintech.core.ledger.ExternalSettlementRecord;
import com.fintech.core.ledger.ExternalSettlementReportPort;
import com.fintech.core.ledger.SettledTransferSnapshot;
import com.fintech.core.ledger.SettledTransferSnapshotPort;
import com.fintech.core.ledger.WalletBalanceSnapshot;
import com.fintech.core.ledger.WalletBalanceSnapshotPort;
import com.fintech.core.ledger.internal.ReconciliationService.LedgerEntryBalanceMismatch;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final ReconciliationRunRepository reconciliationRunRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final WalletBalanceSnapshotPort walletBalanceSnapshotPort;
    private final SettledTransferSnapshotPort settledTransferSnapshotPort;
    private final ExternalSettlementReportPort externalSettlementReportPort;
    private final ReconciliationService reconciliationService;

    public ReconciliationJob(
            ReconciliationRunRepository reconciliationRunRepository,
            LedgerAccountRepository ledgerAccountRepository,
            WalletBalanceSnapshotPort walletBalanceSnapshotPort,
            SettledTransferSnapshotPort settledTransferSnapshotPort,
            ExternalSettlementReportPort externalSettlementReportPort,
            ReconciliationService reconciliationService) {
        this.reconciliationRunRepository = reconciliationRunRepository;
        this.ledgerAccountRepository = ledgerAccountRepository;
        this.walletBalanceSnapshotPort = walletBalanceSnapshotPort;
        this.settledTransferSnapshotPort = settledTransferSnapshotPort;
        this.externalSettlementReportPort = externalSettlementReportPort;
        this.reconciliationService = reconciliationService;
    }

    @Scheduled(cron = "${app.reconciliation.cron:0 */15 * * * *}")
    public void runScheduledReconciliation() {
        Instant windowEnd = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Instant windowStart = windowEnd.minus(15, ChronoUnit.MINUTES);
        reconcile(windowStart, windowEnd);
    }

    @Transactional
    public ReconciliationRunEntity reconcile(Instant rawWindowStart, Instant rawWindowEnd) {
        if (rawWindowStart == null || rawWindowEnd == null) {
            throw new BadRequestException("windowStart and windowEnd are required");
        }
        Instant windowStart = rawWindowStart.truncatedTo(ChronoUnit.MICROS);
        Instant windowEnd = rawWindowEnd.truncatedTo(ChronoUnit.MICROS);
        if (!windowStart.isBefore(windowEnd)) {
            throw new BadRequestException("windowStart must be strictly before windowEnd");
        }

        Optional<ReconciliationRunEntity> existing =
                reconciliationRunRepository.findByRunWindowStartAndRunWindowEnd(windowStart, windowEnd);
        if (existing.isPresent()) {
            return existing.get();
        }

        List<DriftItem> drifts = new ArrayList<>();

        // 1. Check wallet.balance == ledger_account.balance
        List<WalletBalanceSnapshot> walletSnapshots = walletBalanceSnapshotPort.fetchWalletSnapshots();
        List<LedgerAccountEntity> ledgerAccounts = ledgerAccountRepository.findAll();
        Map<UUID, LedgerAccountEntity> accountsById = new LinkedHashMap<>();
        for (LedgerAccountEntity account : ledgerAccounts) {
            accountsById.put(account.getId(), account);
        }

        for (WalletBalanceSnapshot wallet : walletSnapshots) {
            LedgerAccountEntity ledgerAccount = accountsById.get(wallet.ledgerAccountId());
            if (ledgerAccount == null) {
                drifts.add(new DriftItem(
                        "WALLET_MISSING_LEDGER_ACCOUNT",
                        String.valueOf(wallet.walletId()),
                        wallet.walletBalance().toPlainString(),
                        null));
            } else if (wallet.walletBalance().compareTo(ledgerAccount.getBalance()) != 0
                    || !wallet.currency().equals(ledgerAccount.getCurrency())) {
                drifts.add(new DriftItem(
                        "WALLET_VS_LEDGER_MISMATCH",
                        String.valueOf(wallet.walletId()),
                        wallet.walletBalance().toPlainString() + " " + wallet.currency(),
                        ledgerAccount.getBalance().toPlainString() + " " + ledgerAccount.getCurrency()));
            }
        }

        // 2. Check ledger_account.balance == SUM(class-signed ledger_entries)
        List<LedgerEntryBalanceMismatch> entryMismatches = reconciliationService.findLedgerEntryBalanceMismatches();
        for (LedgerEntryBalanceMismatch mismatch : entryMismatches) {
            if (mismatch != null) {
                drifts.add(new DriftItem(
                        "LEDGER_ACCOUNT_VS_ENTRIES_MISMATCH",
                        mismatch.accountId().toString(),
                        mismatch.accountBalance().toPlainString(),
                        mismatch.computedBalance().toPlainString()));
            }
        }

        // 3. Check settled NIP transfers == external settlement records
        List<SettledTransferSnapshot> settledTransfers =
                settledTransferSnapshotPort.fetchSettledNipTransfers(windowStart, windowEnd);
        List<ExternalSettlementRecord> externalRecords =
                externalSettlementReportPort.fetchSettlementRecords(windowStart, windowEnd);

        Map<UUID, SettledTransferSnapshot> internalByTransferId = new LinkedHashMap<>();
        for (SettledTransferSnapshot snapshot : settledTransfers) {
            internalByTransferId.put(snapshot.transferId(), snapshot);
        }

        Map<UUID, ExternalSettlementRecord> externalByTransferId = new LinkedHashMap<>();
        for (ExternalSettlementRecord record : externalRecords) {
            ExternalSettlementRecord prev = externalByTransferId.putIfAbsent(record.transferId(), record);
            if (prev != null) {
                drifts.add(new DriftItem(
                        "DUPLICATE_EXTERNAL_SETTLEMENT",
                        record.transferId().toString(),
                        prev.amount().toPlainString(),
                        record.amount().toPlainString()));
            }
        }

        for (SettledTransferSnapshot internal : settledTransfers) {
            ExternalSettlementRecord external = externalByTransferId.get(internal.transferId());
            if (external == null) {
                drifts.add(new DriftItem(
                        "MISSING_EXTERNAL_SETTLEMENT",
                        internal.transferId().toString(),
                        internal.amount().toPlainString() + " " + internal.currency(),
                        null));
            } else if (!isExternalSettled(external.status())
                    || internal.amount().compareTo(external.amount()) != 0
                    || !internal.currency().equals(external.currency())) {
                drifts.add(new DriftItem(
                        "NIP_SETTLEMENT_MISMATCH",
                        internal.transferId().toString(),
                        internal.amount().toPlainString() + " " + internal.currency() + " (" + internal.status() + ")",
                        external.amount().toPlainString() + " " + external.currency() + " (" + external.status() + ")"));
            }
        }

        for (ExternalSettlementRecord external : externalRecords) {
            if (isExternalSettled(external.status()) && !internalByTransferId.containsKey(external.transferId())) {
                drifts.add(new DriftItem(
                        "UNMATCHED_EXTERNAL_SETTLEMENT",
                        external.transferId().toString(),
                        null,
                        external.amount().toPlainString() + " " + external.currency()));
            }
        }

        int driftCount = drifts.size();
        String status = driftCount == 0 ? "MATCHED" : "DRIFT_DETECTED";
        ReconciliationDetails details = new ReconciliationDetails(
                windowStart,
                windowEnd,
                walletSnapshots.size(),
                ledgerAccounts.size(),
                settledTransfers.size(),
                externalRecords.size(),
                drifts);
        String detailsJson = reconciliationService.toJson(details);

        UUID runId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        int inserted = reconciliationService.insertReconciliationRunIfAbsent(
                runId, windowStart, windowEnd, status, driftCount, detailsJson, now);

        if (inserted > 0 && driftCount > 0) {
            log.warn("Reconciliation drift detected runId={} windowStart={} windowEnd={} driftCount={}",
                    runId, windowStart, windowEnd, driftCount);
            reconciliationService.recordDriftAudit(detailsJson);
        }

        return reconciliationRunRepository
                .findByRunWindowStartAndRunWindowEnd(windowStart, windowEnd)
                .orElseThrow(() -> new IllegalStateException("Failed to load reconciliation run after insert"));
    }

    private static boolean isExternalSettled(String status) {
        if (status == null) {
            return false;
        }
        String trimmed = status.trim();
        return "SUCCESS".equals(trimmed)
                || "COMPLETED".equals(trimmed)
                || "success".equals(trimmed)
                || "completed".equals(trimmed);
    }

    public record DriftItem(
            String type,
            String reference,
            String expected,
            String actual) {
    }

    private record ReconciliationDetails(
            Instant windowStart,
            Instant windowEnd,
            int walletCount,
            int ledgerAccountCount,
            int settledTransferCount,
            int externalRecordCount,
            List<DriftItem> drifts) {
    }
}
