-- V9: Tamper-evident hash-chained audit logs and ledger reconciliation runs

CREATE TABLE IF NOT EXISTS audit.audit_chain_heads
(
    shard_key      VARCHAR(32) PRIMARY KEY,
    last_shard_seq BIGINT      NOT NULL DEFAULT 0,
    last_hash      CHAR(64)    NOT NULL
);

CREATE TABLE IF NOT EXISTS audit.audit_logs
(
    id           UUID        PRIMARY KEY,
    shard_key    VARCHAR(32) NOT NULL,
    shard_seq    BIGINT      NOT NULL,
    prev_hash    CHAR(64)    NOT NULL,
    entry_hash   CHAR(64)    NOT NULL,
    actor_id     VARCHAR(64) NOT NULL,
    action       VARCHAR(80) NOT NULL,
    payload_hash CHAR(64)    NOT NULL,
    occurred_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_audit_logs_shard_seq UNIQUE (shard_key, shard_seq)
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_occurred_at
    ON audit.audit_logs (occurred_at DESC);

DROP TRIGGER IF EXISTS trg_audit_logs_immutable ON audit.audit_logs;
CREATE TRIGGER trg_audit_logs_immutable
    BEFORE UPDATE OR DELETE ON audit.audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION ledger.forbid_mutation();

CREATE TABLE IF NOT EXISTS ledger.reconciliation_runs
(
    id               UUID        PRIMARY KEY,
    run_window_start TIMESTAMPTZ NOT NULL,
    run_window_end   TIMESTAMPTZ NOT NULL,
    status           VARCHAR(30) NOT NULL,
    drift_count      INT         NOT NULL DEFAULT 0,
    details          JSONB       NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_reconciliation_window UNIQUE (run_window_start, run_window_end)
);

GRANT SELECT, INSERT ON audit.audit_logs TO app_runtime_role;
REVOKE UPDATE, DELETE, TRUNCATE ON audit.audit_logs FROM app_runtime_role, PUBLIC;

GRANT SELECT, INSERT, UPDATE
    ON audit.audit_chain_heads, ledger.reconciliation_runs
    TO app_runtime_role;
