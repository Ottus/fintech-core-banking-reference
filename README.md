# fintech-core-banking

**Production-patterned modular-monolith core-banking reference backend** built with **Java 25 LTS**, **Spring Boot 4.1.4**, **Spring Modulith 2.1.3**, **PostgreSQL 16** (100% Flyway DDL ownership, zero H2), **Redis 7**, and **RabbitMQ 3.13**.

Designed to model strict double-entry ledger math, deterministic concurrency control, zero-trust module & schema isolation, asymmetric `RS256` authentication, and selected **Central Bank of Nigeria (CBN) 2026–2027** engineering controls. **This repository is not a licensed bank, not legally certified as "CBN-compliant," and omits live regulated integrations listed in Section 6.**

---

## 1. Architecture Overview & Schema Isolation

The application is structured as an acyclic **Spring Modulith** containing **9 domain modules** plus an open `shared` kernel (`@ApplicationModule(type = OPEN)`). Each domain module owns an isolated PostgreSQL schema with **zero cross-schema foreign keys** and communicates synchronously via root-package public APIs/SPI ports or asynchronously via transactional events (`public.event_publication` v2 + `transfer.outbox_events` + RabbitMQ).

```mermaid
flowchart TD
    Client["Client / TPP / NIBSS Webhook"] -->|"RS256 JWT + CorrelationFilter (ScopedValue)"| Security["Spring Security (anyRequest().denyAll())"]

    Security --> Auth["auth module\nschema: auth"]
    Security --> Wallet["wallet module\nschema: wallet"]
    Security --> Transfer["transfer module\nschema: transfer"]
    Security --> Payment["payment module\nschema: payment"]
    Security --> Fraud["fraud module\nschema: fraud"]
    Security --> Audit["audit module\nschema: audit"]
    Security --> OpenBanking["openbanking module\nschema: openbanking"]

    Shared["shared (OPEN)\nMoney, CorrelationContext, PiiMasker, InetAddressFilter"] -.-> Auth & Wallet & Transfer & Payment & Fraud & Ledger["ledger module\nschema: ledger"] & Notification["notification module\nschema: notification"] & Audit & OpenBanking

    Transfer -->|"1. BOLA Check"| Wallet
    Transfer -->|"2. Fail-Closed Redis Lua + Kill-Switch"| Fraud
    Transfer -->|"3. Balanced Double-Entry + FOR UPDATE"| Ledger
    Transfer -->|"4. Name Enquiry SPI (NameEnquiryValidatorPort)"| Payment
    Transfer -->|"Transactional Outbox + Modulith Events"| Payment
    Transfer -->|"TransferCompletedEvent"| Notification

    Wallet -->|"WalletBalanceSnapshotPort"| Ledger
    Transfer -->|"SettledTransferSnapshotPort"| Ledger
    Payment -->|"ExternalSettlementReportPort"| Ledger
    Fraud -->|"ApprovalGrantedEvent"| Wallet

    Auth & Wallet & Transfer & Payment & Fraud & Notification & OpenBanking -->|"Tamper-Evident Hash Chain"| Audit
    Payment -->|"JdkClient + InetAddressFilter.externalAddresses()"| NIP["MockNipAdapter / NIBSS NIP & TSQ"]
    OpenBanking -->|"JdkClient + InetAddressFilter.externalAddresses()"| Mono["MockMonoAdapter / OBR"]
    Notification -->|"Manual ACK + Bounded Retry + DLQ"| RMQ["RabbitMQ (notification.dlq)"]
```

---

## 2. Module Inventory, Schemas & Extraction Triggers

Compile-time module boundaries and acyclic dependencies are enforced in CI via `ApplicationModules.of(FintechCoreApplication.class).verify()` and ArchUnit (`ModularityArchitectureTest`).

