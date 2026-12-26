-- V3: Ledger schema, double-entry immutability & zero-sum constraint triggers, system GL seeds, and least-privilege grants

CREATE TABLE ledger.ledger_accounts
(
    id             UUID           PRIMARY KEY,
    account_code   VARCHAR(80)    NOT NULL UNIQUE,
    account_class  VARCHAR(30)    NOT NULL,
    currency       CHAR(3)        NOT NULL,
    balance        NUMERIC(19, 4) NOT NULL DEFAULT 0.0000,
    allow_negative BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version        BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT chk_ledger_accounts_class CHECK (account_class IN ('ASSET', 'LIABILITY', 'REVENUE', 'SUSPENSE_CLEARING')),
    CONSTRAINT chk_ledger_accounts_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_ledger_accounts_balance CHECK (allow_negative OR balance >= 0.0000)
);

CREATE TABLE ledger.journals
(
    id           UUID         PRIMARY KEY,
    reference_id VARCHAR(100) NOT NULL,
    journal_type VARCHAR(40)  NOT NULL,
    currency     CHAR(3)      NOT NULL,
    description  VARCHAR(255),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_journals_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE INDEX idx_journals_reference_id ON ledger.journals (reference_id);

CREATE TABLE ledger.ledger_entries
(
    id                UUID           PRIMARY KEY,
    journal_id        UUID           NOT NULL REFERENCES ledger.journals (id),
    ledger_account_id UUID           NOT NULL REFERENCES ledger.ledger_accounts (id),
    entry_type        VARCHAR(10)    NOT NULL,
    amount            NUMERIC(19, 4) NOT NULL,
    currency          CHAR(3)        NOT NULL,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT chk_ledger_entries_type CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_ledger_entries_amount CHECK (amount > 0.0000),
    CONSTRAINT chk_ledger_entries_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE INDEX idx_ledger_entries_journal_id ON ledger.ledger_entries (journal_id);
CREATE INDEX idx_ledger_entries_account_id ON ledger.ledger_entries (ledger_account_id);

CREATE OR REPLACE FUNCTION ledger.forbid_mutation()
    RETURNS TRIGGER AS
$$
BEGIN
    RAISE EXCEPTION 'Append-only table %.% does not allow %', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP
        USING ERRCODE = '42501';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_entries_immutable
    BEFORE UPDATE OR DELETE
    ON ledger.ledger_entries
    FOR EACH ROW
EXECUTE FUNCTION ledger.forbid_mutation();

CREATE TRIGGER trg_journals_immutable
    BEFORE UPDATE OR DELETE
    ON ledger.journals
    FOR EACH ROW
EXECUTE FUNCTION ledger.forbid_mutation();

CREATE OR REPLACE FUNCTION ledger.check_journal_zero_sum()
    RETURNS TRIGGER AS
$$
DECLARE
    v_count BIGINT;
    v_net   NUMERIC(19, 4);
BEGIN
    SELECT COUNT(*),
           COALESCE(SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END), 0.0000)
    INTO v_count, v_net
    FROM ledger.ledger_entries
    WHERE journal_id = NEW.journal_id
      AND currency = NEW.currency;

    IF v_count < 2 THEN
        RAISE EXCEPTION 'Journal % (%): expected at least 2 entries, found %', NEW.journal_id, NEW.currency, v_count
            USING ERRCODE = '23514';
    END IF;

    IF v_net <> 0.0000 THEN
        RAISE EXCEPTION 'Journal % (%): unbalanced entries, net debit minus credit = %', NEW.journal_id, NEW.currency, v_net
            USING ERRCODE = '23514';
    END IF;

    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_journal_zero_sum
    AFTER INSERT
    ON ledger.ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW
EXECUTE FUNCTION ledger.check_journal_zero_sum();

INSERT INTO ledger.ledger_accounts (id, account_code, account_class, currency, balance, allow_negative)
VALUES ('10000000-0000-4000-8000-000000000001', 'SETTLEMENT_MAIN_NGN', 'ASSET', 'NGN', 0.0000, TRUE),
       ('10000000-0000-4000-8000-000000000002', 'NIP_SUSPENSE_CLEARING_NGN', 'SUSPENSE_CLEARING', 'NGN', 0.0000, TRUE),
       ('10000000-0000-4000-8000-000000000003', 'FEE_REVENUE_NGN', 'REVENUE', 'NGN', 0.0000, FALSE);

GRANT SELECT, INSERT ON ledger.ledger_entries, ledger.journals TO app_runtime_role;
REVOKE UPDATE, DELETE, TRUNCATE ON ledger.ledger_entries, ledger.journals FROM app_runtime_role, PUBLIC;
GRANT SELECT, INSERT, UPDATE ON ledger.ledger_accounts TO app_runtime_role;
