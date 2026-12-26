-- V11: Adversarial audit hardening
-- L-1: Prevent duplicate ledger journal postings for the same (reference_id, journal_type).
ALTER TABLE ledger.journals
    ADD CONSTRAINT uq_journals_reference_type UNIQUE (reference_id, journal_type);

-- T-1: Fencing token for idempotency claims so stale paused workers cannot overwrite a reclaimed row.
ALTER TABLE transfer.idempotency_records
    ADD COLUMN claim_token UUID;