| Module | PostgreSQL Schema | Core Responsibility | Public API / Events / SPI Ports | Extraction Trigger (ADR-001) |
|---|---|---|---|---|
| `shared` | *(none)* | Immutable `Money` (`BigDecimal`, `HALF_EVEN`), `CurrencyCode`, Java 25 `ScopedValue` `CorrelationContext`, `PiiMasker`, RFC-7807 `GlobalExceptionHandler`, `InetAddressFilter.externalAddresses()` | Open kernel (`com.fintech.core.shared`) | Never extracted (shared value primitives & web filters) |
| `auth` | `auth` | `RS256` JWT issuance/validation, refresh-token family rotation + reuse detection, atomic step-up OTP, `NinStatus.VERIFIED` gate, deny-by-default `SecurityConfig` | `AuthPublicApi`, `AuthenticatedActor`, `Role`, `KycTier`, `NinStatus` | Extract to Keycloak / dedicated FAPI 2.0 AuthZ server for external TPP federation |
| `ledger` | `ledger` | Append-only double-entry GL accounts, journals, entries, signed balance enforcement, and scheduled/admin reconciliation | `LedgerPublicApi`, `PostingCommand`, `JournalLine`, `AccountClass`, `EntryType`, SPI ports (`WalletBalanceSnapshotPort`, `SettledTransferSnapshotPort`, `ExternalSettlementReportPort`) | Remains co-located in transactional core until primary IOPS saturate after read-replica offloading |
| `wallet` | `wallet` | Customer wallet aggregate (`ACTIVE`/`FROZEN`/`CLOSED`), service-layer BOLA enforcement (`403` anti-enumeration), wallet funding & freeze/unfreeze | `WalletPublicApi`, `WalletSummary`, `WalletStatus` | Remains co-located with `ledger` & `transfer` for single-DB ACID guarantees |
| `transfer` | `transfer` | Internal & NIP outbound transfers, ascending-ID `FOR UPDATE` locking, scoped `(actor_id, idempotency_key)` 3-layer idempotency, transactional outbox | `TransferPublicApi`, `TransferStatus`, `TransferCompletedEvent`, `OutboundTransferRequestedEvent`, `NameEnquiryValidatorPort` | Remains co-located with `ledger` & `wallet` |
| `payment` | `payment` | `MockNipAdapter` outbound settlement, Transaction Status Query (TSQ) poller & reversing-journal refunds, raw-body HMAC-SHA256 webhooks | `PaymentGateway`, `MockNipAdapter`, `NameEnquiryResult`, `NipTransferResult` | Sustained `> 500 req/s` outbound TPS, NIBSS mTLS/jPOS socket affinity, or independent rail SLA |
| `fraud` | `fraud` | Fail-closed Redis Lua velocity caps per CBN KYC tier, global NIP kill-switch, AML alerts (`goaml_report_code`), Maker-Checker four-eyes approvals | `FraudCheckApi`, `KillSwitchService`, `ApprovalGrantedEvent` | Real-time ML scoring `> 15 ms` p99 or dedicated AML/goAML appliance mandate |
| `notification` | `notification` | Manual-ACK RabbitMQ consumer, duplicate `event_id` deduplication, bounded retries to `notification.dlq`, mandatory PII masking | Listens to `TransferCompletedEvent` | Burst fan-out `> 5,000 msg/s` or SMS/email provider throttling |
| `audit` | `audit` | Sharded SHA-256 tamper-evident hash chain (`audit_chain_heads` + `audit_logs`) and formula-injection-safe CSV export | `AuditPublicApi` | Remains embedded; streams out-of-band to Nigeria-localized WORM SIEM |
| `openbanking` | `openbanking` | Consent lifecycle (`PENDING`/`GRANTED`/`REVOKED`/`EXPIRED`), masked account summary reads, `MockMonoAdapter` with BOLA & audit trail | `OpenBankingProvider`, `ConsentStatus`, `OpenBankingDtos` | Independent TPP traffic isolation or dedicated FAPI 2.0 edge gateway |

---

## 3. Security & Financial Invariants

