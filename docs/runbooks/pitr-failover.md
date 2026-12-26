# Runbook: PostgreSQL PITR, Multi-AZ Quorum HA & Cross-AZ/DR Failover

- **System:** `fintech-core-banking` (PostgreSQL 16, 9 isolated schemas + `public` Modulith event registry)
- **Standards & Regulatory Grounding:**
  - **CS3306-01 Unit 6:** Backup/PITR/HA/DR Architecture (Weekly Full + Hourly Diff + 5-min Log Backups, 4 PITR Prerequisites, Side-by-Side Restore, Quorum HA, Contained Logins)
  - **CBN Data Localisation Circular (`PSS/DIR/PUB/CIR/001/004`, Jun 15, 2026; effective Jan 1, 2027):** All payment transaction data — production DBs, WAL archives, backups, DR standbys, audit trails, and SIEM logs — **must reside exclusively on physical infrastructure inside Nigeria**. Zero offshore replication or foreign backup buckets are permitted.
  - **BOFIA 2020:** Statutory record retention (10-year Long-Term Retention archive).

---

## 1. Backup, Retention & Nigeria Data Localisation Architecture

| Tier / Control | Configuration | Compliance Mapping |
|---|---|---|
| **Backup Engine** | `pgBackRest` or `WAL-G` (physical block-level + WAL). **Never** rely solely on logical `pg_dump` for live banking consistency. | CS3306-01 Unit 6 |
| **Schedule** | **Weekly Full** (Sunday 01:00 UTC) + **Hourly Differential** + **Continuous WAL archiving** (`archive_timeout = 300s` / max 5-min RPO on archive tier) | CS3306-01 Unit 6 |
| **Hot PITR Window** | **35 days** of continuous WAL + diffs for rapid point-in-time recovery | CS3306-01 Unit 6 |
| **Long-Term Retention (LTR)** | **10 years** (monthly + yearly sealed snapshots in Vault/Object Lock) | BOFIA 2020 / CBN |
| **Storage Target** | **S3-compatible Object Lock (WORM — Governance/Compliance mode)** with SSE-KMS (AES-256) in a **separate isolated cloud/IAM account** | Defense against ransomware & rogue DBA |
| **Physical Region** | **Nigeria in-country regions ONLY** (e.g., Lagos Primary AZs + Abuja/in-country paired DR region). No `us-east-1`, `eu-west-1`, or offshore buckets. | CBN `PSS/DIR/PUB/CIR/001/004` (Jan 1, 2027) |

---

## 2. The Four Mandatory PITR Prerequisites

Verify all four conditions before trusting any PITR recovery window:

1. **Verified LSN / WAL Chain Continuity:**
   - `pgbackrest --stanza=fintech-core check` and `pgbackrest --stanza=fintech-core info` report `status: ok` with zero missing WAL segments between base backup LSN and current primary LSN.
2. **Full WAL Logging Enabled:**
   - PostgreSQL configuration enforces `wal_level = replica` (or `logical` for CDC), `archive_mode = on`, `full_page_writes = on`, and `data_checksums = on` (initialized at `initdb --data-checksums`).
3. **Immutable (WORM) Encrypted Storage in Isolated Account:**
   - WAL and base backups write to a Nigeria-resident Object Lock bucket where `DeleteObject` / `PutObjectRetention` override is denied even to production DBAs and app administrators.
4. **Synchronized UTC Clocks Everywhere:**
   - All PostgreSQL nodes, application pods, and backup agents run Chrony/NTP locked to UTC (`timedatectl status`). PITR target timestamps (`recovery_target_time`) are specified strictly in UTC (`YYYY-MM-DD HH:MM:SS+00`).

---

## 3. High Availability & Failover Topology (`RPO = 0`, `RTO <= 30s`)

- **Multi-AZ Quorum Cluster:** 3-node PostgreSQL 16 + Patroni + etcd quorum across 3 Nigerian Availability Zones (or managed Multi-AZ DB Cluster).
- **Synchronous Commit:** `synchronous_commit = remote_apply` (or `on`) across quorum standby so committed `ledger.ledger_entries`, `transfer.transfers`, and `audit.audit_logs` are never lost on primary AZ failure (**`RPO = 0`**).
- **Read-Only Listener:** Dedicated read-only endpoint for compliance reporting/reconciliation snapshots so analytics never contend with primary transfer locks.
- **Contained / Codified Logins (Zero Orphaned Roles on Failover):**
  - All roles (`flyway_migrator`, `app_runtime_role`, and module `NOLOGIN` roles) and SCRAM-SHA-256 credentials are codified via IaC + Flyway `V1__create_schemas_and_roles.sql`.
  - Standby nodes replicate `pg_authid` continuously via streaming WAL; application pods connect through the cluster writer DNS endpoint (`GracePeriod` + HikariCP connection validation).

---

## 4. Side-by-Side PITR Restore Procedure (NEVER Overwrite Live Production)

> **Golden Rule:** Never restore directly over the live production cluster. Always restore **side-by-side** to an isolated recovery cluster, mathematically verify ledger & audit invariants, reconcile ambiguous NIP transfers, and only then cut over traffic.

