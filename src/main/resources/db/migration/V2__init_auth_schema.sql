-- V2: Auth schema tables and least-privilege DML grants

CREATE TABLE auth.app_users
(
    id                   UUID PRIMARY KEY,
    email                VARCHAR(255) NOT NULL UNIQUE,
    password_hash        VARCHAR(255) NOT NULL,
    role                 VARCHAR(30)  NOT NULL,
    kyc_tier             VARCHAR(20)  NOT NULL,
    nin_status           VARCHAR(20)  NOT NULL,
    nin_hmac_blind_index CHAR(64),
    nin_encrypted        TEXT,
    token_version        BIGINT       NOT NULL DEFAULT 0,
    tokens_valid_after   TIMESTAMPTZ,
    cooldown_until       TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version              BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_app_users_role CHECK (role IN ('CUSTOMER', 'TELLER', 'ADMIN', 'COMPLIANCE_OFFICER')),
    CONSTRAINT chk_app_users_kyc_tier CHECK (kyc_tier IN ('TIER_1', 'TIER_2', 'TIER_3')),
    CONSTRAINT chk_app_users_nin_status CHECK (nin_status IN ('UNVERIFIED', 'PENDING', 'VERIFIED'))
);

CREATE TABLE auth.refresh_tokens
(
    id              UUID PRIMARY KEY,
    user_id         UUID        NOT NULL REFERENCES auth.app_users (id),
    family_id       UUID        NOT NULL,
    token_hash      CHAR(64)    NOT NULL UNIQUE,
    rotated_from_id UUID,
    revoked_at      TIMESTAMPTZ,
    expires_at      TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_refresh_tokens_user_id ON auth.refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_family_id ON auth.refresh_tokens (family_id);

CREATE TABLE auth.otp_tokens
(
    id                 UUID PRIMARY KEY,
    user_id            UUID        NOT NULL REFERENCES auth.app_users (id),
    purpose            VARCHAR(40) NOT NULL,
    code_hash          CHAR(64)    NOT NULL,
    bound_payload_hash CHAR(64),
    attempts           INT         NOT NULL DEFAULT 0,
    used_at            TIMESTAMPTZ,
    expires_at         TIMESTAMPTZ NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_otp_tokens_user_id ON auth.otp_tokens (user_id);

GRANT SELECT, INSERT, UPDATE
    ON auth.app_users, auth.refresh_tokens, auth.otp_tokens
    TO app_runtime_role;
