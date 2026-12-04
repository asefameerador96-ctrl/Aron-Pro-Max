# Real accounts: how they are created and loaded (lane real-accounts)

Owner decision 2026-12-04: in the final account there are no demo accounts. The real user accounts are created and loaded, and
first-time credentials are made. This page says what was built for that, how it runs, and what each piece prints.

Honest status: everything here was built and tested on SYNTHETIC data in CI. Nothing here has run against a real database or the
owner's real files. The run in the final account is the first real run. Decisions: D-REAL-ACCOUNTS-01 to 12 in `DECISIONS.md`.

## 1. The run, in order

| Step | Command | Input | What it does | What leaves it |
|---|---|---|---|---|
| 0 | `tools/data/build_account_inputs.py` (on the owner's laptop) | the owner's master workbook, hierarchy workbook, two SQL dumps | writes `master.csv` and `roster.csv` | counts on the console; files in a directory outside every repository |
| 1 | `bootstrap-admin` | `bootstrap-admin.csv` (one row) | creates the first SUPERADMIN, once | one credential file; counts |
| 2 | `master-load` | `master.csv` | hierarchy, routes, outlets, SR accounts (no password yet) | counts; a report file |
| 3 | `roster-load` | `roster.csv` | AMO, TSO, DMO, Wing Manager, National (and other portal) accounts with server-side scope (no password yet) | counts; an errors file (`row N: code`) |
| 4 | `first-passwords` | none | issues a first-time password to every eligible account of the named roles | credential files; counts |
| 5 | `tools/data/make_credential_workbooks.py` (on the owner's laptop) | the downloaded credential files, `master.csv`, `roster.csv` | the six login workbooks of `credentials-plan.md` | counts on the console; workbooks outside every repository |

Steps 1 to 4 each run twice: a dry run that changes nothing and prints a confirm token, then an apply that must name that token.
Every apply writes one audit row (`via = job`).

Each of steps 1 to 4 can be started in two ways:

* **In the final account:** the Container Apps job (infra lane) starts `OpsRunner` inside the VNet after the owner approves the
  run in GitHub. Section 5.
* **By hand, by an operator who can reach the database:** the Gradle tasks `:backend:app:bootstrapAdmin`, `:backend:app:masterLoad`,
  `:backend:app:rosterLoad`, `:backend:app:firstPasswords`. Section 4.

## 2. The target guard (`AccountsTarget`)

All four commands refuse to start unless every line below holds. Nothing is assumed.

* the environment and the database host are NAMED by the caller (`--env`, `--db-host`; for the job `ARON_OPS_EXPECT_ENV` and
  `ARON_OPS_EXPECT_DB_HOST`) and equal `ARON_ENV` and the host inside `ARON_DB_URL` of the process;
* `prod` (the final account) needs `--allow-prod`;
* `dev` (the test account) is refused unless `--synthetic-rehearsal` is given: hand-made files only, never the owner's files;
* the variable `GITHUB_ACTIONS` is not set: the tools never run inside CI;
* an input or output file is never inside a git working tree (the repository is public).

The master loader has its own guard as well: it loads only when the server is `prod`.

## 3. The roster file (`roster.csv`)

UTF-8 CSV with a header row. Columns (order free, an unknown column is refused):

| Column | Required | Rule |
|---|---|---|
| `role` | yes | AMO, TSO, DMO, WM, NATIONAL, BRAND, ADMIN, ANALYST, SUPPORT. SR accounts come from the master load. SUPERADMIN comes only from `bootstrap-admin` |
| `username` | yes | lower case, `^[a-z][a-z0-9._-]{2,39}$`; an AMO needs at least 4 characters (memo rule) |
| `employee_code` | no | unique |
| `display_name` | yes | at most 120 characters |
| `scope_kind` | yes | `zone` for AMO, `territory` for TSO, `division` for DMO, `wing` for WM, `national` (or empty) for the national levels |
| `scope_codes` | yes | codes separated by `;`. AMO: exactly one zone. TSO, DMO, WM: 1 to 100. National levels: empty |
| `brands` | no | brand codes separated by `;`, BRAND users only |
| `status` | yes | `active` or `disabled` |
| `phone`, `email`, `locale` | no | phone `01XXXXXXXXX`; locale `bn` or `en` |

Rules of the loader (`RosterLoader`, each one tested in `RosterLoaderTest`):

* dry run by default. Apply needs `confirm` = the SHA-256 of the file (the dry run prints it);
* all or nothing: one row error and nothing is applied. The whole apply is one transaction under an advisory lock;
* the same file again changes nothing;
* a new account has no password and cannot log in until step 4;
* an existing account of the same role gets name, employee code, phone and e-mail updated. Password, MFA, role and status are
  never touched. An account of another role is a row error;
* a scope change is effective-dated: the old node is closed at `valid_from`, the new one starts there, `scope_version` goes up
  (old tokens die);
* the national levels get no scope row (reach comes from the role). An ADMIN holds no module until a SUPERADMIN grants one;
* no value of the file leaves it: results, the errors file and the audit rows carry counts, our own codes and ids.

Row error codes: `cells`, `bad_role`, `bad_username`, `username_needs_app_release`, `duplicate_username_in_file`, `bad_name`,
`bad_phone`, `bad_status`, `disable_in_portal`, `employee_code_taken`, `scope_kind_mismatch`, `scope_count`, `scope_code_unknown`,
`brands_not_applicable`, `brand_unknown`, `username_is_sr`, `role_conflict`.
Notes that do not stop a load: `zone_has_two_amos`, `zone_without_amo`, `territory_without_tso`, `status_differs_left_alone`.

This closes mapping gap M14 (`master-data-mapping.md`).

## 4. The command lines

Database credentials come from the operator's shell (`ARON_ENV`, `ARON_DB_URL`, `ARON_DB_USER`, `ARON_DB_PASSWORD`), never from
the command line. Every command also takes `--env`, `--db-host`, `--allow-prod`, `--synthetic-rehearsal` (section 2).

| Task | Options | Prints |
|---|---|---|
| `masterLoad` | `--file`, `--apply`, `--confirm`, `--business-date`, `--coordinates-confirmed`, `--hold-outlets-without-visit-plan`, `--unassigned-outlet-status`, `--batch-size`, `--run-id`, `--report-file` | counts per entity and issue codes; the dry run prints the confirm token. The token binds the file hash AND the options: another file, date or switch is refused. Sample codes go only to `--report-file` |
| `rosterLoad` | `--file`, `--apply`, `--confirm`, `--valid-from`, `--errors-file` | counts per role, error codes with counts, notes; the dry run prints the confirm token |
| `bootstrapAdmin` | `--username`, `--full-name`, `--email`, `--out`, `--dry-run`, `--reissue-expired` | whether an account would be or was created (or its first password reissued), and the expiry. There is no option for a password or a role |
| `firstPasswords` | `--roles`, `--out-dir`, `--split none\|role\|territory`, `--ttl-days`, `--confirm`, `--reissue-expired`, `--pilot-only`, `--limit`, `--territories`, `--dry-run`, `--reason`, `--synthetic-rehearsal`; the older `--out <file>` still works | counts per role (total, with password, disabled, eligible), selected, issued, files, expiry |

### `bootstrap-admin`

Creates one SUPERADMIN with a 16-character temporary password that must be changed at first login and expires after 24 hours.
It refuses when any SUPERADMIN other than the built-in disabled system user exists (whatever its status), when the audit log
already holds a `user.bootstrap_superadmin` row, or when the username is taken. So it works exactly once per database. It runs
under a session advisory lock in a SERIALIZABLE transaction; two runs at once create one account. The password is written only
to the output file, which must be in the output place BEFORE the transaction commits.

**Reissue (D-REAL-ACCOUNTS-20).** If that first password was never used and its 24 hours have passed (or its file was lost and
the 24 hours have passed), `--reissue-expired` (in the job: the switch `reissue-expired`) gives the SAME account a new temporary
password, under the same lock and SERIALIZABLE transaction, with its own audit row `user.bootstrap_superadmin.reissue`. It takes
only the one account named by the single `user.bootstrap_superadmin` audit row, and only when all of these hold: the username
given is that account's, it is active, it must still change its password, it never changed it, no TOTP is enrolled, the temporary
password has expired, and no other SUPERADMIN (besides the system user) exists. It changes the password hash and the expiry and
nothing else. An administrator who has logged in even once is never touched by it: a lost password of a working SUPERADMIN is the
portal reset by another SUPERADMIN. Before the 24 hours have passed it refuses; wait for the expiry.

### `first-passwords`

* Roles: every role except SUPERADMIN and TOP. Field roles get 10 characters, portal roles 14, from an alphabet without
  look-alikes.
* Eligible: active accounts of the named roles with no password. `--reissue-expired` is a separate mode: it takes ONLY active
  accounts whose first-time password must still be changed, was never changed and has expired (nobody can use it any more), and
  gives each a new one. An account whose owner chose a password is never touched, in either mode.
* Files: `--split none` writes `all.csv`; `role` (default) writes `<ROLE>.csv`; `territory` writes `<ROLE>/<territory code>.csv`,
  and `<ROLE>/_unplaced.csv` for an account without one territory. A territory code is used in a file name only when it matches
  `^[A-Za-z0-9_-]{1,60}$`; anything else goes to `_unplaced`. Columns: `username,password,role,zone_code,territory_code`.
* Expiry: `--ttl-days` (default 30, at most 90). The login refuses the temporary password after that (V0353).
* Apply needs `--confirm` = the token of a dry run with the same roles, filters, split, lifetime and the same eligible and
  selected counts. If the accounts changed in between, the token no longer matches: run the dry run again.
* The files are written, handed to the caller's hook (the job uploads them), and only then does the transaction commit.
  During the upload the transaction's idle timeout is switched off for that transaction only, and the upload has a time limit.
* Audit: one `first_passwords.issue` (or `first_passwords.reissue`) row with counts.
* The older single-file interface (`--out`, two columns) is kept as the cutover runbook wrote it. It has no confirm token.

## 5. The in-VNet runner (`OpsRunner`)

Entry: `java -cp <app classpath> com.aktcl.aron.backend.app.OpsRunnerKt`. With `--self-check` it only proves that the work
directory is writable and the command classes load (the image smoke test uses the job's exact command with this argument).

It reads only the process environment. For the infra lane:

| Variable | Meaning |
|---|---|
| `ARON_OPS_COMMAND` | `bootstrap-admin`, `master-load`, `roster-load`, `first-passwords`. `none` (the deployed default) or empty exits 2 |
| `ARON_OPS_MODE` | `dry-run` or `apply` |
| `ARON_OPS_INPUT_BLOB` | empty, or exactly the name the command reads: `bootstrap-admin.csv`, `master.csv`, `roster.csv`. Anything else is refused |
| `ARON_OPS_CONFIRM` | the token the dry run printed |
| `ARON_OPS_ROLES`, `ARON_OPS_SPLIT`, `ARON_OPS_TERRITORIES`, `ARON_OPS_PILOT_ONLY`, `ARON_OPS_TTL_DAYS`, `ARON_OPS_REISSUE_EXPIRED`, `ARON_OPS_LIMIT` | first-passwords |
| `ARON_OPS_BUSINESS_DATE`, `ARON_OPS_COORDINATES_CONFIRMED`, `ARON_OPS_HOLD_NO_VISIT_PLAN`, `ARON_OPS_RUN_ID` | master-load |
| `ARON_OPS_VALID_FROM` | roster-load |
| `ARON_OPS_EXPECT_ENV`, `ARON_OPS_EXPECT_DB_HOST` | the target as the infrastructure states it (plain values from Bicep). They are compared with `ARON_ENV` and the host of `ARON_DB_URL` (from Key Vault), so the check does not confirm itself |
| `ARON_OPS_ALLOW_PROD`, `ARON_OPS_SYNTHETIC_REHEARSAL` | `true` or `false` |
| `ARON_OPS_INPUT_URL`, `ARON_OPS_OUTPUT_URL` | the two blob containers (https URLs), reached with the job's managed identity (`AZURE_CLIENT_ID`) |
| `ARON_OPS_WORK_DIR` | optional; default `/work`. The runner creates `<work>/tmp` itself. The job of the final account sets `/tmp/aron-ops` (D-REAL-ACCOUNTS-17) |
| `ARON_DB_URL`, `ARON_DB_USER`, `ARON_DB_PASSWORD`, `ARON_ENV` | the database of the run |
| `CONTAINER_APP_JOB_EXECUTION_NAME` | set by Container Apps; the prefix of every output blob |

The bootstrap input `bootstrap-admin.csv` is a header `username,full_name,email,nonce` and exactly one row. `nonce` is 32 to
64 random hex characters the owner makes for this file (for example `python -c "import secrets; print(secrets.token_hex(16))"`);
it is not stored and not printed. Without it the file is refused (`bootstrap_nonce_missing`). Reason (D-REAL-ACCOUNTS-21): the row
is a username, a name and an address, so a plain hash of it in the public run page would let anyone confirm a guess of the first
administrator. For this command the runner therefore prints no `ops: input` line (no hash, no size), and the confirm token is
the SHA-256 of `aron-bootstrap-admin-v1|create or reissue|<file SHA-256>`: it binds the mode and the file and cannot be computed
without the nonce. The full name and the e-mail cell are not read in the reissue mode.

Output blobs (never overwritten):

```
<execution>/bootstrap-admin/credentials.csv
<execution>/first-passwords/all.csv | <ROLE>.csv | <ROLE>/<territory>.csv
<execution>/master-load/report.txt
<execution>/roster-load/errors.txt
```

What it prints: only lines that start with `ops: `, each a fixed template filled with integers, hex hashes, dates, instants,
role names and our own codes. A value of another shape is printed as `invalid`. No exception message is printed: a refusal is
a code, a failure is a class name. Logging of the database pool and drivers is switched off and the process's standard output
and error are discarded apart from these lines. The last line is `ops: done exit=<code>`: 0 done, 2 refused (nothing changed),
1 failed.

Password files are uploaded before the transaction commits. If the command fails after an upload, the uploaded password blobs
are deleted (`ops: uploads-removed count=N orphaned=M`); if one cannot be deleted the exit code is 1 so the operator removes it.
The work directory is emptied at the end whatever happened.

## 6. The temporary password expiry (V0353)

`app.app_user.temp_password_expires_at`: set wherever a temporary password is issued (admin create, admin reset, the
first-password batch, the bootstrap), cleared when the user changes the password. A login with a temporary password after that
time is refused exactly like a wrong password, on the phone and on the web. NULL means no expiry, so accounts that existed
before the migration keep working. No contract change.

## 7. The laptop tools

Both tools refuse an output directory inside a git working tree or one that is not empty, write owner-only files, and print
counts only.

`tools/data/build_account_inputs.py --master-xlsb F --hierarchy-xlsx F --field-forces-sql F --dep-sql F --out-dir D
[--national N] [--fill-reps-from-hierarchy]` writes `master.csv`, `roster.csv`, `exceptions.csv` (kind, code) and `summary.txt`.

* The SQL dumps are tokenised by the tool itself. The columns `password`, `web_password`, `nid`, `email` and `contact_no` are
  skipped character by character and never become a string.
* The header row is searched in the first 30 rows (the hierarchy workbook has it on row 5).
* Usernames: SR = the rep id in lower case (made by the master load); AMO = the username of the field-force row of type 42;
  `tso<territory code>`, `dmo<division code>`, `wm<wing code>`; `national01` to `national20`.
* An AMO's zone is the `code` of its `master_dep` row (`dep_id`). An AMO whose zone is not in the master data, a zone without
  an AMO, a zone with two, and a username that breaks the rule or is already taken go to `exceptions.csv`; nothing is guessed.
* TSO, DMO and Wing Manager accounts are positions: the display name is the role and the area name until the owner gives names.
* `--fill-reps-from-hierarchy` fills the rep of a master row that has none from the hierarchy workbook's route.

`tools/data/make_credential_workbooks.py --credentials-dir D --master-csv F --roster-csv F --out-dir D` writes the six workbooks
(sheets `logins`, `exceptions`, `read me`). Every cell is written as text, so a value that starts with `=`, `+`, `-` or `@` is
shown and never run as a formula.

Tests: `python -I tools/data/tests/test_build_account_inputs.py` and `test_make_credential_workbooks.py` (synthetic rows).

## 8. What is not proved, and what is left to others

* No real run yet. The CI tests use a fresh PostgreSQL and invented rows; the blob side of `OpsRunner` is tested against a fake
  store, never against Azure Storage.
* The infrastructure (the job, its identity, the two containers, the workflow with the owner's approval, log retention, no
  Application Insights agent on the job) is built (D-REAL-ACCOUNTS-13 to 19; `docs/runbooks/real-accounts-final.md`) and proved
  offline only: nothing of it has run in Azure.
* The database login the job uses is an owner decision (D-REAL-ACCOUNTS-10 and 14).
* The Python tools were tried against the owner's real files on his laptop for counts only; their output stayed outside the
  repository.

## Since 2026-12-05 (lane accounts-vendor)

The statement on this page that vendor passwords are never imported is superseded by D-ACCOUNTS-VENDOR-01 (owner: "Keep current ones"): SR and AMO keep today's passwords through the ops command `password-import`. Four ops commands were added (`bootstrap-superadmin`, `final-config`, `geo-radius-load`, `password-import`); the order is in `docs/runbooks/real-accounts-final.md`, steps V1 to V10.
