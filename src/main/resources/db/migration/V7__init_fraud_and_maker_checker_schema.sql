-- V7: Fraud velocity rules, AML alerts, and Maker-Checker approval requests

CREATE TABLE fraud.velocity_rules
(
    id                UUID           PRIMARY KEY,
    kyc_tier          VARCHAR(20)    NOT NULL UNIQUE,
    max_single_amount NUMERIC(19, 2) NOT NULL,
    daily_amount_cap  NUMERIC(19, 2) NOT NULL,
    hourly_tx_count   INT            NOT NULL,
    CONSTRAINT chk_velocity_kyc_tier CHECK (kyc_tier IN ('TIER_1', 'TIER_2', 'TIER_3')),
    CONSTRAINT chk_velocity_single_positive CHECK (max_single_amount > 0.00),
    CONSTRAINT chk_velocity_daily_positive CHECK (daily_amount_cap > 0.00),
    CONSTRAINT chk_velocity_hourly_positive CHECK (hourly_tx_count > 0)
);

CREATE TABLE fraud.aml_alerts
(
    id                UUID        PRIMARY KEY,
    alert_type        VARCHAR(50) NOT NULL,
    actor_id          UUID,
    transfer_id       UUID,
    risk_score        INT         NOT NULL,
    rule_triggered    VARCHAR(80) NOT NULL,
    goaml_report_code VARCHAR(30),
    status            VARCHAR(20) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_aml_risk_score CHECK (risk_score >= 0 AND risk_score <= 100),
    CONSTRAINT chk_aml_status CHECK (status IN ('OPEN', 'REVIEWED', 'REPORTED', 'DISMISSED'))
);

CREATE INDEX idx_aml_alerts_actor_created
    ON fraud.aml_alerts (actor_id, created_at DESC);

CREATE TABLE fraud.approval_requests
(
    id          UUID         PRIMARY KEY,
    action_type VARCHAR(50)  NOT NULL,
    target_id   VARCHAR(100) NOT NULL,
    payload     JSONB        NOT NULL,
    maker_id    UUID         NOT NULL,
    checker_id  UUID,
    status      VARCHAR(20)  NOT NULL,
    expires_at  TIMESTAMPTZ  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    decided_at  TIMESTAMPTZ,
    CONSTRAINT chk_approval_maker_not_checker CHECK (checker_id IS NULL OR maker_id <> checker_id),
    CONSTRAINT chk_approval_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))
);

CREATE INDEX idx_approval_requests_status_expires
    ON fraud.approval_requests (status, expires_at);

INSERT INTO fraud.velocity_rules (id, kyc_tier, max_single_amount, daily_amount_cap, hourly_tx_count)
VALUES ('00000000-0000-0000-0000-000000000101', 'TIER_1', 50000.00, 300000.00, 200),
       ('00000000-0000-0000-0000-000000000102', 'TIER_2', 500000.00, 2000000.00, 500),
       ('00000000-0000-0000-0000-000000000103', 'TIER_3', 5000000.00, 20000000.00, 1000)
ON CONFLICT (kyc_tier) DO NOTHING;

GRANT SELECT, INSERT, UPDATE
    ON fraud.velocity_rules, fraud.aml_alerts, fraud.approval_requests
    TO app_runtime_role;
