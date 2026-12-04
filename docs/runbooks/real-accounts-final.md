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

What the owner should know before the first login day: every password is new. The usernames of SR and AMO are the ones they
use today; the password is the one visible change, and each user must choose a new one at first login.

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