- **Asymmetric `RS256` Auth & Deny-by-Default Security:** Access tokens pin `JWSAlgorithm.RS256` (`kid`, `iss`, `aud`, `exp`, `nbf`, `jti`, `sid`) and reject `alg: none`, `HS256` key-confusion, wrong `kid`/`iss`/`aud`, and revoked sessions. `SecurityConfig` ends with `.anyRequest().denyAll()`; `prod` fails fast if `JWT_PRIVATE_KEY_PEM` / `JWT_PUBLIC_KEY_PEM` are absent.
- **Refresh Rotation & Atomic OTP:** Replaying an already-rotated refresh token immediately revokes the entire `family_id`. Step-up OTPs use atomic single-statement conditional updates (`used_at IS NULL AND expires_at > now() AND attempts < 5`).
- **Service-Layer Anti-Enumeration BOLA:** Cross-owner and non-existent IDs on `/api/v1/wallets/{id}`, `/api/v1/transfers/{id}`, `/api/v1/transfers` (`sourceWalletId`), and `/api/v1/openbanking/**` uniformly return `403 Forbidden`.
- **Append-Only Double-Entry Ledger:** `ledger.forbid_mutation()` (`BEFORE UPDATE OR DELETE` trigger) prevents mutations on `ledger.ledger_entries`, `ledger.journals`, and `audit.audit_logs`. `CONSTRAINT TRIGGER trg_journal_zero_sum DEFERRABLE INITIALLY DEFERRED` asserts `SUM(DEBIT) - SUM(CREDIT) = 0` per `(journal_id, currency)` at `COMMIT`. `app_runtime_role` has zero DDL and zero `UPDATE`/`DELETE`/`TRUNCATE` privileges on append-only tables.
- **Deterministic Ascending-ID Locking:** Wallets (`min(src, dst)` -> `max(src, dst)`) and ledger accounts (ascending `UUID`) are locked `FOR UPDATE` prior to balance/status validation, eliminating TOCTOU double-spends and AB/BA deadlocks (`lock_timeout = '3s'`, `statement_timeout = '5s'`).
- **Scoped 3-Layer Idempotency:** `UNIQUE NULLS NOT DISTINCT (actor_id, idempotency_key)` with `INSERT ... ON CONFLICT DO NOTHING` in `REQUIRES_NEW`, SHA-256 request payload validation (`409` on mismatch including on `RETRYABLE` / expired leases), per-claim UUID fencing tokens (`claim_token`) preventing stale workers from overwriting reclaimed claims, lease expiry recovery (`pending_expires_at`), and `RETRYABLE` release on transient pre-commit `503` failures.
- **Fail-Closed Velocity & Maker-Checker SoD:** Redis Lua scripts enforce CBN KYC tier hourly/daily caps using UTC epoch-hour/epoch-day bucket keys captured at reservation time and fail closed (`503`) on Redis outage/timeout or ambiguous DB exceptions (`TransientDataAccessException`). Only definitively rolled-back transfers release daily amount reservations (guarded by single-use Lua reservation keys), while hourly attempt counts remain burned to resist balance-probing. `POST /api/v1/transfers` is strictly owner-only (`CUSTOMER`), velocity is keyed on the source wallet owner (not a caller), and `POST /api/v1/wallets/{id}/fund` requires an allowlisted, payload-bound, unexpired, single-use (`CONSUMED`) Maker-Checker approval with `maker_id <> checker_id` enforced in both Java and PostgreSQL `CHECK` constraints.
- **Step-Up OTP & OpenBanking Hardening:** Step-up OTPs bind `bound_payload_hash` atomically at verification time (preventing amount/destination swaps), NIN blind-index HMAC and AES-256-GCM encryption derive domain-separated subkeys, OpenBanking account reads require exact `accounts:read` scope tokens, and consent revocations lock rows `FOR UPDATE`.
- **Ledger Deduplication & Currency FKs:** `UNIQUE (reference_id, journal_type)` (`uq_journals_reference_type`) prevents duplicate postings, and composite foreign keys (`V12`) enforce `ledger_entries.currency = ledger_accounts.currency = journals.currency` in SQL.
- **Transactional Outbox & Multi-Pod TSQ:** Outbound transfers commit `DEBIT sender / CREDIT NIP_SUSPENSE_CLEARING_NGN` + `public.event_publication` + `transfer.outbox_events` atomically; `OutboxRelayService` publishes durable messages to RabbitMQ (`transfer.outbox.exchange` / `transfer.outbox.queue` + DLQ) before marking `PUBLISHED`. `NipOutboundListener` never re-dispatches on retry of an existing `nip_transactions` row, `NipSettlementPoller` claims due rows with `FOR UPDATE SKIP LOCKED` + lease timestamps, caps retries at `MAX_TSQ_ATTEMPTS = 20` (`next_tsq_at IS NOT NULL AND attempt_count < :maxAttempts`), and `NipWebhookController` cross-checks settled `amount`/`currency` against both `nip_transactions` and `transfer.transfers` before accepting the receipt.
- **SSRF & Webhook Hardening:** Outbound `RestClient` uses `JdkClientHttpRequestFactory` (`redirects: dont-follow`) with `InetAddressFilter.externalAddresses()` across all profiles. NIP webhooks validate `X-Nip-Timestamp` (`±300s`), constant-time `MessageDigest.isEqual` HMAC-SHA256 over `timestamp + "." + rawBodyBytes`, `webhook_event_id` uniqueness (`409` on replay), and `amount`/`currency` equality (`409` on mismatch).
- **Tamper-Evident Audit & Safe Exports:** Sharded SHA-256 hash chain using length-prefixed canonical serialization (`INSERT ... ON CONFLICT DO NOTHING` + `FOR UPDATE` head lock) + `SafeCsvExporter` neutralizing `=`, `+`, `-`, `@`, `\t`, `\r` formula prefixes.
- **CBN 2026–2027 Readiness:** Designed for CBN Risk-Based Cybersecurity Framework 2024 (`BSD/DIR/PUB/LAB/017/008`), CBN Data Localisation (`PSS/DIR/PUB/CIR/001/004`, effective Jan 1, 2027), CBN Automated AML + `goAML` (`BSD/DIR/PUB/LAB/019/002`), CBN ISO 20022/NPS (`PSS/DIR/PUB/CIR/001/001`), CBN CSAT 72-hr IR (`CMD/DIR/PUB/ESSD/001/2026`), Cybercrimes (Amendment) Act 2024 Sec. 8 (NIN gate), BOFIA 2020, and NDPA 2023.

