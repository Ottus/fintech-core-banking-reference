package com.fintech.core.ledger.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.ledger.AccountClass;
import com.fintech.core.ledger.EntryType;
import com.fintech.core.ledger.JournalLine;
import com.fintech.core.ledger.LedgerPublicApi;
import com.fintech.core.ledger.PostingCommand;
import com.fintech.core.shared.CorrelationContext;
import com.fintech.core.shared.CorrelationInfo;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class LedgerService implements LedgerPublicApi {

    private static final int LEDGER_SCALE = 4;
    private static final int AUDIT_SHARD_COUNT = 16;
    private static final BigDecimal MAX_MONETARY_AMOUNT = new BigDecimal("1000000000000000");

    private final LedgerAccountRepository ledgerAccountRepository;
    private final JournalRepository journalRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final AuditPublicApi auditPublicApi;
    private final JsonMapper jsonMapper;

    public LedgerService(
            LedgerAccountRepository ledgerAccountRepository,
            JournalRepository journalRepository,
            LedgerEntryRepository ledgerEntryRepository,
            AuditPublicApi auditPublicApi,
            JsonMapper jsonMapper) {
        this.ledgerAccountRepository = ledgerAccountRepository;
        this.journalRepository = journalRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.auditPublicApi = auditPublicApi;
        this.jsonMapper = jsonMapper;
    }

    @Override
    @Transactional
    public UUID createLedgerAccount(
            String accountCode,
            AccountClass accountClass,
            CurrencyCode currency,
            boolean allowNegative) {
        if (accountCode == null || accountCode.isBlank()) {
            throw new BadRequestException("Ledger account code must not be blank");
        }
        String trimmedCode = accountCode.trim();
        if (trimmedCode.length() > 80) {
            throw new BadRequestException("Ledger account code exceeds 80 characters");
        }
        Objects.requireNonNull(accountClass, "accountClass must not be null");
        Objects.requireNonNull(currency, "currency must not be null");

        UUID id = UUID.randomUUID();
        LedgerAccountEntity entity = new LedgerAccountEntity(
                id,
                trimmedCode,
                accountClass,
                currency,
                BigDecimal.ZERO.setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN),
                allowNegative,
                Instant.now());
        try {
            ledgerAccountRepository.saveAndFlush(entity);
        } catch (DataIntegrityViolationException ex) {
            throw new IdempotencyConflictException("Ledger account code already exists");
        }
        return id;
    }

    @Override
    @Transactional
    public UUID postBalancedJournal(PostingCommand command) {
        Objects.requireNonNull(command, "PostingCommand must not be null");
        List<JournalLine> lines = command.lines();
        if (lines.size() < 2) {
            throw new BadRequestException("Journal must contain at least 2 lines");
        }

        String referenceId = command.referenceId().trim();
        String journalType = command.journalType().trim();
        if (referenceId.length() > 100) {
            throw new BadRequestException("referenceId exceeds 100 characters");
        }
        if (journalType.length() > 40) {
            throw new BadRequestException("journalType exceeds 40 characters");
        }
        String description = command.description();
        if (description != null && description.length() > 255) {
            description = description.substring(0, 255);
        }

        CurrencyCode currency = lines.getFirst().amount().currency();
        BigDecimal debitTotal = BigDecimal.ZERO.setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN);
        BigDecimal creditTotal = BigDecimal.ZERO.setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN);

        for (JournalLine line : lines) {
            if (line.amount().currency() != currency) {
                throw new BadRequestException("All journal lines must share a single currency");
            }
            if (!line.amount().isPositive()) {
                throw new BadRequestException("Journal line amount must be strictly positive");
            }
            BigDecimal lineAmount = line.amount().amount().setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN);
            if (lineAmount.compareTo(MAX_MONETARY_AMOUNT) >= 0) {
                throw new BadRequestException("Journal line amount exceeds maximum supported precision");
            }
            if (line.entryType() == EntryType.DEBIT) {
                debitTotal = debitTotal.add(lineAmount);
            } else {
                creditTotal = creditTotal.add(lineAmount);
            }
        }

        if (debitTotal.compareTo(MAX_MONETARY_AMOUNT) >= 0) {
            throw new BadRequestException("Journal total exceeds maximum supported precision");
        }
        if (debitTotal.compareTo(creditTotal) != 0) {
            throw new BadRequestException("Journal is not balanced: debits must equal credits");
        }

        List<UUID> sortedAccountIds = lines.stream()
                .map(JournalLine::ledgerAccountId)
                .distinct()
                .sorted()
                .toList();

        List<LedgerAccountEntity> lockedAccounts =
                ledgerAccountRepository.findAllByIdInOrderByIdAscForUpdate(sortedAccountIds);
        if (lockedAccounts.size() != sortedAccountIds.size()) {
            throw new BadRequestException("One or more ledger accounts do not exist");
        }

        Map<UUID, LedgerAccountEntity> accountsById = new HashMap<>(lockedAccounts.size());
        Map<UUID, BigDecimal> updatedBalances = new HashMap<>(lockedAccounts.size());
        for (LedgerAccountEntity account : lockedAccounts) {
            if (account.getCurrency() != currency) {
                throw new BadRequestException("Ledger account currency mismatch for " + account.getAccountCode());
            }
            accountsById.put(account.getId(), account);
            updatedBalances.put(account.getId(), account.getBalance().setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN));
        }

        for (JournalLine line : lines) {
            LedgerAccountEntity account = accountsById.get(line.ledgerAccountId());
            BigDecimal lineAmount = line.amount().amount().setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN);
            BigDecimal signedDelta = signedDelta(account.getAccountClass(), line.entryType(), lineAmount);
            BigDecimal newBalance = updatedBalances.get(account.getId()).add(signedDelta);
            updatedBalances.put(account.getId(), newBalance);
        }

        for (LedgerAccountEntity account : lockedAccounts) {
            BigDecimal newBalance = updatedBalances.get(account.getId()).setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN);
            if (!account.isAllowNegative() && newBalance.compareTo(BigDecimal.ZERO) < 0) {
                throw new InsufficientFundsException(
                        "Insufficient funds on ledger account " + account.getAccountCode());
            }
            account.setBalance(newBalance);
        }

        ledgerAccountRepository.saveAllAndFlush(lockedAccounts);

        Instant now = Instant.now();
        UUID journalId = UUID.randomUUID();
        JournalEntity journal = new JournalEntity(
                journalId,
                referenceId,
                journalType,
                currency,
                description,
                now);
        try {
            journalRepository.saveAndFlush(journal);
        } catch (DataIntegrityViolationException ex) {
            throw new IdempotencyConflictException(
                    "Duplicate journal for reference_id and journal_type");
        }

        List<LedgerEntryEntity> entries = new ArrayList<>(lines.size());
        for (JournalLine line : lines) {
            entries.add(new LedgerEntryEntity(
                    UUID.randomUUID(),
                    journalId,
                    line.ledgerAccountId(),
                    line.entryType(),
                    line.amount().amount().setScale(LEDGER_SCALE, RoundingMode.HALF_EVEN),
                    currency,
                    now));
        }
        ledgerEntryRepository.saveAllAndFlush(entries);

        String actorId = CorrelationContext.current()
                .map(CorrelationInfo::actorId)
                .map(UUID::toString)
                .orElse("SYSTEM");

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("journalId", journalId.toString());
        auditPayload.put("referenceId", referenceId);
        auditPayload.put("journalType", journalType);
        auditPayload.put("currency", currency.name());
        auditPayload.put("totalAmount", debitTotal.toPlainString());
        auditPayload.put("entryCount", entries.size());

        String shardKey = "LEDGER-" + Math.floorMod(referenceId.hashCode(), AUDIT_SHARD_COUNT);
        auditPublicApi.appendAuditEvent(
                shardKey,
                actorId,
                "JOURNAL_POSTED",
                jsonMapper.writeValueAsString(auditPayload));

        return journalId;
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal getLedgerBalance(UUID ledgerAccountId) {
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId must not be null");
        LedgerAccountEntity account = ledgerAccountRepository.findById(ledgerAccountId)
                .orElseThrow(() -> new BadRequestException("Ledger account not found"));
        return account.getBalance();
    }

    @Override
    @Transactional(readOnly = true)
    public UUID getSystemAccountId(String accountCode) {
        if (accountCode == null || accountCode.isBlank()) {
            throw new BadRequestException("accountCode must not be blank");
        }
        return ledgerAccountRepository.findByAccountCode(accountCode.trim())
                .map(LedgerAccountEntity::getId)
                .orElseThrow(() -> new IllegalStateException("System ledger account not found: " + accountCode));
    }

    private static BigDecimal signedDelta(AccountClass accountClass, EntryType entryType, BigDecimal amount) {
        return switch (accountClass) {
            case LIABILITY, REVENUE -> entryType == EntryType.CREDIT ? amount : amount.negate();
            case ASSET, SUSPENSE_CLEARING -> entryType == EntryType.DEBIT ? amount : amount.negate();
        };
    }
}
