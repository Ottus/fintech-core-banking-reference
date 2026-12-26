-- V4: Wallet schema and least-privilege grants

CREATE TABLE wallet.wallets
(
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    public_id         UUID           NOT NULL UNIQUE,
    owner_user_id     UUID           NOT NULL,
    ledger_account_id UUID           NOT NULL UNIQUE,
    currency          CHAR(3)        NOT NULL,
    balance           NUMERIC(19, 2) NOT NULL DEFAULT 0.00,
    status            VARCHAR(20)    NOT NULL,
    kyc_tier          VARCHAR(20)    NOT NULL,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version           BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT chk_wallets_balance_non_negative CHECK (balance >= 0.00),
    CONSTRAINT chk_wallets_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_wallets_status CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    CONSTRAINT chk_wallets_kyc_tier CHECK (kyc_tier IN ('TIER_1', 'TIER_2', 'TIER_3'))
);

CREATE INDEX idx_wallets_owner_user_id ON wallet.wallets (owner_user_id);

GRANT SELECT, INSERT, UPDATE ON wallet.wallets TO app_runtime_role;
GRANT USAGE, SELECT ON SEQUENCE wallet.wallets_id_seq TO app_runtime_role;
