# Runbook: the real accounts in the final account

Owner decision 2026-12-04: "here in the final one, stop doing 'demo account' things, create and load the real user accounts
(make credentials)". Decisions D-REAL-ACCOUNTS-01 to 19. What the commands do: `docs/reference/real-accounts.md`.

**Nothing in this runbook has been run.** The commands are proved on synthetic rows in CI. The job, the landing account and the
workflow are proved by offline template and script tests only (`infra/tests/check_infra.py`, a fake `az`). The first real run
is the one below, in the final account. The first run of every step is a dry run for that reason.

## What exists and who may touch it

| Piece | Where | Who can use it |
|---|---|---|
| The job `caj-aron-final-ops-runner` | `infra/apps.bicep`; inside the VNet; the only thing that reaches the private database | started only by the workflow `ops-run`; as deployed it does nothing (`ARON_OPS_COMMAND=none` exits 2) |
| The workflow `ops-run` | `.github/workflows/ops-run.yml` | started by hand from the integration branch; runs only after the owner approves it in the GitHub environment `azure-final`; refuses when that environment has no required reviewer |
| The landing account (`rg-aron-ops-landing`, containers `ops-input` and `ops-output`) | `infra/ops-landing.bicep`, `infra/scripts/ops-landing.sh` | the owner (his own Azure sign-in, from his own address) and the job. Nobody else: not the deploy identity, not the api, worker, web or migrate identities, not a lane |
| The inputs and the credential files | the owner's laptop, outside every repository | the owner |

What is public: the run pages and logs of `ops-run` (the repository is public). They show the inputs of a run as typed
(command, mode, roles, territory codes, business date, run id, confirm token), the execution name, and the runner's own lines:
counts, SHA-256 values, dates, fixed codes. They never show a name, a phone, a username or a password.

What the owner should know before the first login day (changed 2026-12-05, D-ACCOUNTS-VENDOR-01): SR and AMO sign in with the
username and the password they use today, with no forced change. Only the position accounts (TSO, DMO, Wing Manager) and the
head-office users get a new first password, which they change at first login.

## Who does what

* **Owner:** his Azure sign-in (steps 2, 5, 6 download, 9 download, 10), the approval of every `ops-run` run, the first login of
  the SUPERADMIN, the hand-over of the workbooks.
* **Lead (laptop session):** everything else: variables, deploys, starting the runs, reading the counts, the status page.

`G` below stands for `--final-subscription-id <final-subscription-id> --ack "real accounts are created in the final account only"`.
All `ops-landing.sh` commands run in Git Bash on the owner's laptop after `az login` and `az account set --subscription <final-subscription-id>`.

## Steps

### 0. Before anything

1. The lane is merged, the final deploy is green, and migration V0353 is applied there.
2. `azure-final` has the owner as required reviewer (`tools/github-governance.ps1`). `ops-run` checks this itself and stops without it.
3. No real account exists yet and no demo account exists: a deploy to final seeds nothing (`infra/deploy.sh`).

### 1. Switch the job on (lead)

```
gh variable set ARON_OPS_RUNNER --body true
gh workflow run deploy.yml --ref claude/wonderful-thompson-k6ejnf -f environment=final
```

After the deploy the job and its identity `id-aron-final-ops-runner` exist. The job is inert.

Database login: the job uses the migration login (`aron-db-direct-url`) unless the variable `ARON_OPS_DB_SECRET` names another
Key Vault secret. This is D-REAL-ACCOUNTS-14 and needs the owner's yes before step 6.

### 2. Create the landing account (owner, once)

```
infra/scripts/ops-landing.sh deploy G --region southeastasia --owner-ip <your-public-ip>
```

It looks up the job's identity, the private endpoint subnet and the blob DNS zone in `rg-aron-final` itself and refuses to
create anything without them. It prints the account name and two URLs. The lead then sets them and deploys once more, so the job
knows its containers:

```
gh variable set ARON_OPS_INPUT_URL --body "<inputContainerUrl>"
gh variable set ARON_OPS_OUTPUT_URL --body "<outputContainerUrl>"
gh workflow run deploy.yml --ref claude/wonderful-thompson-k6ejnf -f environment=final
```