---

## 4. Quickstart & Verification

### Prerequisites
- **Java 25 LTS** (Eclipse Temurin `25.0.5.102`; `mvnw.cmd` auto-detects JDK 25)
- **Docker Desktop** (used by Testcontainers for `.\mvnw.cmd clean verify` and by Docker Compose)

### Local Development
Start PostgreSQL 16, Redis 7, and RabbitMQ 3.13 (or use Compose infra services) and run with the `dev` profile (ephemeral in-memory `RS256` keys + Swagger UI enabled on `:8080/swagger-ui.html`):

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

### Hardened Docker Compose Runtime (`prod` profile, `app_runtime_role`)
In `prod` profile, Flyway runs out-of-band as the DDL owner (`flyway/flyway:12-alpine`) before `app` starts; the Spring Boot container connects strictly as non-superuser `app_runtime_role`, runs as `UID 10001` with `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`, and binds all host ports exclusively to `127.0.0.1`:

```powershell
# 1. Create local .env from template and populate strong secrets + RS256 PEM keys
Copy-Item .env.example .env
# Generate RS256 keypair (example using OpenSSL):
#   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
#   openssl rsa -pubout -in private.pem -out public.pem

# 2. Validate Compose configuration
docker compose config

# 3. Build image and start full stack with health checks
docker compose up -d --wait

# 4. Verify runtime hardening & prod endpoint lockdown
curl http://127.0.0.1:8081/actuator/health   # -> {"status":"UP"}
curl -i http://127.0.0.1:8081/actuator/env   # -> 404 Not Found
curl -i http://127.0.0.1:8080/swagger-ui.html # -> 401/403/404
```

### Exact Verification Commands

```powershell
# Full unit + Testcontainers integration + Modulith + ArchUnit + SpotBugs + CycloneDX SBOM
.\mvnw.cmd clean verify

# Standalone Java 25 SpotBugs + FindSecBugs check
.\mvnw.cmd spotbugs:check

# Container image build & non-root UID verification (must output uid=10001)
docker build -t fintech-core-banking:local .
docker run --rm --entrypoint id fintech-core-banking:local
```

---

## 5. Architecture Decision Records & Operational Runbooks

