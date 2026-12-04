# real-accounts status (lane/real-accounts, backend and infra parts)

Brief: owner decision 2026-12-04, "stop doing demo account things, create and load the real user accounts (make credentials)".
Reference: `docs/reference/real-accounts.md`. Runbook: `docs/runbooks/real-accounts-final.md`. Decisions: D-REAL-ACCOUNTS-01 to 24 in
`DECISIONS.md`. Migration: V0353. Contract: no change.

## What is in the backend part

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
| 3 no Application Insights agent on the job | done (`JAVA_TOOL_OPTIONS` restated without the agent, no connection string; `ops-run.sh` refuses a job that has either) |
| 4 settings with a non-API role | done (`ARON_ROLE=migrate`) |
| 5 input blob is one of three fixed names | done, stricter than asked: the workflow has no file-name input, the command fixes its file; the runner refuses anything else |
| 6 target check not self-confirming | done (`ARON_OPS_EXPECT_DB_HOST` is read from the server resource in Bicep; the real host comes from the Key Vault URL) |
| 7 never inside CI | done (`GITHUB_ACTIONS` refused by `AccountsTarget`, which all four command lines and the runner use; `BatchTarget` refuses it too) |
| 8 reviewer unconditional | done (`ops-run.yml` runs the guard with the reviewer check forced on; tested with a fake `gh`) |
| 9 bootstrap refuses on any SUPERADMIN or an earlier bootstrap audit row | done; the explicit way out for an expired, never-used first password is the audited reissue mode (D-REAL-ACCOUNTS-20). A SUPERADMIN who has logged in and is then locked out still has no automated path |
| 10 dedicated database login | NOT done: owner decision D-REAL-ACCOUNTS-10 and 14. The job takes another secret name without a template change |
| 11 idle-in-transaction timeout off for that transaction, bounded upload time | done |
| 12 explicit reissue mode | done (`--reissue-expired`) |
| 13 orphan blobs deleted, or the run marked failed | done |
| 14 territory codes validated, else `_unplaced` | done |
| 15 expiry on every path, NULL means none | done (V0353) |
| 16 retention | done (credential files 2 days, inputs 30 days, soft delete 1 day; the runbook purges both containers) |
| 17 workbook cells as text | done |
| 18 log latency | done (`ops-run.sh` waits up to 20 minutes for `ops: done`, is red without it, never starts twice; `read-log` reads again) |
| 19 work directory writable by uid 10001; self-check | done differently (D-REAL-ACCOUNTS-17): the job works in `/tmp/aron-ops`, not a mounted `/work`; the image smoke runs the job's exact command with `--self-check` |
| 20 V0353 free on the integration branch | checked before each push |
| 21 first-passwords apply needs the dry run's token | done for the directory interface; the older `--out` file form has none and is kept only for the pilot runbook |

## Review round of 2026-12-04 (two reviewers, seven defects, all accepted)

| Defect | Fix | Decision |
|---|---|---|
| The first SUPERADMIN could be stranded for ever by an expired, unused password | `BootstrapAdmin` reissue mode (`--reissue-expired`, switch `reissue-expired`, audit `user.bootstrap_superadmin.reissue`): one row, only while it never logged in | 20 |
| The hash and size of the one-row `bootstrap-admin.csv` were printed | no `ops: input` line for that command; a required random `nonce` cell; the token binds the mode | 21 |
| `firstPasswords` was outside `AccountsTarget` | the command line uses `AccountsTarget` (`--synthetic-rehearsal` on dev, never in CI); `BatchTarget` also refuses CI | 22 |
| The lifecycle rules of the landing account could be blocked by its firewall | `bypass: 'AzureServices'` as in `apsis-landing.bicep`; purge stays mandatory | 23 |
| The Python git-tree guard followed no link or junction | `os.path.realpath`, checked again after the directory is made | 24 |
| The tool gave every roster row locale `bn` | `bn` for AMO and TSO only, empty otherwise (the loader's default is `en`) | 24 |
| The tool checked AMO usernames with the general pattern | `^[a-z][a-z0-9]{3,31}$` for AMO; anything else goes to `exceptions.csv` as `amo_username_rule` | 24 |

Changed tests (intended behaviour changed): `check_infra.py` asserted `bypass` `None` on the landing account and now asserts
`AzureServices`; `test_build_account_inputs.py` expected locale `bn` on every roster row and now expects it on AMO and TSO only;
`OpsRunnerTest` used a three-column bootstrap file and now uses the four-column one and the new output lines. The standalone
`firstPasswords` command on `dev` now needs `--synthetic-rehearsal` (the pilot runbook row A5 says so).

## What is in the infra part

| Piece | Where | State |
|---|---|---|
| The job, its identity, its one Key Vault role | `infra/apps.bicep` (`opsRunner`), `infra/lib/naming.bicep`, `infra/params/final.apps.bicepparam` | built; off until the variable `ARON_OPS_RUNNER` is `true`; template tests |
| The landing account (two containers, private endpoint, container-scope roles, lifecycle) | `infra/ops-landing.bicep`, `infra/scripts/ops-landing.sh` | built; deployed by the owner only; template tests and a fake `az` test |
| The workflow and its start script | `.github/workflows/ops-run.yml`, `infra/scripts/ops-run.sh` | built; tests on the workflow text and a fake `az` test of the script |
| Image smoke: the job's exact command with `--self-check` | `infra/scripts/image-smoke.sh` | runs in CI (job "Container images") |
| Variables passed to the deploy | `.github/workflows/deploy.yml`, `infra/validate.sh` | `ARON_OPS_RUNNER`, `ARON_OPS_DB_SECRET`, `ARON_OPS_INPUT_URL`, `ARON_OPS_OUTPUT_URL` |
| Runbook | `docs/runbooks/real-accounts-final.md` | written; never run |

Changed tests (intended behaviour changed): `check_infra.py` counted four containers with `ARON_ENV` and four with
`ARON_ENV_NAME` and now counts five of each (the ops runner); the Storage Blob Data Reader role id is now allowed in `ops-landing.bicep` as well as `apsis-landing.bicep`.

## Open for the owner

1. D-REAL-ACCOUNTS-14: accept the migration login for the job, or ask for a dedicated login first.
2. His public address and his yes to step 2 of the runbook (the only step that needs his hands before the first dry run).
3. The five exceptions of the counts-only trial (four AMO zones outside the master, one zone with two AMOs).
4. Which workbook wins (default: the October master).

## Counts of the real run

None yet. The lead records here, per apply: date, command, execution name, the counts the run printed.

## Not proved

Nothing here has run against a real database, a real roster, Azure Storage or the Container Apps job. The infra part is
proved offline only: compiled templates, the workflow text, and the scripts against a fake `az`. The Python tools were run once on the owner's
laptop against the owner's files for counts only; nothing of that output is in the repository.
