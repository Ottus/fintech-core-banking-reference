# Runbook: 72-Hour Security & Operational Incident Response

- **System:** `fintech-core-banking`
- **Regulatory Grounding:**
  - **CBN Cybersecurity Self-Assessment Tool (CSAT) (`CMD/DIR/PUB/ESSD/001/2026`, Mar 30, 2026):** Mandatory **72-hour regulatory incident response** & reporting workflow.
  - **CBN Risk-Based Cybersecurity Framework 2024 (`BSD/DIR/PUB/LAB/017/008`, May 2024):** Continuous monitoring, containment, CISO/board escalation, and forensic retention.
  - **Nigeria Data Protection Act (NDPA) 2023:** Breach notification to the Nigeria Data Protection Commission (NDPC) within **72 hours** of becoming aware of a personal data breach, plus affected data subject notification where high risk exists.
  - **CBN Baseline Standards for Automated AML Solutions (`BSD/DIR/PUB/LAB/019/002`, Mar 10, 2026):** Escalation of suspected fraud/money-laundering rings via `fraud.aml_alerts` and **goAML** Suspicious Transaction Reports (STRs).
  - **CBN Data Localisation (`PSS/DIR/PUB/CIR/001/004`, effective Jan 1, 2027):** All exported forensic logs, memory/heap artifacts, and SIEM archives remain strictly within Nigeria.

---

## 1. Severity Classification & 72-Hour Escalation Matrix

| Severity | Examples | Containment SLA | CBN / NDPC / Executive Escalation |
|---|---|---|---|
| **SEV-1 (Critical)** | Active unauthorized ledger/NIP drain, suspected signing key (`RS256` / `NIP_WEBHOOK_SECRET`) compromise, PII exfiltration (`auth.app_users` / NIN), audit hash-chain break | **<= 15 min** (Kill-switch + revocation) | CISO & Executive Lead at **T+1h**; Preliminary CBN CSAT & NDPC notice at **<= 24h**; Formal 72h Report at **<= 72h** |
| **SEV-2 (High)** | Brute-force / credential stuffing bypassing rate limits, Redis velocity outage, repeated webhook HMAC forgery, reconciliation drift > 0 | **<= 30 min** | CISO & Compliance Officer at **T+2h**; Assess CBN/NDPC reportability by **T+24h**; File within **72h** if confirmed |
| **SEV-3 (Medium)** | Single-customer BOLA attempt blocked (`403`), isolated DLQ poison spike, non-systemic TSQ delay | **<= 4 hours** | Security Ops & Compliance digest; internal postmortem within 5 business days |
| **SEV-4 (Low)** | Scanner false positive, non-exploitable dependency advisory | Next sprint | Standard engineering backlog |

### 72-Hour Regulatory Timeline
1. **T+0 to T+15m (Detect & Triage):** Assign Incident Commander (IC), open incident channel/ticket, capture UTC timestamp (`Instant.now()`) and `correlationId`s.
2. **T+15m to T+1h (Contain):** Execute Section 2 playbooks (NIP kill-switch, session/refresh-family revocation, wallet freezes). Do **not** restart or wipe compromised pods before preserving volatile state if forensics are needed.
3. **T+1h to T+4h (Forensic Snapshot & Scope):** Verify `audit.audit_logs` hash chains and run reconciliation (`Section 3`). Determine whether personal data (NDPA 2023) or payment rails (CBN CSAT) are impacted.
4. **T+4h to T+24h (Preliminary Regulatory Notice):** DPO & CISO submit initial advisory to CBN (per `CMD/DIR/PUB/ESSD/001/2026` / `BSD/DIR/PUB/LAB/017/008`) and NDPC (if PII impacted). File **goAML** STR (`BSD/DIR/PUB/LAB/019/002`) if illicit funds movement is identified.
5. **T+24h to T+72h (Formal 72-Hour Report & Recovery):** Deliver formal root-cause, blast-radius, containment proof, affected customer count, and remediation plan to CBN/NDPC within **72 hours** of detection.

---

## 2. Immediate Containment Playbooks

