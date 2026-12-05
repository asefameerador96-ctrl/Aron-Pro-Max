# Cutover and rollback runbook (pilot of 5 to 10 users, then the fleet of 8,500)

**Trigger:** the owner wants real reps to sell on Aron, first as a parallel pilot beside the vendor app, then wave by wave until the vendor app is off.
**Sources:** `docs/11-migration-cutover.md` (plan), `docs/28-environment-profiles.md` (test and final account), `docs/30-environments-git-release.md` (release flow), `docs/setup/move-to-final-account.md`, `docs/reference/credentials-plan.md`, `docs/runbooks/rollback-bad-deploy.md`, `docs/runbooks/rollback-bad-migration.md`.
**Written:** 2026-12-02 (lane cutover-tools). Nothing in it has been run against a real environment: the marks below say what exists, not what has been proved.

## How to read the marks

| Mark | Meaning |
|---|---|
| **tooled** | code, a script, a workflow or an admin-portal action exists in the repository. It still needs its person to run it. "Tooled" is not "drilled": where a step has never run on a real environment the row says so. |
| **manual** | a person does it by hand (a phone, a sign-in, a decision, a spreadsheet); there is nothing to automate or nothing built. |
| **not built** | the design asks for it (docs 11, 15, 19) and the repository does not have it. Each one is listed again in "What is not built" at the end. |