- [`docs/adr/001-modular-monolith-and-extraction-triggers.md`](docs/adr/001-modular-monolith-and-extraction-triggers.md) — Modular monolith DAG, schema isolation, and quantitative extraction triggers
- [`docs/adr/002-ledger-double-entry-locking-and-idempotency.md`](docs/adr/002-ledger-double-entry-locking-and-idempotency.md) — Double-entry ledger invariants, ascending-ID `FOR UPDATE` locking, and 3-layer scoped idempotency
- [`docs/adr/003-nigeria-cbn-2027-readiness.md`](docs/adr/003-nigeria-cbn-2027-readiness.md) — CBN 2024–2027 regulatory controls, Data Localisation, Automated AML/`goAML`, ISO 20022/NPS, NDPA 2023, and FAPI 2.0 Keycloak roadmap
- [`docs/runbooks/pitr-failover.md`](docs/runbooks/pitr-failover.md) — CS3306-01 Unit 6 & CBN Data Localisation PITR, WORM `pgBackRest`/`WAL-G`, Multi-AZ quorum (`RPO=0`, `RTO<=30s`), and side-by-side restore procedure
- [`docs/runbooks/incident-response-72h.md`](docs/runbooks/incident-response-72h.md) — CBN CSAT / NDPA 2023 72-hour escalation matrix, NIP kill-switch, refresh-family mass revocation, and `audit.audit_logs` hash-chain forensics

---

## 6. Scope Limits, Simulated Components & Non-Claims

To keep claims strictly honest against what is actually implemented and tested:

### What This Repository **Is Not**
- **Not a licensed financial institution or legally "CBN-compliant" platform.** Operational controls in code (double-entry math, reconciliation, audit hash chains, NIN gating) do **not** confer banking/PSSP licensing, trust-account legal structure, or regulatory approval.
- **Not a live payment switch or open-banking gateway.** `MockNipAdapter` and `MockMonoAdapter` are in-process simulators — there is no live NIBSS NIP/ISO 20022/mTLS/jPOS connection, sponsor-bank integration, or live Mono API traffic.
- **Not production-deployed infrastructure.** Cloud data residency (Nigeria-hosted primary, backups, DR, logs), Multi-AZ quorum, hardware HSM/KMS, external WORM SIEM shipping, Keycloak / FAPI 2.0 AuthZ server, and NDPA 2023 DPIA/DPO governance are documented in ADRs/runbooks only.

### Remaining Known Trade-Offs & Limitations
- **Single-JVM hot-wallet optimization:** `IdempotencyCoordinator`'s 1,024-stripe `ReentrantLock` array only reduces DB contention on one pod; multi-pod correctness relies strictly on PostgreSQL `FOR UPDATE` + ascending IDs.
- **Ledger trigger & lock trade-offs:** `ledger.check_journal_zero_sum()` executes `FOR EACH ROW` (PostgreSQL `DEFERRABLE INITIALLY DEFERRED` constraint triggers do not support `FOR EACH STATEMENT`), covered by `idx_ledger_entries_journal_currency` (`V12`). `auditPublicApi.appendAuditEvent(...)` runs synchronously inside the ledger transaction (trading lock hold time for atomic zero-gap audit trails).
- **Compensating Redis velocity release is best-effort:** Definitively rolled-back transfers invoke a single-use Lua script releasing only the original UTC daily amount bucket. If Redis itself is unreachable during cleanup, the warning is logged without masking the original `422`/`400`/`403`/`409` response.
- **Unscoped staff read endpoints & `outbox` consumer:** `ADMIN`/`TELLER` read endpoints (`GET /api/v1/wallets/{id}`, `GET /api/v1/transfers/{id}`) do not yet model branch/ticket scoping (staff write drains on `/api/v1/transfers` and unapproved `/api/v1/wallets/{id}/fund` are closed). `transfer.outbox.queue` receives durable broker messages from `OutboxRelayService` with no external downstream consumer bound in this single-repo demo.
- **TSQ escalation has no external paging:** Hitting `MAX_TSQ_ATTEMPTS = 20` stops polling (`next_tsq_at = NULL`), logs `ERROR`, and emits `NIP_TSQ_ESCALATED_MANUAL_REVIEW`, but is not wired to PagerDuty/Slack/ticketing.
