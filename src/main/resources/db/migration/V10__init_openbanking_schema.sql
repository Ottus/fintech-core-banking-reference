-- V10: OpenBanking schema tables and least-privilege DML grants

CREATE TABLE openbanking.consents
(
    id                    UUID PRIMARY KEY,
    customer_user_id      UUID         NOT NULL,
    tpp_id                VARCHAR(80)  NOT NULL,
    scopes                VARCHAR(255) NOT NULL,
    status                VARCHAR(20)  NOT NULL,
    provider_token_masked VARCHAR(100),
    expires_at            TIMESTAMPTZ  NOT NULL,
    revoked_at            TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_consents_status CHECK (status IN ('PENDING', 'GRANTED', 'REVOKED', 'EXPIRED'))
);

CREATE INDEX idx_consents_customer_user_id ON openbanking.consents (customer_user_id);
CREATE INDEX idx_consents_customer_tpp ON openbanking.consents (customer_user_id, tpp_id);

GRANT SELECT, INSERT, UPDATE
    ON openbanking.consents
    TO app_runtime_role;
