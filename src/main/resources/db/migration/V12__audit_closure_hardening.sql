-- V12: Audit closure hardening
-- 1. Single-use maker-checker consumption for high-risk actions (e.g. WALLET_FUND).
ALTER TABLE fraud.approval_requests
    DROP CONSTRAINT chk_approval_status;

ALTER TABLE fraud.approval_requests
    ADD CONSTRAINT chk_approval_status
        CHECK (status IN ('PENDING', 'APPROVED', 'CONSUMED', 'REJECTED', 'EXPIRED'));

ALTER TABLE fraud.approval_requests
    ADD COLUMN consumed_at TIMESTAMPTZ;

-- 2. Database-enforced currency consistency on double-entry ledger entries.
ALTER TABLE ledger.ledger_accounts
    ADD CONSTRAINT uq_ledger_accounts_id_currency UNIQUE (id, currency);

ALTER TABLE ledger.journals
    ADD CONSTRAINT uq_journals_id_currency UNIQUE (id, currency);

ALTER TABLE ledger.ledger_entries
    ADD CONSTRAINT fk_ledger_entries_account_currency
        FOREIGN KEY (ledger_account_id, currency)
            REFERENCES ledger.ledger_accounts (id, currency);

ALTER TABLE ledger.ledger_entries
    ADD CONSTRAINT fk_ledger_entries_journal_currency
        FOREIGN KEY (journal_id, currency)
            REFERENCES ledger.journals (id, currency);

-- 3. Covering index for deferred zero-sum trigger lookups per journal/currency.
CREATE INDEX idx_ledger_entries_journal_currency
    ON ledger.ledger_entries (journal_id, currency);
