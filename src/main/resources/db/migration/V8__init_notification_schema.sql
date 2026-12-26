-- V8: Notification schema and idempotent notification delivery table

CREATE TABLE IF NOT EXISTS notification.notifications
(
    id               UUID         PRIMARY KEY,
    event_id         VARCHAR(120) NOT NULL UNIQUE,
    recipient_masked VARCHAR(100) NOT NULL,
    channel          VARCHAR(20)  NOT NULL,
    subject          VARCHAR(150),
    body_masked      TEXT         NOT NULL,
    status           VARCHAR(20)  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_notifications_created_at
    ON notification.notifications (created_at DESC);

GRANT SELECT, INSERT, UPDATE
    ON notification.notifications
    TO app_runtime_role;
