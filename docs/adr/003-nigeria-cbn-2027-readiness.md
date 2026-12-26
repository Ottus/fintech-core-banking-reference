# ADR-003: Nigerian Regulatory & CBN 2027 Readiness

- **Status:** Accepted
- **Date:** 2026-12-25
- **Context:** Architectural alignment of `fintech-core-banking` with Central Bank of Nigeria (CBN) circulars, Nigerian statutory law, NIBSS payment rails, and Open Banking Nigeria standards.

---

## 1. Regulatory Mapping & Architectural Controls

| Mandate / Reference | Key Requirement & Deadline | Architectural Control in `fintech-core-banking` |
|---|---|---|
| **CBN Risk-Based Cybersecurity Framework for DMBs & PSBs (2024)** (`BSD/DIR/PUB/LAB/017/008`, May 2024) | MFA, RBAC/least privilege, annual penetration testing, quarterly vulnerability scans, 24/7 monitoring, board governance, and annual self-assessment by Feb 28 | Deny-by-default Spring Security (`anyRequest().denyAll()`), `RS256` JWT + refresh family reuse detection, atomic step-up OTP, non-superuser `app_runtime_role`, non-root read-only container (`uid=10001`), SpotBugs/FindSecBugs + `gitleaks` + Trivy + CycloneDX SBOM in CI |
| **CBN Data Localisation Circular** (`PSS/DIR/PUB/CIR/001/004`, Jun 15, 2026; effective **Jan 1, 2027**) | All Nigerian payment transaction data — production DBs, transaction logs, **backups, DR replicas, audit trails, and security logs** — must reside on physical servers inside Nigeria. Sets 25% issuing / 15% acquiring concentration caps (Dec 31, 2026) | Production deployment topology pins PostgreSQL primary, synchronous Multi-AZ/DR standby, `pgBackRest`/`WAL-G` WORM S3 Object Lock buckets, and SIEM/audit log sinks strictly to Nigerian in-country cloud/colocation regions; zero offshore replication (`docs/runbooks/pitr-failover.md`) |
| **CBN Baseline Standards for Automated AML Solutions** (`BSD/DIR/PUB/LAB/019/002`, Mar 10, 2026) | Mandatory bidirectional real-time integration between core banking and AML/transaction monitoring (CDD/KYC, risk scoring, sanctions screening, transaction monitoring, case management, **goAML** reporting, audit logging). Full compliance: **Sept 2027 (DMBs)** / **Mar 2028 (PSPs & OFIs)** | `fraud` module enforces fail-closed Redis Lua velocity caps per CBN KYC tier (`TIER_1`, `TIER_2`, `TIER_3`), persists structured `fraud.aml_alerts` with `goaml_report_code` and `rule_triggered` ready for bidirectional goAML export, and enforces Maker-Checker four-eyes SoD (`CHECK (maker_id <> checker_id)`) |
| **CBN Migration to ISO 20022 & Geo-Tagging** (`PSS/DIR/PUB/CIR/001/001`, Aug 2025) & **NIBSS NPS / NIP** | Mandatory ISO 20022 XML messaging for all payment transactions and terminal geo-tagging; NIBSS National Payment Stack (NPS, built on jPOS) replacing legacy NIP | `payment` module isolates rail specifics behind `PaymentGateway` (`MockNipAdapter` in MVP), enforces mandatory Name Enquiry validation (`NameEnquiryValidatorPort`), `PENDING_RECONCILIATION` + TSQ on network ambiguity, raw-body HMAC webhooks, and `InetAddressFilter.externalAddresses()` SSRF protection, enabling clean adapter addition for NIBSS NPS ISO 20022 XML |
| **CBN Cybersecurity Self-Assessment Tool (CSAT)** (`CMD/DIR/PUB/ESSD/001/2026`, Mar 30, 2026) | Structured cybersecurity governance, operational resilience, threat intelligence, and **72-hour incident response** reporting | `docs/runbooks/incident-response-72h.md` codifies severity classification, 72-hour regulatory escalation, NIP outbound kill-switch (`KillSwitchService`), bulk refresh-family revocation, and immutable `audit.audit_logs` forensic preservation |
| **Banks and Other Financial Institutions Act (BOFIA) 2020** | Licensing, prudential governance, statutory record retention, and CBN approval prior to core banking system changes | Strict double-entry ledger invariants, 10-year WORM PITR archive compatibility, and full change-control via `CODEOWNERS` on `ledger/`, `auth/`, `transfer/`, `payment/`, `db/migration/`, and `.github/workflows/` |
| **Nigeria Data Protection Act (NDPA) 2023** | Lawful processing, data minimization, encryption of personal data, data subject consent/revocation, and breach notification | `PiiMasker` masks account numbers, phones, and emails in logs and notifications; `auth.app_users` separates `nin_hmac_blind_index` and `nin_encrypted`; `openbanking.consents` enforces explicit `GRANTED` / `REVOKED` / `EXPIRED` consent lifecycle |
| **Cybercrimes (Amendment) Act 2024 (Sec. 8)** | Mandatory **NIN** verification prior to issuing debit/credit/ATM cards or electronic payment instruments | `AuthPublicApi.requireVerifiedNin(UUID userId)` enforces `NinStatus.VERIFIED` before regulated payment instrument/card issuance flows |

---

## 2. Strategic Interoperability Roadmap

1. **FAPI 2.0 Security Profile (OpenID Final, Feb 2025) via Keycloak:**
   - MVP uses stateless `RS256` JWTs (`kid`, `iss`, `aud`, `exp`, `nbf`, `jti`, `sid`), refresh token family rotation, and raw-body HMAC webhooks.
   - **No custom OAuth2/FAPI authorization server is hand-rolled.** For external TPP/partner federation under FAPI 2.0 (confidential clients with `mTLS`/`private_key_jwt`, PAR `RFC 9126`, PKCE `S256`, sender-constrained `DPoP`/`mTLS` tokens, `<= 60s` auth codes, `alg: none` banned), `auth` is designed to delegate token issuance to **Keycloak** configured with FAPI 2.0 profiles while preserving internal `AuthPublicApi` / Spring Security resource-server validation.
2. **Open Banking Nigeria & NIBSS OBR:**
   - `openbanking` defines an explicit `OpenBankingProvider` port (`MockMonoAdapter` in MVP using SSRF-filtered `RestClient`) and customer consent records (`openbanking.consents`) audited via `AuditPublicApi`, enabling drop-in integration with NIBSS Open Banking Registry (OBR) participants (e.g., Mono/Flutterwave) without leaking provider types into `wallet` or `ledger`.
3. **CBN Agent Banking & Cybersecurity Levy Readiness:**
   - Modular `PostingCommand` supports multi-line journals (`principal + fee + statutory levy`) so the 0.5% Cybersecurity Levy or agent commissions can be booked to dedicated `LIABILITY`/`REVENUE` GL accounts without altering core ledger invariants.