### Playbook A: Activate NIP Outbound Kill-Switch
When anomalous outbound payouts, compromised merchant credentials, or downstream NIP manipulation is suspected:
1. Activate the global NIP outbound kill-switch via `KillSwitchService.setNipOutboundHalted(true)` (requiring **Maker-Checker quorum** in production).
2. Confirm `POST /api/v1/transfers` for `NIP_OUTBOUND` fails closed with **`503 Service Unavailable`** and leaves `transfer.idempotency_records.status = 'RETRYABLE'` (zero ledger debits committed while halted).
3. Monitor `payment.nip_transactions` for any in-flight `PENDING_RECONCILIATION` items and allow `NipSettlementPoller` (TSQ) to settle or safely reverse via offsetting journals.

### Playbook B: Mass Session & Refresh-Token Family Revocation
When account takeover, stolen JWTs, or refresh-token replay is detected:
1. **Per-User Revocation:** Trigger `POST /api/v1/auth/logout-all` (or administrative revocation) to:
   - Increment `auth.app_users.token_version`
   - Set `auth.app_users.tokens_valid_after = now()`
   - Mark all rows in `auth.refresh_tokens` for the user/family as `revoked_at = now()`
2. **Global / Signing-Key Compromise (`RS256`):**
   - Generate a new RSA-2048/4096 keypair with a new `JWT_KEY_ID` (`kid`), deploy via Secrets Manager/KMS, and remove the compromised public key from verification allowlist to force immediate `401` across all active access tokens (max natural TTL: 10 minutes).
   - Rotate `NIP_WEBHOOK_SECRET` out-of-band with NIBSS/aggregator if webhook forgery is suspected.
3. **Wallet Containment:** Freeze compromised customer wallets via `POST /api/v1/wallets/{id}/freeze` (`ADMIN` or `COMPLIANCE_OFFICER`). Unfreezing requires a separate Checker under Maker-Checker SoD (`maker_id <> checker_id`).

---

## 3. Forensic Evidence & `audit.audit_logs` Preservation

`audit.audit_logs` is protected by PostgreSQL trigger `trg_audit_logs_immutable` (`ledger.forbid_mutation()`), and `app_runtime_role` holds only `SELECT, INSERT` privileges.

1. **Verify Hash-Chain Integrity Immediately:**
   - Invoke `AuditPublicApi.verifyChain(shardKey)` for all active shards to prove mathematically (`SHA-256(prevHash | shardKey | shardSeq | actorId | action | payloadHash | occurredAt)`) that no historical audit records were altered.
2. **Export Tamper-Evident Audit Evidence:**
   - Use `GET /api/v1/admin/audit/export` (`ADMIN`/`COMPLIANCE_OFFICER`), which applies `SafeCsvExporter` formula-injection neutralization, and store the export + SHA-256 digest in Nigeria-localized WORM S3 Object Lock evidence storage.
3. **Preserve Ledger & DB State:**
   - Capture read-only database snapshot / WAL archive LSN in Nigeria-localized WORM storage (`docs/runbooks/pitr-failover.md`).
   - Run `POST /api/v1/admin/reconciliation/run` to verify `wallet.balance == ledger_account.balance` and `SUM(DEBIT) == SUM(CREDIT)`.
4. **Preserve Container & Broker Artifacts:**
   - Collect structured JSON application logs (filtered by `correlationId`, verified free of raw PII/secrets via `PiiMasker`), RabbitMQ `notification.dlq` messages, and `fraud.aml_alerts` rows (`goaml_report_code`, `rule_triggered`).

---

## 4. Post-Incident Eradication, Recovery & Closure

- [ ] Root cause remediated (patched code/config, revoked compromised creds, updated `fraud.velocity_rules` / WAF rules).
- [ ] All `PENDING_RECONCILIATION` NIP transactions resolved via TSQ (`COMPLETED` or `FAILED_REFUNDED` reversing journal).
- [ ] `POST /api/v1/admin/reconciliation/run` passes with `drift_count = 0`.
- [ ] `AuditPublicApi.verifyChain(shardKey)` returns `true` for all shards.
- [ ] `KillSwitchService.setNipOutboundHalted(false)` lifted only after dual-control verification.
- [ ] Formal **72-hour CBN CSAT / NDPC / goAML** notifications filed and archived in Nigeria-localized compliance repository.
- [ ] Blameless postmortem completed with preventive CI/ArchUnit/SpotBugs regression test added.
