# ADR-002: Double-Entry Ledger, Ascending Pessimistic Locking & Scoped 3-Layer Idempotency

- **Status:** Accepted
- **Date:** 2026-12-25
- **Context:** Preventing double-spend, AB/BA deadlocks, silent rounding drift, and idempotency hijack/race defects in `ledger`, `wallet`, and `transfer`.

---

## 1. Double-Entry Append-Only Ledger

### Decision
All balance changes in the core must flow through a balanced double-entry journal in the `ledger` schema:

1. **Signed Balance Convention:**
   - **Credit-normal accounts** (`LIABILITY`, `REVENUE`): `signedDelta = CREDIT ? +amount : -amount`. Customer wallet ledger accounts are `LIABILITY` (`allow_negative = FALSE`), ensuring `wallet.wallets.balance == ledger.ledger_accounts.balance == SUM(CREDIT - DEBIT)`.
   - **Debit-normal / Clearing accounts** (`ASSET`, `SUSPENSE_CLEARING`): `signedDelta = DEBIT ? +amount : -amount`. System clearing accounts (`SETTLEMENT_MAIN_NGN`, `NIP_SUSPENSE_CLEARING_NGN`) have `allow_negative = TRUE`.
2. **Database-Enforced Immutability & Zero-Sum:**
   - `ledger.forbid_mutation()` `BEFORE UPDATE OR DELETE` trigger blocks all mutations on `ledger.ledger_entries` and `ledger.journals`.
   - `CONSTRAINT TRIGGER trg_journal_zero_sum AFTER INSERT ON ledger.ledger_entries DEFERRABLE INITIALLY DEFERRED` verifies at `COMMIT` that every `(journal_id, currency)` has `COUNT(*) >= 2` and `SUM(DEBIT) - SUM(CREDIT) = 0`.
   - `app_runtime_role` holds only `SELECT, INSERT` on `ledger_entries` and `journals` (`UPDATE, DELETE, TRUNCATE` revoked).
3. **Monetary Precision:**
   - `float` and `double` are prohibited in financial packages (enforced by ArchUnit).
   - `Money` validates exact currency scale (`NGN`: 2 dp) at the boundary, rejecting excessive precision (e.g., `100.004 NGN`) rather than silently truncating, and uses `RoundingMode.HALF_EVEN`.
4. **Reversals:**
   - Failed outbound NIP transfers confirmed via TSQ post a **new offsetting double-entry journal** (`DEBIT NIP_SUSPENSE_CLEARING_NGN / CREDIT customer_wallet`) and transition status via CAS to `FAILED_REFUNDED`; original debit entries are never altered.

---

## 2. Deterministic Ascending-ID Pessimistic Locking

### Decision
To prevent TOCTOU double-spend and AB/BA cross-transfer deadlocks:
- Before debiting or transferring, `LedgerService` and `TransferService` acquire `SELECT ... FOR UPDATE` (`PESSIMISTIC_WRITE`) row locks in **strictly ascending ID order**:
  - Wallets: `min(sourceWalletId, destWalletId)` then `max(sourceWalletId, destWalletId)`.
  - Ledger accounts: ascending `UUID` order across all lines in the journal.
- `wallet.status == ACTIVE` and sufficient balance are verified **only after** acquiring the `FOR UPDATE` lock.
- HikariCP `connection-init-sql` sets `statement_timeout = '5s'`, `lock_timeout = '3s'`, and `idle_in_transaction_session_timeout = '10s'` to prevent unbounded lock waits.

---

## 3. Scoped `(actor_id, idempotency_key)` 3-Layer Idempotency

### Decision
Transfer idempotency is scoped per authenticated actor (`UNIQUE NULLS NOT DISTINCT (actor_id, idempotency_key)`) so one actor cannot probe, hijack, or block another actor's key:

1. **BOLA Pre-Check:** Ownership of `sourceWalletId` is verified **before** `tryClaim`, returning `403 Forbidden` for foreign or non-existent wallets to eliminate enumeration.
2. **Layer 1 — Atomic Lease Claim (`REQUIRES_NEW`):** `IdempotencyService.tryClaim(actorId, key, requestSha256)` executes `INSERT ... ON CONFLICT (actor_id, idempotency_key) DO NOTHING` with a bounded `pending_expires_at` lease. Concurrent losers never raise uncaught SQLState `23505`.
   - `COMPLETED` / `FAILED` with matching `request_hash` → replay cached `http_status` + `response_snapshot`.
   - `COMPLETED` / `FAILED` with mismatched `request_hash` → `409 Conflict`.
   - Active `PENDING` (`pending_expires_at > now()`) → `409 Conflict`.
   - `RETRYABLE` or expired `PENDING` (`pending_expires_at <= now()`) → atomically reclaimed in `REQUIRES_NEW`, refreshing `request_hash` and `pending_expires_at`.
3. **Layer 2 — Transactional Ledger & Outbox:** Transfer execution commits wallet debits, balanced journal, transfer row, `transfer.outbox_events`, and Modulith `public.event_publication` in one ACID transaction before any outbound NIP call.
4. **Layer 3 — Outcome Finalization (`REQUIRES_NEW`):**
   - Terminal success (`201`/`202`) or terminal domain rejection (e.g., `InsufficientFundsException` `422`) persists `COMPLETED`/`FAILED` with response snapshot.
   - Retryable pre-commit infrastructure failure (`FraudCheckApi` `503`, `KillSwitchService` `503`, transient `lock_timeout`) calls `releaseRetryableClaim(...)` (`status = 'RETRYABLE'`), allowing safe client retry with the exact same `Idempotency-Key`.
