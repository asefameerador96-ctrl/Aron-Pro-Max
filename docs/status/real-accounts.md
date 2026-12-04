# real-accounts status (lane/real-accounts, backend part)

Brief: owner decision 2026-12-04, "stop doing demo account things, create and load the real user accounts (make credentials)".
Reference: `docs/reference/real-accounts.md`. Decisions: D-REAL-ACCOUNTS-01 to 12 in `DECISIONS.md`. Migration: V0353. Contract: no change.

## What is in this part

| Piece | Where | State |
|---|---|---|
| Target guard | `backend/masterdata/.../AccountsTarget.kt` | built, unit tested |
| Master-load command (dry run, token, counts only, audit) | `backend/masterdata/.../loader/MasterLoadCommand.kt` | built, tested on synthetic rows |
| Roster reader and loader (server-side scope; closes M14) | `backend/masterdata/.../roster/` | built, tested on invented people |
| First SUPERADMIN, once | `backend/auth/.../BootstrapAdmin.kt` | built, tested |
| First-password batch: all roles but SUPERADMIN and TOP, files per role or territory, expiry, confirm token, reissue mode | `backend/auth/.../FirstPasswordBatch.kt` | extended, tested |
| Expiry of a temporary password | `db/migrations/V0353__temp_password_expiry.sql`, auth stores, login, admin create and reset | built, tested through the production wiring |
| Command lines | `backend/app/.../MasterLoadCli.kt`, `RosterLoadCli.kt`, `BootstrapAdminCli.kt`, `FirstPasswordBatchCli.kt`; Gradle tasks `masterLoad`, `rosterLoad`, `bootstrapAdmin`, `firstPasswords` | built |
| In-VNet runner | `backend/app/.../OpsRunner.kt`; Gradle task `opsRun` | built, tested with a fake blob store |
| Laptop tools | `tools/data/build_account_inputs.py`, `tools/data/make_credential_workbooks.py`, tests in `tools/data/tests/` | built, tests pass locally |

## Security review items (21)

| Item | State |
|---|---|
| 1 fixed templates only in the runner's output | done (`OpsRunner.line`, test with markers) |
| 2 no exception text, logging silenced | done (class name only; root logger off; stdout and stderr of the rest discarded) |
| 3 no Application Insights agent on the job | infra part |
| 4 settings with a non-API role | done (`ARON_ROLE=migrate`) |
| 5 input blob is one of three fixed names | backend side done (anything else is refused); the workflow choice is infra |
| 6 target check not self-confirming | backend side done (`ARON_OPS_EXPECT_ENV`, `ARON_OPS_EXPECT_DB_HOST`); Bicep must set them as plain values |
| 7 never inside CI | done (`GITHUB_ACTIONS` refused) |
| 8 reviewer unconditional | infra part |
| 9 bootstrap refuses on any SUPERADMIN or an earlier bootstrap audit row | done |
| 10 dedicated database login | NOT done here: owner decision D-REAL-ACCOUNTS-10 |
| 11 idle-in-transaction timeout off for that transaction, bounded upload time | done |
| 12 explicit reissue mode | done (`--reissue-expired`) |
| 13 orphan blobs deleted, or the run marked failed | done |
| 14 territory codes validated, else `_unplaced` | done |
| 15 expiry on every path, NULL means none | done (V0353) |
| 16 retention | infra part |
| 17 workbook cells as text | done |
| 18 log latency | infra part |
| 19 `/work/tmp` made at the start; self-check | backend side done (`--self-check`); the image smoke with the job's exact command is infra |
| 20 V0353 free on the integration branch | checked before each push |
| 21 first-passwords apply needs the dry run's token | done for the directory interface; the older `--out` file form has none and is kept only for the pilot runbook |

## Not proved

Nothing here has run against a real database, a real roster or Azure Storage. The Python tools were run once on the owner's
laptop against the owner's files for counts only; nothing of that output is in the repository.