### Step 1: Isolate & Provision Recovery Target
1. Confirm exact target recovery timestamp in **UTC** (or target LSN/XID from `audit.audit_logs` / incident ticket).
2. Provision a clean, isolated PostgreSQL 16 recovery instance inside the Nigerian VPC/subnet with `data_checksums` enabled and no external ingress.

### Step 2: Execute Side-by-Side Restore from WORM Archive
```bash
# 1. Inspect available backups and WAL window
pgbackrest --stanza=fintech-core info

# 2. Restore to isolated recovery host data directory (example UTC target)
pgbackrest --stanza=fintech-core \
  --delta \
  --type=time \
  --target="2026-12-25 14:30:00+00" \
  --target-action=promote \
  restore

# 3. Verify page-level data checksums before starting database
pg_checksums --check -D /var/lib/postgresql/16/main
```
Start PostgreSQL on the isolated recovery cluster and confirm `SELECT pg_is_in_recovery();` returns `false`.

### Step 3: Mathematical Ledger, Wallet & Audit Verification
Run all four invariant checks against the restored database before allowing traffic:

1. **Per-Journal Zero-Sum Conservation:**
   ```sql
   SELECT journal_id, currency,
          SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE 0 END) AS total_debits,
          SUM(CASE WHEN entry_type = 'CREDIT' THEN amount ELSE 0 END) AS total_credits
   FROM ledger.ledger_entries
   GROUP BY journal_id, currency
   HAVING SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE 0 END)
       <> SUM(CASE WHEN entry_type = 'CREDIT' THEN amount ELSE 0 END);
   -- Must return 0 rows
   ```
2. **Wallet-to-Ledger Balance Parity (`wallet.wallets` vs `ledger.ledger_accounts`):**
   ```sql
   SELECT w.id, w.balance AS wallet_balance, la.balance AS ledger_balance
   FROM wallet.wallets w
   JOIN ledger.ledger_accounts la ON la.id = w.ledger_account_id
   WHERE w.balance <> la.balance;
   -- Must return 0 rows
   ```
3. **Ledger Account vs Entries Parity (Class-Signed Sum):**
   ```sql
   SELECT la.id, la.account_code, la.account_class, la.balance,
          COALESCE(SUM(
            CASE
              WHEN la.account_class IN ('LIABILITY', 'REVENUE')
                THEN CASE WHEN le.entry_type = 'CREDIT' THEN le.amount ELSE -le.amount END
              ELSE CASE WHEN le.entry_type = 'DEBIT' THEN le.amount ELSE -le.amount END
            END
          ), 0.0000) AS computed_balance
   FROM ledger.ledger_accounts la
   LEFT JOIN ledger.ledger_entries le ON le.ledger_account_id = la.id
   GROUP BY la.id, la.account_code, la.account_class, la.balance
   HAVING la.balance <> COALESCE(SUM(
            CASE
              WHEN la.account_class IN ('LIABILITY', 'REVENUE')
                THEN CASE WHEN le.entry_type = 'CREDIT' THEN le.amount ELSE -le.amount END
              ELSE CASE WHEN le.entry_type = 'DEBIT' THEN le.amount ELSE -le.amount END
            END
          ), 0.0000);
   -- Must return 0 rows
   ```
4. **Tamper-Evident Audit Hash-Chain & Post-Incident NIP Reconciliation:**
   - Run `AuditPublicApi.verifyChain(shardKey)` across all active shards.
   - Trigger `POST /api/v1/admin/reconciliation/run` and execute NIP TSQ for any transfers in `PENDING_RECONCILIATION` / `PROCESSING` around the recovery cutoff window.

### Step 4: Controlled Cutover
1. Verify `app_runtime_role` login, `NOINHERIT` / `NOSUPERUSER` flags, and `forbid_mutation()` + `trg_journal_zero_sum` triggers are intact.
2. Update service DB writer DNS / Secrets Manager endpoint to the verified recovery cluster.
3. Confirm `127.0.0.1:8081/actuator/health` returns `{"status":"UP"}` and monitor error rate, Hikari pool, and reconciliation drift for 30 minutes.
4. Preserve the old/compromised primary disk snapshot in Nigeria-localized forensic storage (read-only) until Incident Response closure.

---

## 5. Quarterly PITR & Failover Drill Checklist

Execute once every calendar quarter and retain signed evidence for CBN/BOFIA audit:

- [ ] Verify backup residency: confirm primary, standby, WAL archive, and DR bucket all reside in Nigerian regions (`PSS/DIR/PUB/CIR/001/004`).
- [ ] Verify `pgbackrest check` + WORM Object Lock retention policy (`>= 35 days` hot, `10 years` LTR).
- [ ] Perform full side-by-side PITR restore to a random UTC timestamp within the past 7 days.
- [ ] Execute `pg_checksums --check` and all SQL ledger/wallet/audit verification queries (`0` drift rows).
- [ ] Trigger controlled Multi-AZ primary failover during load test with concurrent idempotent transfers; measure actual `RPO` (`0` lost committed transfers) and `RTO` (`<= 30s`).
- [ ] Confirm `app_runtime_role` reconnects automatically with zero manual role/grant intervention.
- [ ] Record drill duration, measured `RPO`/`RTO`, findings, and remediation tickets in the compliance register.
