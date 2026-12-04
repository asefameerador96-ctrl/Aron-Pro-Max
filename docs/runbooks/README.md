# Runbooks

Owner: infra lane (deploy, rollback, platform) with the lead. Numbering follows docs/18 s7.6 (RB-01 to RB-54).
Each runbook states its trigger, the commands, who runs them, and the time measured in a drill. A time marked
"not drilled" is a design figure, not a measurement.

| Runbook | docs/18 id | Status |
|---|---|---|
| [rollback-bad-deploy.md](rollback-bad-deploy.md) | RB-01 (API availability), deploy part | written 2026-10-07; dev drill not yet run |
| [rollback-bad-migration.md](rollback-bad-migration.md) | RB-14 (point-in-time restore), migration part | written 2026-10-07; restore drill: `drill.yml` mode pitr (owner approves the cost) |
| [database-failover.md](database-failover.md) | RB-02 (database failover) | written 2026-10-07; the failover drill is refused on the final environment since 2026-12-04 (no standby in the `final` profile; D-OWNER-FINAL-ONLY-01) |
| [rotate-mfa-key.md](rotate-mfa-key.md) | security, key rotation (F-WEB-043) | written 2026-10-08; not drilled |
| [sku-pack-pictures.md](sku-pack-pictures.md) | operations, pack pictures of the SKUs (PARITY-SPEC s2.6) | written 2026-10-18; not drilled |
| [load-packshots.md](load-packshots.md) | none (the bulk load of the 42 pack pictures through the same admin API as the row above, D-PACK-01; run by the laptop operator) | written 2026-10-19; never run on a real environment (tested only against a local fake server); needs the owner's yes in chat for each run on each environment; design figure about 200 requests, under three minutes |
| [cutover.md](cutover.md) | none (cutover and rollback of the pilot and the fleet from docs/11, 28, 30: who does each step, how it is verified, tooled / manual / not built; also the first-password batch and parallel-run mode) | written 2026-12-02; nothing in it has been run against a real environment |
| [retire-dev-account.md](retire-dev-account.md) | none (owner decision D-OWNER-FINAL-ONLY-01: delete `rg-aron-dev`, `rg-aron-scope-probe`, the dev Key Vault, the dev deploy identity and the repository-level `AZURE_*` values; the owner runs it) | written 2026-12-04; **not run** |
| [real-accounts-final.md](real-accounts-final.md) | none (the real accounts of the final account: first SUPERADMIN, master data, roster, first passwords, through the in-VNet job and the owner-approved workflow `ops-run`; D-REAL-ACCOUNTS-01 to 19) | written 2026-12-04; never run; proved offline only |

Measured times are added from the drill runs. Still to write: RB-52 geo-restore (after the final account). The
device row-by-row reconciliation stays in N-059 (qa).
