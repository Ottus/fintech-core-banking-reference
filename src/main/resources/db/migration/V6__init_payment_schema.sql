-- V6: Payment schema (NIP outbound transactions and idempotent webhook receipts)

CREATE TABLE payment.nip_transactions
(
    id                  UUID           PRIMARY KEY,
    transfer_id         UUID           NOT NULL UNIQUE,
    nip_session_id      VARCHAR(100),
    name_enquiry_ref    VARCHAR(100),
    dest_bank_code      VARCHAR(10)    NOT NULL,
    dest_account_number VARCHAR(20)    NOT NULL,
    amount              NUMERIC(19, 2) NOT NULL,
    currency            CHAR(3)        NOT NULL,
    status              VARCHAR(30)    NOT NULL,
    attempt_count       INT            NOT NULL DEFAULT 0,
    next_tsq_at         TIMESTAMPTZ,
    last_error          VARCHAR(255),
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT chk_nip_tx_amount_positive CHECK (amount > 0.00),
    CONSTRAINT chk_nip_tx_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_nip_tx_status CHECK (status IN ('PENDING', 'SUCCESS', 'FAILED', 'PENDING_RECONCILIATION')),
    CONSTRAINT chk_nip_tx_attempt_non_negative CHECK (attempt_count >= 0)
);

CREATE INDEX idx_nip_transactions_tsq
    ON payment.nip_transactions (status, next_tsq_at)
    WHERE status IN ('PENDING', 'PENDING_RECONCILIATION');

CREATE INDEX idx_nip_transactions_status_updated
    ON payment.nip_transactions (status, updated_at);

CREATE TABLE payment.webhook_events
(
    id               UUID         PRIMARY KEY,
    webhook_event_id VARCHAR(120) NOT NULL UNIQUE,
    payload_hash     CHAR(64)     NOT NULL,
    received_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT, UPDATE
    ON payment.nip_transactions, payment.webhook_events
    TO app_runtime_role;