### 3. Quiet server logs (lead, with the owner's Azure sign-in)

```
az postgres flexible-server parameter set -g rg-aron-final -s <server> --name log_error_verbosity --value terse
```

A failed insert would otherwise write the offending key values into the server log. The runner itself prints no error text.
This parameter is not in the templates; set it back to `default` after step 10 if the detail is wanted again.

## The order since 2026-12-05: the users of the current system keep their usernames and passwords

Owner decisions of 2026-12-04 (D-ACCOUNTS-VENDOR-01 to -07 in `DECISIONS.md`): SR and AMO keep today's usernames AND passwords
("Keep current ones"); the first administrator is the generic account `superadmin`; no second factor, no bind code ("stop all
the phone verification or 2fa etc."); after Final Submit the zone-day is locked (G-12); TSO, DMO and Wing Manager are numbered
position accounts with first passwords; the source of truth is the vendor system's own tables.

**Steps 1 to 3 and step 10 below stay as they are. Steps V1 to V10 here REPLACE steps 4 to 9.** The old steps 4 to 9 remain
as the description of each command's output and of the workbook path (`build_account_inputs.py`), which is no longer the plan.
Every `ops-run` run is started by the lead, approved by the owner on the run page, dry run first, then apply with the token.
Nothing here has been run in the final account.

### V1. Build the input files from the vendor tables (owner's laptop, outside every repository)

```
python -I tools/data/build_vendor_inputs.py --dump-dir <folder of the vendor master_*.sql files> --out-dir <new empty folder> --with-passwords
```

It writes `master.csv`, `roster.csv`, `geo-radius.csv`, `passwords.csv`, `exceptions.csv` and `summary.txt` and prints counts
only. `passwords.csv` holds the SR and AMO passwords of today in clear text: it exists on the owner's disk and, for the time of
steps V2 to V8, in the private input container, nowhere else. It is never opened, mailed, copied or committed. Check
`summary.txt` and resolve `exceptions.csv` with the owner. Use the freshest vendor extract there is: a password a user changed
in the vendor system after the extract will not work.

### V2. Upload (owner)

```
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/master.csv --as master.csv
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/roster.csv --as roster.csv
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/geo-radius.csv --as geo-radius.csv
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/passwords.csv --as passwords.csv
```

No hash and no size are printed for `passwords.csv`, on the laptop or in a run.

### V3. The day-one settings (config step)

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=final-config -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=final-config -f mode=apply -f confirm=<token>
```

One audited config change by `aron.system`: `cfg.auth.mfa_required_roles` = `[]`, `cfg.auth.bind_otp_required` = `false`,
`cfg.day.late_sync_after_final_policy` = `reject`. Expect `ops: final-config mode=applied keys=3 changed=3 unchanged=0`. A
second run prints `changed=0`. The API reads the new values within 30 seconds. Each value can be set back in the portal's
config editor.

### V4. The first administrator `superadmin`

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=bootstrap-superadmin -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=bootstrap-superadmin -f mode=apply -f confirm=<token>
infra/scripts/ops-landing.sh download G --account <account> --execution <execution name> --to <new empty folder outside any repository>
```

No input file. The password is in `<execution>/bootstrap-superadmin/credentials.csv` and works for 24 hours: the owner signs
in to the portal with `superadmin` and that password, chooses a new one, and is in. No authenticator is asked for (V3 must be
done first; without it the portal asks for TOTP enrolment). Unused after 24 hours: the same command with
`-f switches=reissue-expired`.

### V5. Master data (hierarchy, routes, outlets, SR accounts)

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=master-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=master-load -f mode=apply -f confirm=<token> -f business_date=<date the dry run printed>
```

Compare the counts with `summary.txt` (old step 7 has the details). SR accounts are created here, without a password.

### V6. Roster (AMO accounts and the position accounts of TSO, DMO, Wing Manager)

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=roster-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=roster-load -f mode=apply -f confirm=<token>
```

One AMO account per AMO of the vendor table; one numbered account per territory (`tso<code>`), division (`dmo<code>`) and wing
(`wm<code>`), each with its hierarchy scope.

### V7. Geofence distances of the vendor system

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=geo-radius-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=geo-radius-load -f mode=apply -f confirm=<token>
```

After V5 (it needs the territories and outlets). Values of `cfg.geo.radius_m` at territory and outlet scope; `unknown_code`
counts rows whose territory or outlet is not in the database.

### V7a. Products (tree, SKUs, current prices)

On the owner's laptop, outside every repository (counts only are printed; the workbook is the owner's product master, sheet `Product Master`):

```
python -I tools/data/build_product_inputs.py --workbook <product master .xlsx> --out <new empty folder>
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/products.csv --as products.csv
```

Then, in the final account (dry run first; `business_date` is the Dhaka day the prices take effect, today or later, and must be typed again with the apply):

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=product-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=product-load -f mode=apply -f confirm=<token> -f business_date=<date the dry run printed>
```

It creates the tree (category, segment, brand, variant, matched by name within the parent), the SKUs (matched by code) and the current prices
(`outlet`, `cc`, `distributor`, `reporting`; money in integer milli-taka of one base unit; the NTO price is not loaded). A SKU with outlet
price 0 is loaded inactive without prices. A price gets a new effective row only when its value differs from the one in force on the
business date. Prices go through one `app.price_batch` (status `published`, submitted by `aron.system`, price-list version bumped; your
approval of the run is the approval). Rows with a problem are rejected one by one and counted by code (`ops: reject code=... rows=...`);
the others load. It can run in any order after the database is up; a second run of the same file changes nothing.

### V8. Today's passwords of SR and AMO

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=password-import -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=password-import -f mode=apply -f confirm=<token>
```

After V5 and V6 (it needs the accounts). The dry run prints `ops: rows read=.. eligible=.. applied=0` and one
`ops: count code=<reason> rows=<n>` line per reason a row is left out (`unknown_username`, `role_not_sr_amo`, `disabled`,
`already_has_password`, `empty`, `hash_shaped`, `duplicate_in_file`, `bad_row`). Only an active SR or AMO without a password
gets one. Each value is hashed with Argon2id before it reaches the database; no forced change, no expiry. For a fresher
extract before go-live: build and upload again, then the same two runs with `-f switches=replace-unused`, which also replaces
an imported password nobody has changed since.

### V9. Delete the passwords file (owner, the same hour)

```
infra/scripts/ops-landing.sh purge G --account <account> --what input
python -I tools/data/build_vendor_inputs.py purge --out-dir <the folder of V1>
```

The job cannot delete from the input container (its identity can only read there), so this step is the owner's and it is
mandatory. `purge --what input` removes all four input files; the storage account keeps removed blobs recoverable for one day
(soft delete), then they are gone. The second line deletes the laptop copies.

### V10. First passwords of the position accounts (and later of head-office users)

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=dry-run -f roles=TSO
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=apply -f roles=TSO -f confirm=<token>
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=dry-run -f roles=DMO,WM
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=apply -f roles=DMO,WM -f confirm=<token>
```

Download each execution's files the same day and hand them over as in old step 9. NEVER run `first-passwords` with `SR`, `AMO`
or `SR,AMO,TSO` on this path: an SR or AMO whose password was not imported would get a random one (it never touches an
account that already has a password). Accounts the import left out are reset one by one in the portal instead. National,
Brand and Admin users are created by `superadmin` in the portal; presets come later. Then step 10 (clean up).

What is NOT done by these steps (see `docs/status/accounts-vendor.md`): a phone must still be enrolled (enrolment token)
before its first sign-in; BR, Institutional and AMO routes and SRs without a route are not loaded; no product or price list.

### 4. Build the inputs (lead and owner, on the owner's laptop, outside every repository)

```
python -I tools/data/build_account_inputs.py --master-xlsb <file> --hierarchy-xlsx <file> --field-forces-sql <file> --dep-sql <file> --out-dir <new empty folder>
```

Check `summary.txt` and resolve `exceptions.csv` with the owner (an earlier counts-only trial showed five: four AMO zones that
are not in the master, one zone with two AMOs). Then write `bootstrap-admin.csv` by hand in the same folder: the header
`username,full_name,email,nonce` and exactly one row. The fourth cell is a random value made for this file, 32 hex characters:

```
python -c "import secrets; print(secrets.token_hex(16))"
```

It keeps the confirm token of the run from saying anything about the person; a file without it is refused. Keep the file until
step 10: the same file is needed again if the first password has to be reissued.

### 5. Upload the three files (owner)

```
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/bootstrap-admin.csv --as bootstrap-admin.csv
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/master.csv --as master.csv
infra/scripts/ops-landing.sh upload G --account <account> --file <folder>/roster.csv --as roster.csv
```

Each prints the file's SHA-256 (on the laptop only). The `master-load` and `roster-load` runs later print the same value as
`ops: input sha256=...`: if they differ, stop. The `bootstrap-admin` run prints no hash and no size of its one-row file.

### 6. The first SUPERADMIN

Every run is started the same way (lead), approved by the owner on the run page ("Review deployments"), and prints its
execution name:

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=bootstrap-admin -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=bootstrap-admin -f mode=apply -f confirm=<token of the dry run>
```

The dry run prints `ops: bootstrap-admin mode=dry-run would_create=1 would_reissue=0` and `ops: confirm token=...`. The apply
prints `created=1 reissued=0 files=1` and the expiry. Then, the same day (owner):

```
infra/scripts/ops-landing.sh download G --account <account> --execution <execution name> --to <new empty folder>
```

The file is `<execution>/bootstrap-admin/credentials.csv`. The password works for 24 hours: sign in to the portal, choose a new
password, enrol the authenticator (TOTP). This command creates an account once per database. If the 24 hours pass unused, the
same account gets a new password with the switch `reissue-expired`: see "When something goes wrong".

### 7. Master data

Pick a quiet window. Dry run, compare the counts with `summary.txt`, then apply with the token and the business date the dry
run printed:

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=master-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=master-load -f mode=apply -f confirm=<token> -f business_date=<date>
```

Defaults (D-REAL-ACCOUNTS-05, owner inputs): coordinates not confirmed, outlets without a visit plan stored, outlets of routes
without a rep archived. The switches `coordinates-confirmed` and `hold-no-visit-plan` change the first two; a switch used in
the dry run must be used in the apply (it is part of the token). The full report with sample codes is
`<execution>/master-load/report.txt` in `ops-output`, never in the log. An apply that was cut off is resumed with
`-f run_id=<run id the apply printed>`.

### 8. Roster (supervisors and portal accounts)

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=roster-load -f mode=dry-run
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=roster-load -f mode=apply -f confirm=<token>
```

A dry run with row errors is red and prints the error codes with counts. The lines `row N: code` are in
`<execution>/roster-load/errors.txt`: download, correct `roster.csv` on the laptop, upload again, dry run again. Nothing is
applied while one row is wrong.

### 9. First passwords, per role and per wave

```
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=dry-run -f roles=SR -f split=territory -f territories=<codes of the wave>
gh workflow run ops-run.yml --ref claude/wonderful-thompson-k6ejnf -f command=first-passwords -f mode=apply -f roles=SR -f split=territory -f territories=<the same codes> -f confirm=<token>
```

Then, **the same day** (owner): download with the execution name as in step 6, and build the workbooks on the laptop:

```
python -I tools/data/make_credential_workbooks.py --credentials-dir <download folder> --master-csv <folder>/master.csv --roster-csv <folder>/roster.csv --out-dir <new empty folder>
```

Credential files are deleted from `ops-output` two days after they are written. A file that was not downloaded in time is
gone, and its accounts hold a password nobody knows until it expires (30 days) or an administrator resets it in the portal.
Download first, then start the next wave.

Role sets the workflow offers: `SR`, `AMO`, `TSO`, `SR,AMO,TSO`, `DMO`, `WM`, `DMO,WM`, `NATIONAL`, `BRAND`, `ADMIN`,
`ANALYST`, `SUPPORT`, `ADMIN,ANALYST,SUPPORT`. The 20 numbered National accounts get a password only when that role is run.
A first password works for 30 days and must be changed at first login.

### 10. Clean up (owner, then lead)

```
infra/scripts/ops-landing.sh purge G --account <account> --what all
infra/scripts/ops-landing.sh remove-owner-ip G --account <account> --owner-ip <your-public-ip>
```

`purge` empties both containers: the credential files, and `master.csv`, `roster.csv` and `bootstrap-admin.csv`, which hold
names and phones. This step is mandatory: the lifecycle rules of the account (2 days, 30 days) are a second net, not the plan. Removed blobs stay recoverable for one day (soft delete), then they are gone. After the workbooks are handed
over, delete the download folders on the laptop and say so. The lead records the counts of every apply in
`docs/status/real-accounts.md`. When no further wave is planned the owner deletes the group `rg-aron-ops-landing`; the job
stays in `rg-aron-final`, inert (setting `ARON_OPS_RUNNER` back does not remove it; `az containerapp job delete` does).

## When something goes wrong

| What you see | What it means | What to do |
|---|---|---|
| The run is red and the last line is `ops: done exit=2` | refused; nothing was changed. The code is on the `ops: refused code=...` line | fix the cause (wrong or stale token, wrong file, bad value) and start a new dry run |
| The run is red with `ops: done exit=1` | failed. A class name or a code is printed, never a message | read the code; `uploads-removed ... orphaned=0` means no credential file of that run was left behind. With `orphaned` above 0 the owner runs `purge --what output` before anything else |
| The run is red and says the final line did not arrive | the job's log reached Log Analytics late. The job may have finished, also an apply | **do not start it again.** Wait some minutes, then `-f command=read-log -f execution=<execution name>` |
| `ops: failed class=...` right after `ops: target` | the job cannot write its work directory or cannot reach a container | check that the two URL variables are set and the final deploy ran after step 2 |
| `refused code=..._does_not_match_...` on the target | the database the job is connected to is not the one the template states | stop; this is the guard working. Do not override anything |
| A wave's first passwords expired unused | 30 days passed | `first-passwords` with the switch `reissue-expired` (dry run, then apply) |
| The SUPERADMIN password expired unused (or its file was lost: wait until the 24 hours have passed) | the bootstrap cannot create a second account, but it can reissue | with the same `bootstrap-admin.csv` still in `ops-input`: `-f command=bootstrap-admin -f switches=reissue-expired -f mode=dry-run` (prints `would_reissue=1` and a new token), then the same with `-f mode=apply -f confirm=<that token>`, then download as in step 6. It is refused unless the account never logged in: active, password never changed, no authenticator, expired, and no other SUPERADMIN. Audit row `user.bootstrap_superadmin.reissue` |
| The SUPERADMIN changed the password and then lost it, or lost the authenticator, and there is no second SUPERADMIN | the reissue refuses an account that has logged in | there is no automated path. It needs a deliberate, separately reviewed database action by the owner (break-glass, not built). Create a second SUPERADMIN in the portal on day one to avoid this |
| A user lost a first password | | an administrator resets it in the portal (one account at a time) |

The loads are idempotent: a second `master-load` or `roster-load` apply of the same file changes zero rows. A first-password
apply never touches an account that already has a password.

## Not proved, and accepted risks

* No step has run against Azure. In particular: that an execution started with a container override behaves as the offline
  test assumes, that the job's identity resolves the landing account through the private endpoint, and how long the console
  log takes to reach Log Analytics (the script waits up to 20 minutes for the final line).
* The deploy identity can start the job with another override, so it could reach the database secret and, through the job's
  identity, `ops-output`. The same is true of the migrate job today. Mitigations: the required reviewer, two-day retention,
  purge after each hand-over.
* The first SUPERADMIN changes the password before the authenticator is enrolled (trust on first use), bounded by 24 hours.
* Soft delete keeps a removed credential file for one day.
* TSO, DMO, Wing Manager and National accounts are positions, shared until people are named.
* File hashes, counts, territory codes of a wave and the confirm tokens are public in the run pages.
* Lines the runner did not print (for example the JVM's start-up notice) are withheld from the public log but are stored in the
  environment's Log Analytics like every console line.