"Who" is one of: **owner** (the only human: account, approval, phones, MFA, billing), **laptop operator** (the Claude session on the owner's laptop; it can reach what only the laptop can), **lane/lead** (a cloud session), **TSO** or **SR** (field users). Per standing rule 7, anything a session can do is not handed to the owner.

## Decisions this runbook stands on (do not re-ask)

1. **Opening dues and Astha point balances start at ZERO** (D-OWNER-DUES-POINTS-01; the owner's words: the cycle count starts from 0 again at launch). Nothing in Aron imports a due or a point balance, nothing expects one, no gate compares one. See the section "Opening dues and points are zero" below.
2. **The Apsis history dump is migrated into the FINAL Azure account only** (D-OWNER-APSIS-DUMP-01, D-OWNER-FINAL-AZURE-01). It never enters the repository, the test account, a seed, a test or a log. Apsis's running systems are never touched.
3. **The final account starts as ONE pilot-size environment named `final`** (D-OWNER-FINAL-AZURE-02): Southeast Asia, no zone or geo redundancy, no replica, no WAF, budget cap USD 5,000 a month. Stage and prod stay parameter files. **Since 2026-12-05 (D-OWNER-FINAL-PROD-SIZE-01) this same environment is fleet-sized** (D8ds_v5 with zone-redundant HA, geo backup and a read replica; api 3 to 30; budget USD 7,000; still no WAF): `docs/28`, last section.
4. **Login credentials are created in the final account only, and the plaintext reaches the owner only in his Drive folder** (D-OWNER-CREDENTIALS-02). The database stores hashes only. The repository is public: no password, name or phone number is ever committed, printed or put in CI.
5. **No MDM and no device owner** (D-OWNER-MDM-02): the apps refuse to run while Developer options are on. Phones are shared, so a factory reset is not an option; the new app has its own package id and runs beside the vendor app.
6. **Pilot pass rule:** ten consecutive trading days with zero sync loss and zero category C differences against the vendor's own figures (docs/11 s7.3, docs/15 F-SYS-043, T-7-82).
7. Honest wording: tested and drilled, never "cannot fail". Where a proof can only run in the final account, the row says so.

---

# Part A: the pilot (5 to 10 users, parallel run, in the `final` environment)

The vendor app stays the system of record for the whole pilot. The pilot SRs enter every sale twice: once in the vendor app (the retailer's real memo) and once in Aron.

| # | Step | Who | How it is verified | Mark |
|---|---|---|---|---|
| A0 | **Gate: environment exists.** The final account is bootstrapped and the `final` environment deployed: `tools/final-move.ps1` (checks, bootstrap of `rg-aron-final`, repository switch `ARON_FINAL_ACCOUNT`, deploy workflow with `environment=final`, API host variable, APK signing check). | owner on the laptop (`az login` with MFA, `gh auth login`), then laptop operator | the deploy run is green; `GET /v1/health` on the Front Door host answers `build` = the deployed commit; the summary lists both image digests and the PITR restore point | tooled (never run against the real final account at the time of writing; the move runbook says so) |
| A1 | **Master data.** Load the owner's master data workbook (hierarchy, routes and visit plans, clusters, outlets, sales reps and their route assignments) with the master-data loader (`docs/reference/master-data-loader.md`). It refuses to run unless the server is `prod` (the final account). The loader creates each sales rep as an SR account with **no password** and `must_change_password = true`. | owner supplies the file by his own access; laptop operator runs it | the loader's report: counts and issue codes per table against the workbook's own totals; every error row explained; the coordinates switch (D-OWNER-PARITY-02 M01) decided by the owner at load time | tooled (proved on synthetic data only; the real file has never been loaded) |
| A2 | **Apsis history.** Dump landing place and the loader that converts the MySQL tables into ours. | owner (his FTP access, MFA) and lane | row counts and control totals per zone against the vendor's reports | landing place tooled (`infra/scripts/apsis-landing.sh`); **the dump loader is built** (`docs/runbooks/apsis-load.md`, migration V0245, `:backend:app:apsisLoad`): sales history only, proved on synthetic files only, **never run on the vendor's dump**; delta import and a dashboard view of the history are not built. The pilot does not need it to start (Apsis stays the system of record and opening dues and points are zero); whether the pilot may start before it is an owner question |
| A3 | **Opening dues and Astha points: nothing to do.** Confirm they are zero: no `opening_balance` row in `app.due_ledger` and no points row in `app.loyalty_ledger` before the launch day. | lane or laptop operator, read-only SQL | `SELECT count(*) FROM app.due_ledger WHERE entry_kind = 'opening_balance'` is 0, and `app.loyalty_ledger` has no row dated before the launch day | manual (a read-only check) |
| A4 | **Pilot accounts.** SR accounts exist from A1. AMO, TSO and portal accounts (DMO, Wing Manager, National) for the pilot are created in the admin portal's user editor, with their home zone or scope. | lane/lead or owner in the admin portal | each user can be opened in the portal with its role and scope; `scope_version` set | manual (portal) for a handful of pilot users. For the real accounts the roster load is **built** (2026-12-04, `docs/reference/real-accounts.md` s3: one CSV, dry run then apply with the file hash, all or nothing); proved on synthetic rows only, never run on a real roster |
| A5 | **First passwords.** `./gradlew :backend:app:firstPasswords --args="--env <dev\|prod> --db-host <the database host> --roles SR,AMO,TSO --pilot-only --dry-run"` first (counts only; `prod` also needs `--allow-prod`, `dev` also needs `--synthetic-rehearsal`, which states that the accounts of the test account are invented or pilot ones, D-REAL-ACCOUNTS-22), then the same without `--dry-run` and with `--out <a path OUTSIDE the repository>`. ARON_ENV, ARON_DB_URL, ARON_DB_USER and ARON_DB_PASSWORD come from the operator's shell (Key Vault session), never from the command line. Details in "The first-password batch" below. | laptop operator (the owner's database credential; a lane never holds it) | the printed counts (eligible, issued, left alone); every issued account has `must_change_password = true`; no plaintext anywhere but the file; the audit log has one `first_passwords.issue` row with counts | tooled (tested on a fake database in CI; **never run against a real database**; see the open question about reaching the private database) |
| A6 | **Hand the passwords over.** The CSV goes from the operator's local disk into the owner's Drive folder (D-OWNER-CREDENTIALS-02), is checked there, and the local copy is deleted and the deletion stated. Each pilot user gets their own line, by the owner or the TSO, privately. | laptop operator, owner | the owner confirms the file is in the folder; `ls` on the operator's side shows the local file gone | manual. The six Excel workbooks are **built** as a laptop tool (2026-12-04, `tools/data/make_credential_workbooks.py`, `docs/reference/real-accounts.md` s7) from the credential files of the batch's `--out-dir` interface; tested on synthetic rows only |
| A7 | **Phones.** Release APK from `release-app.yml` (tag `app-vX.Y.Z`, the owner approves in the `app-release` environment), built against the final API host; install beside the vendor app; Developer options off; sign in with the one-time password and change it at once; for SR and AMO the device is bound with the Device OTP (the TSO reads it in the portal panel), the enrolment gate (`cfg.device.require_enrolled`, default true in `prod`) needs an enrolment token minted in the portal. | TSO and SR; owner approves the release | the login succeeds, the change-password screen appears first, then the home screen; the device appears in the portal device list; `must_change_password` is false afterwards | tooled (release workflow, enrolment tokens, OTP panel); the phone steps are manual |
| A8 | **Parallel-run switch.** In the admin portal settings, set `cfg.flag.parallel_run_mode` at the pilot's territory or zone scope (or global while only pilot users exist): `print_test_watermark` (the registry default is `off`; docs/11 s7.2 names `print_test_watermark` as the pilot default, still unconfirmed with the business as Q49) or `capture_only`. It is a C3 change: a second person approves. | lane/lead proposes, owner approves | the next bundle of a pilot SR carries the key; a due collection captured afterwards is stored `parallel = true` (see "Parallel-run mode") | **server side tooled** (V0220, tested through the real sync path in CI); **phone side built** (D-CUT-PARALLEL-02: the SR and AMO apps read the last delivered value, offline too; the test print, the capture-only stop and the briefing card are in "Parallel-run mode on the phone"; byte-level and golden tests in CI, **not yet seen on a real MP-58N or phone**) |
| A9 | **Pre-bind day (T-1).** The SRs gather at the distribution house on Wi-Fi: install, bind, log in once, change the password, pre-fetch tomorrow's bundle, test-print on the MP-58N (D-126). | TSO, SR | each SR's bundle for tomorrow is cached on the phone (the device row shows the bundle version); a test memo printed | manual |
| A10 | **Daily parallel run.** Each trading day the pilot SRs sell in both apps, finish the day (Final Submit), and the pilot lead compares memos, STD per SKU, value, dues, geo % and Submit % of Aron with the vendor app's own summary, route by route. The nightly `Reconciler` compares Aron's aggregates with its own source rows and writes `dw.agg_reconcile`. The Final Submit carries the phone's pending, rejected and quarantined counts. | pilot lead, owner | a pilot sheet row per route-day; differences classed A to E (docs/11 s7.3); zero category C; the Final Submit shows no pending or rejected rows; `dw.agg_reconcile` has no open finding | **partly tooled**: the aggregates and the nightly reconcile exist; the automatic comparison against the vendor's daily figures (`dw.v_parallel_compare`, F-SYS-043) and the vendor-side import it needs are **not built**, so the comparison is a sheet filled by hand |
| A11 | **Pass.** Ten consecutive trading days (`cfg.calendar.*`) with zero sync loss and zero category C; B differences closed by a recorded decision. | owner and lead | the pilot sheet, signed off in DECISIONS.md | manual |
| A12 | **Set the parallel switch back.** At the end of the pilot, set `cfg.flag.parallel_run_mode` to `off` for the pilot scope. From then on a collection by those users reaches the balance. Parallel rows already stored stay `parallel = true` for ever (they are history of the pilot, not balances). | owner approves (C3) | a collection captured after the change is stored `parallel = false`; the outlet balance falls by its amount | tooled |

## Parallel-run mode (what the server does, A8 and A12)

`cfg.flag.parallel_run_mode` is `off`, `capture_only` or `print_test_watermark` (D-152; registered by migration V0220; scopes global, wing, division, territory, zone; delivered to the phones and read by the server).

- At ingest the **server** resolves the mode for the collector, at the **capture instant** of the record (the same scope chain the bundle uses; the narrowest scope wins; a mode that starts later never re-judges an earlier capture, and a late upload is judged by when it was captured). A `due_collection` captured while the mode is not `off` is stored `parallel = true`. A phone cannot send the field (an unknown member is refused), and a web paper backfill is never marked.
- A parallel collection is **not posted to the outlet balance** (`app.due_ledger`): no balance, ageing or bundle due is reduced twice, because the retailer's due is the vendor app's until the cutover. A resend changes nothing (idempotent by client UUID).
- It **still counts in the daily route aggregates**, because the parallel comparison compares those aggregates with the vendor's figures.
- The test print, the missing previous-due line and the briefing card are the **phone's** job (A8); see the next section.
- As built, a **credit memo** captured in the pilot still posts its due to the ledger (D-152 names collections only). A pilot outlet can therefore show a due on an Aron phone that no parallel collection reduces. This is an open owner question below; it does not touch the vendor app's records.

## Parallel-run mode on the phone (A8 and A12)

The SR and AMO apps read `cfg.flag.parallel_run_mode` from the config of the last bundle (absent key: `off`; a text that is not one of the three values keeps the value before it). Nothing is fetched on its own, so a phone that is offline keeps the mode it had; a new value reaches it with its next bundle and is used from the next screen or print.

- **`off`:** nothing changes. The paper is the same dots and the same bytes on the wire as before the mode existed (test `ParallelRunPrintTest`), and the Home screens carry no card (the existing Home goldens are verified on every run).
- **`print_test_watermark`:** a memo (every kind, and a reprint), a cancel slip and a due receipt print with a bold band above and below, "পরীক্ষামূলক - এটি রসিদ নয়" and "TEST PRINT - NOT A RECEIPT", and any previous-due line is left out (`due_before`; today's embedded memo has no such line, the due receipt has one). The SR's own stock slip and day summary print as always. The band is added by the renderer, so a bundle template that predates the mode carries it too.
- **`capture_only`:** the sale is saved as usual, the "print this sale?" question is not asked, a memo reprint answers with a message and nothing reaches the printer, nothing is recorded as printed. The stock slip and day summary (the SR's own papers) still print.
- **Both parallel modes:** the Home screen of the SR and of the AMO shows a warning card: this phone is in the parallel run, and the retailer keeps the memo of the other app (G-field-12). It is a banner of the Home screen, not a separate screen.

## The first-password batch (A5, F4)

Code: `backend/auth` `FirstPasswordBatch`; command line in `backend/app` `FirstPasswordBatchCli`, whose target guard is `AccountsTarget` (the same as the other account tools since D-REAL-ACCOUNTS-22: never inside CI, `dev` only with `--synthetic-rehearsal`); Gradle task `:backend:app:firstPasswords`.

What it does: for each **active SR, AMO or TSO account that has no password yet** it draws a 10-character random password (no look-alike characters, at least one upper-case letter, one lower-case letter and one digit, accepted by the field password policy) from the operating system's secure random source, stores only its Argon2id hash with `must_change_password = true` (the API then answers 403 `ERR_AUTH_PASSWORD_CHANGE_REQUIRED` on everything except change-password, so the one-time password is dead after the first login), and writes `username,password` lines to **one file you name**.

What it will not do:

- **It runs only against an environment named on the command line.** `--env dev|prod` must equal the process's `ARON_ENV` (set explicitly; the server's own default of `dev` is not accepted), and `--db-host <host>` must equal the host of `ARON_DB_URL` (set explicitly; there is no localhost fallback). `prod` also needs `--allow-prod`. Anything else stops with "refused" before the database is opened. Database credentials are read from the environment, never from arguments.
- **No plaintext anywhere but the file.** Not in the database (hash only), not in the audit row (counts only), not in a log, not on standard output (counts only), not in the result object. The file is created new (never overwritten), owner-only (0600 where the file system allows), refused inside any git working tree, flushed to disk before the transaction commits; if it cannot be written nothing is committed, if the commit fails the file is deleted.
- It never touches an account that already has a password, a disabled account, or any role other than SR, AMO and TSO (portal roles need the 12-character web policy and TOTP enrolment: they use the admin reset flow). A second run therefore finds nothing and regenerates nothing; a deliberate reset is the audited admin action `reset_password`.
- `--dry-run` reads and counts; it writes no file and changes no row.

Options: `--roles SR,AMO,TSO`, `--pilot-only` (the `pilot = true` accounts: the 5 to 10 of the pilot), `--territories T1,T2` (one wave: accounts whose home zone is in those territories), `--limit N`, `--reason "<text>"`, `--out <file>`.

Proof: `FirstPasswordBatchTest` in CI with fake users (dry run changes nothing; one-time password per eligible account that the stored hash verifies; others untouched; plaintext found nowhere but the file, checked against the database text, the audit rows, captured output and the report; file new and 0600; second run does nothing; pilot, territory and limit filters; portal roles refused; file outside git; failed file write commits nothing; the environment guard in all its refusals). Not proved: a run against a real PostgreSQL server with real network reach, the 8,300-account run time, and the 0600 mode on the operator's own file system.

---

# Part B: the fleet (8,500 SRs, wave by wave)

Starts only after the pilot passes (A11) and the owner has said yes in writing to fleet sizing and budget (docs/28 rule 2).

| # | Step | Who | How it is verified | Mark |
|---|---|---|---|---|
| B0 | **Gate.** Pilot passed and signed off; owner's written yes to fleet size and monthly budget; open owner decisions (below) answered. | owner | DECISIONS.md lines | manual |
| B1 | **Size the final account for the fleet:** `prod` profile (`infra/params/prod*.bicepparam`), quota requests (`docs/setup/azure-quota-request.md`), then the proofs that only the final account can run: the 1.5x load test, failover, restore (`drill.yml`), geo-restore (RB-52 not written). | owner approves cost; lane/lead runs | the load, failover and restore results written into `docs/status/infra.md` with measured times | templates and drill workflows tooled; **never run at fleet size**; RB-52 not built |
| B2 | **Apsis history and delta imports** (before the first wave and before each wave): load the dump into the final account's private storage, convert, import, crosswalk Apsis ids, reconcile counts and control totals per zone (outlets, MTD STD, memo count) with the vendor's reports. **Dues and point balances are not part of it** (zero, D-OWNER-DUES-POINTS-01). | owner (his FTP access), lane | reconciliation report with no unexplained difference | landing place tooled; **loader, crosswalk and reconciliation report built** (`docs/runbooks/apsis-load.md`; sales history only; synthetic proof only; real-dump timing and the unit, zone and code-match assumptions unproved); **delta import not built** |
| B3 | **Full master data** (about 737,000 outlets, 6,954 SR accounts): the loader as A1 at full size. | laptop operator | the loader report; outlet and rep counts against the workbook | tooled (never run on the real file; fleet-size timing not measured) |
| B4 | **Accounts for the other roles:** AMO 1,049, TSO 291, DMO 50, Wing Manager 10, National 20 (`credentials-plan.md`): created with their scope and usernames (role-prefixed form still to confirm with the owner). | lane, owner confirms the names list | counts per role against the plan | **not built** (the plan exists; the generator that creates them does not) |
| B5 | **First passwords, wave by wave:** the batch of A5 with `--territories <the wave's territories>` (an account with no password cannot log in, so this is the interim wave lever). Portal roles get passwords through the admin reset flow. Plaintext lists go to the owner's Drive folder as in A6. | laptop operator, owner | counts per wave; no account of a later wave has a password | tooled for SR, AMO, TSO; portal roles and the six workbooks not built; the private-database reach is open (below) |
| B6 | **Wave controls.** The design is `cfg.flag.new_app_login_enabled` per wave (rollback is a flip) and `cfg.release.wave_pct` (staged exposure by device hash). | owner | n/a | **not built**: neither key is registered. What exists: `cfg.release.min_version_code` and `cfg.release.blocked_version_codes` (per build, not per wave), the user status in the admin portal (disable or enable one account), and B5's password issue per territory |
| B7 | **Per wave, day T-1:** final delta import (B2), pre-bind day (A9) at the distribution houses, TSOs read Device OTPs, bulk Device OTP pre-issue per zone is audited (D-103). | TSO, DMO, lane | the wave's SRs bound, logged in once, bundle cached | partly tooled (OTP panel, enrolment tokens); the delta import is not built |
| B8 | **Per wave, day 1:** the wave's SRs sell in Aron; the vendor app is set read-only for the wave by the vendor (outside this system); watch login and Submit % for the wave, sync health, the nightly reconcile, support tickets. | owner, TSOs, helpdesk | Submit % and the exception lists in the dashboards; the Final Submit counts of each SR | **manual** (the vendor-side switch is not ours); a login-percent tile per wave is not built |
| B9 | **No next wave until this one is clean** (docs/11 step 4): a day of clean Submit %, no open reconcile finding, no category C. | owner | recorded in DECISIONS.md | manual |
| B10 | **Decommission the vendor app** only after every wave is stable and a final reconciliation passes. | owner with the vendor | the reconciliation report | not built (no final reconciliation tooling; the vendor side is outside this system) |

---

# Rollback

| What went wrong | Action | Who | How verified | Mark |
|---|---|---|---|---|
| A bad server deploy | `docs/runbooks/rollback-bad-deploy.md` (traffic back to the previous revision, or the `rollback_sha` deploy in the single-revision profiles). Phones keep working offline and upload later. | lane/lead | health `build` = the rollback commit | tooled (not drilled on the final account) |
| A bad migration | `docs/runbooks/rollback-bad-migration.md` (forward fix; point-in-time restore as the last resort) | lane/lead, owner approves a restore | the restore drill record | tooled (restore drill not run on the final account) |
| A bad app build | no downgrade: roll forward within 24 hours; `cfg.release.blocked_version_codes` stops new captures on that build and never blocks upload | lane/lead | the build disappears from new captures; the outbox drains | tooled |
| **Pilot goes wrong (A)** | The pilot SRs never stopped using the vendor app, so the vendor app is already the record. Set `cfg.flag.parallel_run_mode` to `capture_only` or leave it on, stop selling in Aron, and disable the pilot accounts in the admin portal (a disabled account cannot sign in again; what the phones captured keeps syncing and stays stored, marked `parallel`). | owner, lane | the accounts show disabled; a late upload of a captured record still lands | tooled (portal); not drilled |
| **A fleet wave goes wrong (B)** | Design: flip `cfg.flag.new_app_login_enabled` for the wave to false and let the vendor app carry on. **Built today:** the reps of the wave return to the vendor app (the vendor side lifts the read-only mode, outside this system); disable the wave's accounts in the admin portal (one by one; there is no bulk disable); captured rows keep uploading and are preserved. Nothing is deleted. | owner, TSOs, lane | no new Aron memos from the wave; the pending counts reach zero | **not built** as a flip; manual interim as stated |
| Aron has sold a day that the vendor does not know | The vendor app is the retailer's record in the pilot; in a wave Aron is. A memo captured in Aron stays in Aron; the correction path is the void and the paper-backfill flows already in the portal. | owner, finance | the memo list and the dues ledger | manual |

---

# Opening dues and points are zero (D-OWNER-DUES-POINTS-01)

The owner decided that at launch the cycle count starts from zero again: **no opening due per outlet and no Astha point balance is carried from the vendor.** Consequences, so nobody builds or expects an import:

- `docs/11` lists "open dues and loyalty balances" in the import order and "total outstanding dues, loyalty balances" among the control totals; `docs/15` F-SYS-082 and `docs/16` s12.6 name a delta contract with "dues per memo" and "loyalty". **All of that is superseded for dues and points:** both sides of every such comparison are zero by decision. The loader of the dump (built: `docs/runbooks/apsis-load.md`) does not read, convert or load them, and the reconciliation report has no dues or points line.
- No code in the repository imports a due or a point balance. The ledger has an `opening_balance` entry kind (the finance adjustment table `app.dues_adjustment` has only `correction` and `write_off`); **the entry kind stays unused at launch**. Nothing checks for them, nothing is created, and a read-only count of 0 is the verification (A3).
- What a retailer sees: Aron's "previous due" starts at 0 for every outlet. Any due the retailer owes from the vendor era stays with the vendor and is not in Aron. That is the owner's decision; the SRs and TSOs should be told before the first wave (a Bangla briefing line is a manual task).
- Astha tiers are imported as the field has them (D-OWNER-PARITY-02 M06, M07) as outlet attributes; their **points** start at 0.

---

# What is not built (the list behind the marks)

1. **TSO app and parallel mode:** the TSO app prints no memo and reads no key; nothing was built for it.
2. **`dw.v_parallel_compare`** and the vendor-figures import behind the daily comparison (F-SYS-043, F-SYS-082).
3. **The Apsis delta import** (a second dump after the first) and a `dw` view that shows the imported history beside live figures. The dump loader, crosswalk and reconciliation report are built (`docs/runbooks/apsis-load.md`) and proved on synthetic files only.
4. **`cfg.flag.new_app_login_enabled`, `cfg.release.wave_pct`, `cfg.flag.pilot_in_rollups`** (registered in no migration; docs/19 names them), `cfg.ops.kill_switch`.
5. **Bulk creation of AMO, TSO, DMO, Wing Manager and National accounts**, a bulk disable, and the six credential workbooks (the batch writes a CSV).
6. **A way to reach the private final database** from the machine that runs the batch (see the questions).
7. **Login-percent tile per wave**, final reconciliation and Apsis decommission tooling, RB-52 geo-restore.

# Questions only the owner can answer

1. Which parallel mode does the pilot use, `print_test_watermark` (docs/11's named default) or `capture_only`? (Q49, still open.)
2. Should a **credit memo** captured in parallel mode also stay out of balances? D-152 names collections only, which is what is built; the stricter rule needs a column on the memo table and one more server rule.
3. The final database is private (VNet). Which way may the batch reach it: a temporary jump host or a one-off container job in the VNet that writes the file to a private storage container the owner reads? (The batch itself is the same either way; the owner must approve the access path.)
4. May the pilot start before the Apsis dump loader exists? (Opening dues and points are zero, Apsis stays the record; the history matters for MTD and reports, not for selling.)
5. Phone side of parallel mode (questions where the spec is silent, built small): (a) does the AMO memo-find list keep the outlet's "বাকি" (outstanding due), or must it be hidden in parallel mode too; (b) should the stock slip and day summary of the SR carry the test band as well; (c) is the English line under the Bangla band wanted; (d) should a cancel slip and a due receipt print at all in `capture_only`, as built they cannot be printed from the app anyway.
6. Usernames of AMO, TSO, DMO and Wing Manager accounts: the proposed role prefix (`amo-`, `tso-`, `dmo-`, `wm-`), and the names list (`credentials-plan.md`, "Open with the owner").

## Real accounts in the final account (owner decision 2026-12-04)

The final account gets no demo accounts. The order, the commands, the confirm tokens and what each run prints are in
`docs/reference/real-accounts.md`: first SUPERADMIN (`bootstrap-admin`), master data (`master-load`), supervisor and portal roster
(`roster-load`), first-time credentials (`first-passwords`), then the six workbooks on the owner's laptop. In the final account each
of them is an in-VNet job run that the owner approves in GitHub and that prints counts only. A first-time password now expires
(default 30 days; the bootstrap password 24 hours) and must be changed at first login. The single-file `--out` form in row A5 keeps
working for a pilot; the real run uses `--out-dir` with the confirm token. None of this has run against a real database yet. The steps for the final account, with who does what, are in `docs/runbooks/real-accounts-final.md`.
