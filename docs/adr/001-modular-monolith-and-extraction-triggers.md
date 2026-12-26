# ADR-001: Modular Monolith Architecture & Service Extraction Triggers

- **Status:** Accepted
- **Date:** 2026-12-25
- **Context:** `fintech-core-banking` (Java 25 LTS · Spring Boot `4.1.4` · Spring Modulith `2.1.3` · PostgreSQL 16)

---

## 1. Decision

`fintech-core-banking` is implemented as a **strictly bounded modular monolith** rather than premature distributed microservices. Nine domain modules plus one open shared kernel compose the system:

1. `shared` (`@ApplicationModule(type = OPEN)`) — `Money`, `CurrencyCode`, `CorrelationContext` (`ScopedValue`), `PiiMasker`, `GlobalExceptionHandler`, `HttpClientConfig` (`InetAddressFilter.externalAddresses()`).
2. `auth` — `RS256` asymmetric JWT issuance/validation, refresh-token family rotation with reuse detection, atomic OTP step-up, NIN verification gate.
3. `audit` — Tamper-evident sharded SHA-256 hash chain (`audit.audit_logs` + `audit.audit_chain_heads`) and formula-safe compliance export.
4. `ledger` — Append-only double-entry GL accounts, journals, entries, SPI reconciliation ports, and scheduled/on-demand reconciliation.
5. `fraud` — Fail-closed Redis Lua velocity limiter, global NIP outbound kill-switch, AML alert logging, and Maker-Checker four-eyes workflow.
6. `wallet` — Customer wallet aggregate, BOLA ownership enforcement, and funding orchestration.
7. `transfer` — Internal and outbound transfer state machine, ascending-ID pessimistic locking, scoped 3-layer idempotency, and transactional outbox.
8. `payment` — NIBSS NIP `PaymentGateway` (`MockNipAdapter`), Transaction Status Query (TSQ) settlement poller, raw-body HMAC webhook verification, and SSRF-safe `RestClient`.
9. `notification` — Manual-ACK RabbitMQ consumer with bounded retry, Dead-Letter Queue (`notification.dlq`), consumer idempotency, and PII masking.
10. `openbanking` — Open Banking Nigeria consent lifecycle (`OpenBankingProvider` + `MockMonoAdapter`) with strict BOLA and audit logging.

---

## 2. Boundary Enforcement Mechanisms

1. **Acyclic Compile-Time Dependency DAG:** Verified in CI via `ApplicationModules.of(FintechCoreApplication.class).verify()` and ArchUnit rules (`ModularityArchitectureTest`). Cycles and cross-module `..internal..` imports fail the build immediately.
2. **SPI Ports for Cross-Cutting Flows:** `ledger` defines `WalletBalanceSnapshotPort`, `SettledTransferSnapshotPort`, and `ExternalSettlementReportPort` implemented in `wallet.internal`, `transfer.internal`, and `payment.internal` respectively, keeping dependencies strictly acyclic.
3. **Database Schema Isolation:** Each module owns its dedicated PostgreSQL schema (`auth`, `wallet`, `ledger`, `transfer`, `payment`, `fraud`, `notification`, `audit`, `openbanking`) with zero cross-schema foreign keys. Reserved `NOLOGIN` per-module roles (`auth_app_role`, `ledger_app_role`, etc.) are provisioned in `V1` ahead of future service extraction.
4. **Transactional Event Bus:** Inter-module asynchronous decoupling uses `spring-modulith-starter-jdbc` (`public.event_publication` v2 schema) alongside module outbox records, ensuring at-least-once delivery without distributed 2PC.

---

## 3. Concrete Service Extraction Triggers

A module is extracted into an independent deployable service **only** when one or more measurable thresholds are sustained:

| Candidate Module | Trigger Condition | Extraction Path |
|---|---|---|
| `payment` (NIP / NPS Gateway) | Sustained > 500 req/s outbound TPS, NIBSS mTLS/jPOS ISO 8583/20022 socket affinity, or independent gateway SLA/patching cadence | Split on `OutboundTransferRequestedEvent` / `TransferPublicApi` + dedicated `payment` DB schema & `payment_app_role` |
| `notification` | Burst fan-out > 5,000 msg/s or third-party SMS/email provider throttling causing backpressure | Already isolated behind RabbitMQ (`notification.dlq`); deploy standalone consumer worker with `notification_app_role` |
| `fraud` / AML Engine | Real-time ML scoring latency > 15 ms p99 or regulatory mandate for isolated AML/goAML appliance | Extract behind `FraudCheckApi` gRPC/HTTP contract + dedicated Redis & `fraud_app_role` |
| `openbanking` | Independent TPP traffic isolation or dedicated FAPI 2.0 edge gateway (Keycloak) | Extract behind `OpenBankingProvider` + wallet read API with `openbanking_app_role` |

`ledger`, `wallet`, and `transfer` remain co-located as the transactional core until write contention on single-DB ACID transactions demonstrably saturates primary PostgreSQL IOPS after read-replica offloading and connection pooling optimization.
