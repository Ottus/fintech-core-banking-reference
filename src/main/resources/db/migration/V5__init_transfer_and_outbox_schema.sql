-- V5: Transfer, Idempotency, and Outbox tables and least-privilege DML grants

CREATE TABLE transfer.transfers
(
    id                  UUID           PRIMARY KEY,
    idempotency_key     VARCHAR(100)   NOT NULL,
    actor_id            UUID           NOT NULL,
    transfer_type       VARCHAR(20)    NOT NULL,
    source_wallet_id    BIGINT         NOT NULL,
    dest_wallet_id      BIGINT,
    dest_bank_code      VARCHAR(10),
    dest_account_number VARCHAR(20),
    amount              NUMERIC(19, 2) NOT NULL,
    fee                 NUMERIC(19, 2) NOT NULL DEFAULT 0.00,
    currency            CHAR(3)        NOT NULL,
    status              VARCHAR(30)    NOT NULL,
    fencing_token       BIGINT         NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version             BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT chk_transfers_amount_positive CHECK (amount > 0.00),
    CONSTRAINT chk_transfers_fee_non_negative CHECK (fee >= 0.00),
    CONSTRAINT chk_transfers_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_transfers_type CHECK (transfer_type IN ('INTERNAL', 'NIP_OUTBOUND')),
    CONSTRAINT chk_transfers_status CHECK (status IN (
        'PENDING',
        'PROCESSING',
        'COMPLETED',
        'FAILED',
        'FAILED_REFUNDED',
        'PENDING_RECONCILIATION',
        'REVERSED'
    )),
    CONSTRAINT uq_transfers_actor_idempotency UNIQUE (actor_id, idempotency_key),
    CONSTRAINT chk_transfers_type_mutual_exclusivity CHECK (
        (transfer_type = 'INTERNAL'
            AND dest_wallet_id IS NOT NULL
            AND source_wallet_id <> dest_wallet_id
            AND dest_bank_code IS NULL
            AND dest_account_number IS NULL)
        OR
        (transfer_type = 'NIP_OUTBOUND'
            AND dest_wallet_id IS NULL
            AND dest_bank_code IS NOT NULL
            AND dest_account_number IS NOT NULL)
    )
);

CREATE INDEX idx_transfers_actor_created
    ON transfer.transfers (actor_id, created_at DESC);

CREATE INDEX idx_transfers_type_status_updated
    ON transfer.transfers (transfer_type, status, updated_at);

CREATE TABLE transfer.idempotency_records
(
    id                 UUID         PRIMARY KEY,
    actor_id           UUID         NOT NULL,
    idempotency_key    VARCHAR(100) NOT NULL,
    request_hash       CHAR(64)     NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    http_status        INT,
    response_snapshot  JSONB,
    pending_expires_at TIMESTAMPTZ,
    expires_at         TIMESTAMPTZ  NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_idempotency_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED', 'RETRYABLE')),
    CONSTRAINT uq_actor_idempotency UNIQUE NULLS NOT DISTINCT (actor_id, idempotency_key)
);

CREATE TABLE transfer.outbox_events
(
    id              UUID         PRIMARY KEY,
    aggregate_type  VARCHAR(60)  NOT NULL,
    aggregate_id    VARCHAR(100) NOT NULL,
    event_type      VARCHAR(120) NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    retry_count     INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT chk_outbox_retry_non_negative CHECK (retry_count >= 0)
);

CREATE INDEX idx_outbox_events_status_next_attempt
    ON transfer.outbox_events (status, next_attempt_at);

GRANT SELECT, INSERT, UPDATE
    ON transfer.transfers, transfer.idempotency_records, transfer.outbox_events
    TO app_runtime_role;
