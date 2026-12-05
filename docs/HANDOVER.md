# Aron Rebuild: Handover

**Written 2026-12-04, at integration head `bfe25179a` (train 157).** This is a snapshot. `docs/status/train.md` and `DECISIONS.md` stay the source of truth; where this file and the repository disagree, the repository wins (D-HANDOVER-DOC-01).

This file is for a new Claude account (or engineer) that has only this GitHub repository and no memory of earlier sessions. It says what the project is, how it was built, where it stands, what could not be done, and what to do next.

Words used for honesty in this file:

- **built**: code and tests are on the integration branch.
- **built but unverified**: code and tests exist, but nothing was run on a real phone, printer, browser against real data, or the final account.
- **not confirmed**: the writer could not check the point in the repository.
- Nothing here is a guarantee. The system is designed and tested; it is never "cannot fail".

---

> **Update, 2026-12-04, after this document was checked:** the lead's notes branch `lane/lead-docs-1022` has been merged into the integration branch. Wherever this document says something is "not on INT" and points to `lane/lead-docs-1022`, read it on INT instead: `docs/status/lead-state.md`, `docs/status/config-portals-audit-2026-12-03.md`, `docs/status/vendor-logic-reconcile-2026-12-03.md`, and the five owner decision entries in `DECISIONS.md`. Housekeeping step 3 in section 9 no longer needs the copy of those entries. The lane `lane/target-portal-2` was being built in the lead's session when this was written; if the branch is not on `origin`, start it again as section 7 describes.

> **Update, 2026-12-04, train 158:** `lane/target-portal-2` is finished, reviewed and merged as train 158 (contract 1.56.0, migrations V0329 to V0332). Read its row in `docs/status/train.md` for what it built and what is still missing from the targets portal. Next free numbers: contract 1.57.0, migration V0333. Train 157 is live on the dev environment with APK artifact `aron-release-signed-dev-2792` (name from the lead's session).

## 1. Read this first

### 1.1 What the project is

Aron is the field-sales platform of AKTCL. A vendor (Apsis) runs the current one. This repository is a clean-room, in-house rebuild that AKTCL owns:

- three native Android apps: SR (sales representative), AMO and TSO (supervisors);
- a web dashboard and an admin portal;
- one Ktor backend, one PostgreSQL 16 database, hosted on Azure.

The goal is to move about 8,500 field users off the vendor app with no lost selling day. The apps must work a full day offline, sync without ever doubling a sale, and look and behave like the current Aron.

`CLAUDE.md` at the repository root is the binding brief. **One part of it is outdated:** its "Recommended stack" and "Monorepo structure" sections (Flutter, Node.js, `/api`, `/app`) were never followed. The decided stack is native Kotlin apps, a Ktor backend and a Next.js web app. `docs/24-build-spec.md` holds the real build rules.

### 1.2 Where it stands, in ten lines

1. Integration branch (called INT): `claude/wonderful-thompson-k6ejnf`, head `bfe25179a`, train 157, 2026-12-04.
2. API contract `contract/openapi.yaml` is version **1.55.0**. Highest migration is **V0321** (240 files in `db/migrations/`).
3. All three apps, the backend, the web dashboard, the admin portal and about 67 report pages are built and pass CI.
4. Only ONE environment exists: `dev`, in a temporary TEST Azure account, pilot size. Every green CI run on INT deploys there automatically.
5. The move to the final Azure account has not started. `tools/final-move.ps1` has never been run. Only the owner can sign in.
6. Almost nothing was verified outside CI: no full walk on a real phone, no printer test after the last fixes, no browser walk of the portal, no real master data, no comparison with vendor figures.
7. Several programme and payout rules are not built because the vendor's rule is not known (section 7.1).
8. In flight: `lane/target-portal-2` (contract 1.56.0, migrations V0329 to V0336). It was not on `origin` when this file was written. Next free numbers after it: contract **1.57.0**, migration **V0337**.
9. `main` is the protected release branch. No pull request has ever been opened, because the owner has not approved the release flow.
10. The original plan was seven days (2026-10-05 to 2026-10-11). The work is in its ninth week. The owner's pilot/UAT target is 2026-12-07 (D-OWNER-UAT-01, 2026-11-30; not on INT, recorded on `lane/lead-docs-1022`).

### 1.3 The three things to do next

1. **Finish `lane/target-portal-2` and ship train 158.** First confirm train 157 reached dev: the dev `/v1/health` must show build `bfe25179a`, and the Flyway output of the migrate job should be read (it is in the deploy workflow's log, section 4.4). Steps in section 4.
2. **Move to the final Azure account with the owner.** Runbook `docs/setup/move-to-final-account.md`, script `tools/final-move.ps1`. The owner runs it on the owner's laptop. After the move, remind the owner of the "vendor rule unknown" list in section 7.1; the owner asked for that reminder.
3. **Verify on real things.** Load real master data, walk the apps on phones, test the MP-58N printer, walk the portal in a browser, and compare figures with vendor output. Scripts and starting files are in section 9.

### 1.4 Reading order

| Order | File | Why |
|---|---|---|
| 1 | `CLAUDE.md` | Binding brief and the owner's standing rules. Ignore its Flutter/Node stack block. |
| 2 | This file | The map. |
| 3 | `docs/status/train.md` | The log of every train. The newest train row is the last row of the table, just above the heading "Open reds". Old integrator handover blocks follow it. |
| 4 | `DECISIONS.md` | Every decision, append-only. Search by id (`D-...`). Sections A to S are the October plan; later rows are by lane and train. |
| 5 | `docs/24-build-spec.md` | Build mechanics, module table, test rules. It wins on build questions. |
| 6 | `docs/26-lane-playbook.md`, `docs/29`, `docs/30` | How lanes work, model routing, environments and release. |
| 7 | `docs/28`, `docs/34`, `docs/ui-reference/PARITY-SPEC.md` | Environment sizing, the owner's portal directive, the look. |
| 8 | `docs/status/infra-final.md` (section 3: owner steps for the final account), `docs/status/owner-actions.md` | Readiness of the final account and what only the owner can do. `owner-actions.md` is STALE (its two sections are dated 2026-10-15 and 2026-10-22); use section 7.2 of this file instead. |
| 9 | `docs/reference/apsis-calculation-logic-2026-12.md`, `docs/reference/apsis-gap-list-2026-12.md` | What is known of the vendor's rules, and the gap list. |
| 10 | Branch `origin/lane/lead-docs-1022`, folder `docs/status/` | The lead's own notes, not on INT: `config-portals-audit-2026-12-03.md`, `vendor-logic-reconcile-2026-12-03.md`, `lead-state.md` (current: the header line still says 2026-11-18, but newer dated sections are appended at the END of the file, the latest 2026-12-03 and 2026-12-04; read from the bottom up; it also holds the D-OWNER-UAT-01 day plan), `LOCAL-LEAD-HANDOVER.md`, and newer `DECISIONS.md` rows that are not on INT (section 3.3). |

Precedence when documents disagree (`docs/24`, the "Precedence" paragraph at the top, before section 1): `docs/23` > owner statements in `docs/ui-reference/*` > docs 24, 14 to 22 and `DECISIONS.md` > docs 01 to 13. A later owner decision in `DECISIONS.md` beats an earlier one. The contract beats prose.

---

## 2. Rules you must keep

The full text is in `CLAUDE.md` ("Sponsor standing rules" 1 to 17 and "Non-negotiable constraints" 1 to 8). The owner is one person and the only human. Short form:

| Rule | Short form |
|---|---|
| Size | Pilot size only (5 to 10 users). No fleet resources, no quota requests, no zone/geo redundancy, no WAF or Premium tiers without the owner's written yes (`docs/28`). |
| Git | Never force-push. INT moves only by fast-forward. No pull request until the owner approves the flow. |
| Migrations | Forward-only. Never edit, rename or delete a shipped migration. Never reuse a number. |
| Decisions | `DECISIONS.md` is append-only. Log every assumption with date and reason. |
| Tests and gates | Never skip, disable or loosen a test or a CI gate to get green. Fix the cause. |
| Secrets | Never print or store a secret. Keys live in GitHub secrets and Azure Key Vault only. Secret NAMES are fine. |
| Private data | The repository is public. Raw master data, credential workbooks, report workbooks and the Apsis dump never enter the repository, CI, a log or a cloud session. No personal data in the repository. |
| Vendor systems | Do not reach, call, scrape or reverse-engineer the vendor's running systems. Parity comes from screenshots, manuals, the sanitised master-data profile and the dump STRUCTURE only. |
| Vendor rules | Follow the vendor rule without asking where it is known. Invent nothing where it is not (D-OWNER-FOLLOW-APSIS-01). |
| Honesty | State what was proved and where (CI, dev, phone, final account). Never say "cannot fail". |
| Owner's time | Do the work yourself where you can. Ask the owner only for what needs their account, approval or hands (phones, printer, MFA, billing). Check the rules and docs before asking. |
| Models | T1 work gets an Opus checker, T2 a Sonnet checker, mechanical work goes to Haiku. Never below Sonnet for money, sync, security, geofence, migrations, infra, Bangla or print (`docs/29`). |
| GitHub in cloud sessions | Use `gh api` REST calls. `gh pr`, `gh run` and other GraphQL-backed commands are refused there. |

Non-negotiable product constraints: offline-first; idempotent sync by client UUID; light on battery and data; scope decided on the server; geofence that works offline with anti-spoofing; Asia/Dhaka business date on every transaction; Bangla-first with English.

Rules that changed after `CLAUDE.md` was first written (all recorded in it or in `DECISIONS.md`):

- Rule 17 removed built-in MDM and device-owner mode. The apps instead refuse to run while Developer options are on.
- Rule 2's deferral of programmes was lifted in parts: SR programme screens (2026-11-12), then target, KPI and promotion portals, and promotions that change the memo price (D-OWNER-PROMO-01, 2026-11-30).
- Rule 3 (no Apsis migration): the owner intends the Apsis history to be loaded into the final account (D-OWNER-APSIS-DUMP-01), on the owner's laptop only, at a time the owner chooses. It is not a precondition for the pilot unless the owner says so (open question in section 8). `CLAUDE.md` rule 3 still reads "out of scope" and has not been edited. The loader is built for sales history only (8 of the 26 tables, D-APSIS-LOAD-01); it has never run on real data.

---

## 3. The plan

### 3.1 Original plan

`docs/12-phases.md` set the order: prove the hard part first, then widen.

| Phase | Content |
|---|---|
| 0 | Repository, CI/CD, PostgreSQL schema, login with a scoped token |
| 1 | Vertical slice: one SR, one sale, offline, sync, one dashboard tile |
| 2 | Full SR day: stock, sale, credit, QC, print, dues, check-out, anti-spoofing |
| 3 | AMO and TSO apps |
| 4 | Web dashboards and reports |
| 5 | Programmes: Astha, loyalty, promotions, targets |
| 6 | Admin and master-data portal |
| 7 | Migration, pilot, cutover |

`docs/14-master-build-plan.md` estimated 34 to 38 weeks. The owner asked for seven days, ten at most. `docs/23-seven-day-plan.md` replaced it: Day 1 = 2026-10-05, Day 7 = 2026-10-11, hard cap 2026-10-14. The work was cut into parallel lanes (`docs/25-build-backlog.md` / `.csv`, 619 rows: 490 BUILD, 96 DROP, 33 DEFERRED; `docs/26-lane-playbook.md`).

### 3.2 How it changed

| Date | Event |
|---|---|
| 2026-10-05 | Day 1. |
| 2026-10-07 | Forecast (`docs/status/forecast.md`, which counted 446 rows that day and later counts against 490 BUILD rows): 26 of 446 rows done. Lanes had idled about 15 hours overnight. |
| 2026-10-11, 10-14 | Planned Day 7 and hard cap. Both missed. |
| 2026-10-15 | First SR run on a real phone. A new target of 2026-10-20 was proposed. |
| 2026-10-17 | One-phone proof of mock-location refusal. Sync fuzz suite passed (10,000 schedules). |
| 2026-10-18 | Owner directive: the look must match the existing Aron, screen for screen. The "Calm Glass" design of `docs/32` is superseded for the look. Trains start. |
| 2026-10-22 | Owner directive `docs/34`: seven portal levels, national dashboard, reports, printer fix, packet/dozen/box counting. |
| 2026-11-12 | SR programme screens come into scope. |
| 2026-11-13 | Owner drops built-in MDM. Real master data and Apsis history come into scope for the final account. |
| 2026-11-13 to 11-17 | Four-day stall: the lead session was in a restart loop and all lanes idled. |
| 2026-11-18 | Final Azure account announced as ready. |
| 2026-11-30 | Final account decisions (one pilot environment). Promotions, targets and KPI portals come into scope. Lead moves to a session on the owner's laptop (`docs/status/LOCAL-LEAD-HANDOVER.md`). The owner asks for UAT and the pilot to start within seven days and for lower token use (D-OWNER-UAT-01). |
| 2026-12-03 to 12-04 | Trains 155 to 157: vendor reports, approval engine, configuration portals. |
| 2026-12-07 | Owner's pilot/UAT target (D-OWNER-UAT-01). Not reached at the time of writing. |

Why it slipped, in plain terms: the scope grew with each owner directive; lanes idled when the lead session stalled; and the look had to be rebuilt once to match the vendor's screens. Speed came from parallel lanes; quality came from the review loop in section 4.

### 3.3 Owner decisions in date order

All are in `DECISIONS.md` unless marked. Search by id.

| Date | Id | Effect |
|---|---|---|
| 2026-10-06 | `docs/27` | Target, loyalty and discount programmes deferred. Later partly lifted. |
| 2026-10-07 | rules 13, 14 | Repository public until the product is complete. Maven Central mirror approved for lane containers. |
| 2026-10-18 | rule 14a | Look and flow match the existing Aron from the owner's screenshots. |
| 2026-10-22 | `docs/34`, D-UNITS-02 | Seven portal levels; reports; packets, dozens, box of 25; test geography Gulshan-Banani. |
| 2026-11-06 | D-OWNER-AMO-ANSWERS-01, D-LEAD-ROADMAP-02 | AMO build defaults accepted; portal build order. |
| 2026-11-12 | D-OWNER-SR-PROGRAMMES-01, D-OWNER-ENTERPRISE-01 | SR programme screens in scope; enterprise quality bar (`docs/31`). |
| 2026-11-13 | D-OWNER-MDM-02 | No MDM in the APKs; Developer-options block; layered anti-spoofing; lab exemption per device. |
| 2026-11-13 | D-OWNER-MASTERDATA-01 | Real master data defines hierarchy, codes and enums. Raw file never in the repository. |
| 2026-11-13 | D-OWNER-CREDENTIALS-01/02 | Credential workbooks per role, made in the FINAL account only. |
| 2026-11-13 | D-OWNER-APSIS-DUMP-01 | Apsis history (26 tables) WILL be loaded into the final account. |
| 2026-11-13 | D-OWNER-PARITY-02, D-OWNER-REA-01 | Users must feel nothing changed. No reverse-engineering tool. Astha tiers: Gold, Diamond, Platinum, Titanium. |
| 2026-11-13 | D-OWNER-PREREQ-01 | No check-in, no action. No sale beyond held stock. Check-out submits the day's sales. |
| 2026-11-18 | D-OWNER-FINAL-AZURE-01, D-OWNER-AZURE-MOVE-01/02 | Final account ready; redeploy and copy, since the accounts are in different tenants; old account untouched until the owner confirms. |
| 2026-11-18 | D-OWNER-APSIS-FTP-01/02 | The dump is copied only from inside the office network, on the owner's laptop. |
| 2026-11-30 | D-OWNER-FINAL-AZURE-02 | Southeast Asia; ONE pilot-size environment; budget USD 5,000 a month; access only on the owner's laptop with MFA. |
| 2026-12-05 | D-OWNER-FINAL-PROD-SIZE-01 | "Full size now": the `final` environment is fleet-sized (D8ds_v5, zone-redundant HA, geo backup, read replica; api 3 to 30); budget USD 7,000; Front Door Standard and no WAF stay. |
| 2026-11-30 | D-OWNER-PROMO-01 | Target, KPI and promotion portals are built; a promotion changes the memo price. |
| 2026-11-30 | D-OWNER-APSIS-DUMP-02 | Read the dump's STRUCTURE only. No row enters the repository, CI, a log or a cloud session. |
| 2026-11-30 | D-OWNER-ECC-01 | An external agent toolkit may be used in lane containers after review. |
| 2026-11-30 | D-OWNER-UAT-01 (not on INT) | UAT and the pilot start within seven days (target 2026-12-07); token use must drop. |
| 2026-12-02 | D-OWNER-GAPS-01 (not on INT) | Build every gap between the vendor Aron and ours. |
| 2026-12-03 | D-OWNER-FOLLOW-APSIS-01 (not on INT) | Follow the known vendor rule; invent nothing. |
| 2026-12-02 | D-OWNER-DUES-POINTS-01 (not on INT) | Opening dues and Astha points are not migrated; they start at zero. |
| 2026-12-03 | D-OWNER-CONFIG-PORTALS-01 (not on INT) | Targets, campaigns/promotions and KPIs are configured from the GUI, with approval, no coding. |

"Not on INT" means the id has no row of its own in `DECISIONS.md` on INT (D-OWNER-UAT-01 is not mentioned there at all; the other four are only cited by other rows). All five have their own entry in `DECISIONS.md` on `lane/lead-docs-1022` (near the end of the file; UAT-01, GAPS-01 and DUES-POINTS-01 as bullet rows, FOLLOW-APSIS-01 and CONFIG-PORTALS-01 as headed sections). Read them with `git show origin/lane/lead-docs-1022:DECISIONS.md`. A good first housekeeping task is to copy these five entries to INT unchanged (append only).

A lead default the owner may overrule: **D-MONEY-12**, an Astha gift choice below 100 percent of the quarter target only warns; it does not block.

---

## 4. How the work is done

### 4.1 Roles

- **Lead**: one Claude session. It plans, cuts lanes, reserves numbers, reviews results, builds trains, pushes INT, watches CI and the deploy, and reports to the owner.
- **Lane**: one unit of work on a branch `lane/<name>`, built by a Sonnet agent in its own git worktree (`.claude/worktrees/`).
- **T1 reviewer**: an Opus agent that reads a lane read-only and reports only concrete blocking defects (file, line, failing case). No style notes.
- **Train**: a branch `lane/lead-trainN` that merges several finished lanes, is proved green, and then becomes the new INT head.

Model routing (`docs/29-model-routing-and-autonomy.md`): builders are Sonnet; T1 rows (money, sync, security, geofence, migrations, infra, Bangla, print) get an Opus checker; T2 rows a Sonnet checker; mechanical sub-tasks go to Haiku. Lanes work without waiting for a go-ahead. Keep contexts small and recycle a session at about 450k tokens.

### 4.2 Starting a new lane

1. Read the last row of the table in `docs/status/train.md` and the newest rows of `DECISIONS.md`.
2. **Reserve numbers.** Each lane gets one contract version and one migration range, so two lanes never collide:
   - contract: the next unused minor version (after the in-flight lane: 1.57.0);
   - migrations: a block of numbers above every used and reserved one (after the in-flight lane: from V0337). Leave unused numbers as gaps. Gaps such as V0019 and V0123 to V0129 are by design. Never fill a gap. Reserved by the four train-157 lanes and left unused, never to be filled: V0302 to V0304, V0307 to V0312, V0315 to V0320, V0322 to V0328 (the reservations were V0297 to V0304, V0305 to V0312, V0313 to V0320 and V0321 to V0328; the lead's notes record them).
3. Create the branch from INT in its own worktree, so parallel lanes and the lead's checkout do not disturb each other:
   ```
   git fetch origin
   git worktree add -B lane/<name> .claude/worktrees/<name> origin/claude/wonderful-thompson-k6ejnf
   git -C .claude/worktrees/<name> push -u origin lane/<name>      # first push
   ```
4. Give the builder a written brief: goal, files, reserved contract version and migration range, the decisions it must follow, the tests it must add, and what it must not touch. A lane must not edit `contract/` outside its reserved version. A cross-lane ask is a file in `docs/requests/` (311 exist; contract ones start with `contract-`).
5. The builder works test-first, appends its decisions to `DECISIONS.md` (ids `D-<LANE>-NN`), writes a status file in `docs/status/`, and pushes the lane branch. Pushes to `lane/**` run CI, except a push whose commits touch only `docs/**` or `*.md` (see the end of section 4.3). If a head has no run, dispatch one: `gh api -X POST repos/<owner>/<repo>/actions/workflows/ci.yml/dispatches -f ref=lane/<name>`.
6. The Opus reviewer reads the lane. Each blocking defect goes back to the builder. Repeat until the reviewer reports none.

Migration house style: start with `SET lock_timeout = '5s'`; add a constraint `NOT VALID` in one migration and `VALIDATE` it in the next; expand, backfill, contract over three releases; every table, view and column needs a `COMMENT ON`. File name pattern: `V####__snake_name.sql`.

### 4.3 Building a train

The pattern the lead used for trains 109 to 157:

```
git fetch origin
git worktree add -B lane/lead-trainN .claude/worktrees/trainN origin/claude/wonderful-thompson-k6ejnf
cd .claude/worktrees/trainN
git merge --no-ff origin/lane/<lane-a>     # one --no-ff merge per lane
git merge --no-ff origin/lane/<lane-b>
```

Conflict rules:

| File | How to resolve |
|---|---|
| `DECISIONS.md` | Union: keep every row from both sides. Never drop or reword a row. |
| `contract/openapi.yaml` | Take the highest `info.version`. Keep every changelog line in `info.description`. Where two lanes add values to the same enum, the result is the union under one key. |
| Generated files | Do not hand-merge. Regenerate (below). |
| `docs/status/*.md` | Union. |

Then regenerate and re-pin:

```
python3 tools/slice-contract.py                       # rewrites contract/slices/ (check: --check)
cd web && npx openapi-typescript@7.13.0 ../contract/openapi.yaml -o src/contract/openapi.d.ts
                                                      # same as: npm run gen:contract
ARON_TEST_PG_URL=<jdbc url> tools/data-dictionary/render.sh
                                                      # docs/data-dictionary.md, data-events.md, dw-view-contract.md
```

`render.sh` needs a real PostgreSQL 16 (JDBC URL, role with `CREATEDB`). CI does not run it; CI only fails when the committed files are stale. So run it locally before pushing the train.

"Re-pin counts to reality" means: several tests assert exact counts (schemas and operations in the slices, relations in the dictionary, report keys, config keys, subject types). After a merge the true numbers change. Run the tests, read the real number, and update the pinned value to it. Never change a pin to a number you did not observe, and never delete the assertion.

Then:

1. Push the train branch. CI runs on `lane/**`.
2. Wait for green. Read failures through REST, for example:
   ```
   gh api repos/<owner>/<repo>/commits/<sha>/check-runs
   gh api repos/<owner>/<repo>/actions/jobs/<job id>/logs | grep -E " FAILED$|AssertionError|Execution failed|e: file"
   gh api 'repos/<owner>/<repo>/actions/workflows/ci.yml/runs?head_sha=<full sha>&per_page=3'   # run id and run_number
   gh api repos/<owner>/<repo>/actions/runs/<run id>/jobs                                       # jobs and their ids
   gh api repos/<owner>/<repo>/actions/runs/<run id>/artifacts                                  # aron-release-signed-dev-<run_number>
   ```
   A job that failed on a network or cache error (not on code) is re-run once, after the run has completed: `gh api -X POST repos/<owner>/<repo>/actions/runs/<run id>/rerun-failed-jobs`.
3. An Opus check of the merge itself (did a lane's change get lost, did two lanes cross).
4. Add a row to `docs/status/train.md` (date, train branch and sha, each lane and its sha, contract version, migration range, known gaps). Put it in the same push as the code: every non-docs INT push starts a deploy. A `D-LEAD-TRAIN-NNN-01` row in `DECISIONS.md` was written for trains 113 and 115 to 142 and then dropped; trains 143 to 157 have none, their record is the `train.md` row only. Resume the habit or not, but do not expect to find those rows.
5. Fast-forward INT:
   ```
   git push origin lane/lead-trainN:claude/wonderful-thompson-k6ejnf
   ```
   This must be a fast-forward. If it is refused, INT moved: rebuild the train on the new INT and rerun CI. Never force.

A push that touches only `docs/**` or `*.md` starts no CI run and no deploy (two exceptions: `docs/24-build-spec.md` and `docs/data-dictionary.md` do start CI). When such a head needs a run anyway, dispatch `ci.yml` on the branch (command in section 4.2 step 5). A dispatched `ci` run on INT does not start the deploy: `deploy.yml` follows only `ci` runs that were started by a push.

### 4.4 Deploy and verify

1. **Changed 2026-12-04 (D-OWNER-FINAL-ONLY-01): the test account and dev are retired and nothing deploys by itself.** The push to INT runs `ci.yml` only. A deploy is a manual dispatch of `deploy.yml` on INT with environment `final` (optionally `release_tag=server-vX.Y.Z`; `docs/30` section 2a). The rest of this section describes the old dev host; for the final host use `infra/scripts/print-api-host.sh` or the repository variable `ARON_PROD_API_BASE_URL`.
2. Verify with the health check. The host is the dev Front Door endpoint. It is readable without any sign-in: it is the fallback value of `ARON_API_BASE_URL` in the `env:` block of `.github/workflows/ci.yml` (about line 41). The repository variable `ARON_DEV_API_BASE_URL` overrides it when set (`gh api repos/<owner>/<repo>/actions/variables/ARON_DEV_API_BASE_URL`). `infra/scripts/print-api-host.sh` is for the FINAL account (default group `rg-aron-final`) and needs `az login` on the owner's laptop.
   ```
   curl -s https://<dev host>/v1/health          # "build" must equal the pushed sha; header X-Aron-Api: 1
   curl -s https://<dev host>/v1/health/ready    # 200 = database reachable
   ```
   `infra/scripts/smoke.sh <api-host> [expected-build-sha] [web-host]` does the same and also checks the web `/login` page.
3. Read the migrate job's Flyway output for the new versions. No Azure sign-in is needed: `infra/deploy.sh` prints the last 200 console lines of the succeeded migrate job (Flyway's per-version lines) into the deploy workflow's own log (D-OPS-DEPLOY-LOGS-01).
   ```
   gh api 'repos/<owner>/<repo>/actions/workflows/deploy.yml/runs?per_page=5'      # find the run
   gh api repos/<owner>/<repo>/actions/runs/<run id>/jobs                          # find the job id
   gh api repos/<owner>/<repo>/actions/jobs/<job id>/logs | grep -E 'Migrating schema|Successfully applied|Flyway'
   ```
   This step was skipped for the late trains and is listed as unverified.
4. Note the signed APK artifact from the CI run: `aron-release-signed-dev-<run_number>` (30-day retention, with a manifest and `SHA256SUMS`). The last one the lead noted (in the session, not written anywhere in the repository) is `aron-release-signed-dev-2771` for train 156; confirm it on the Actions run of INT commit `056f791a` (commands in section 4.3 step 2), and remember that artifacts expire after 30 days. The owner installs these on test phones.
5. If the deploy is bad: dispatch `deploy.yml` manually with `rollback_sha` (`docs/runbooks/rollback-bad-deploy.md`). It redeploys the old image by digest, with no build and no migration. For a bad migration see `docs/runbooks/rollback-bad-migration.md`; the fix is a new forward migration.
6. **Deploys to `final` are manual.** The automatic deploy after a green CI run only ever goes to `dev` (that trigger carries no inputs, so the environment defaults to `dev`). Once the final account exists, a train reaches it by dispatching `deploy.yml` on the integration branch with `environment=final`. This needs the repository variable `ARON_FINAL_ACCOUNT=true` and the GitHub environment `azure-final`, both created by `tools/final-move.ps1`.
   ```
   gh api -X POST repos/<owner>/<repo>/actions/workflows/deploy.yml/dispatches \
     -f ref=claude/wonderful-thompson-k6ejnf -f 'inputs[environment]=final'
   ```
   `prod` is reachable only through `promote-prod.yml`.

### 4.5 Resuming after a container restart

Cloud containers are thrown away. Nothing local survives. To resume:

1. `git fetch origin`. Read the last table row of `docs/status/train.md` and the tail of `DECISIONS.md`.
2. List remote lane branches (`git branch -r | grep lane/`). Compare each lane head with INT (`git log origin/claude/wonderful-thompson-k6ejnf..origin/lane/<name> --oneline`). A lane with commits not on INT is either in flight or abandoned; its status file in `docs/status/` says which.
3. Check the lead's notes on `origin/lane/lead-docs-1022` (`git show origin/lane/lead-docs-1022:docs/status/lead-state.md`). Read that file from the bottom: the newest dated sections are appended at the end (latest 2026-12-04), although the header line still says 2026-11-18.
4. Check CI and deploy state of the INT head with `gh api .../commits/<sha>/check-runs` and the dev health check.
5. Anything not pushed before the restart is lost. So: commit and push lane work often, and write state to a status file, not to memory.

Lessons already paid for (from `train.md`):

- Do not wait idle on CI; the JVM jobs take 15 to 25 minutes. Prepare the next thing in parallel.
- Never merge a lane head onto an INT that has moved without a fresh green run.
- A session that only waits for a wake-up can stall for days. Check lanes on a schedule (the rule was every two hours).
- Shared container IPs get HTTP 429 from Maven Central; the mirror in `settings.gradle.kts` exists for that and is skipped in GitHub Actions.

---

## 5. System architecture and technical detail

### 5.1 Stack and layout

| Layer | Choice | Where |
|---|---|---|
| Phone apps | Kotlin 2.4, Jetpack Compose, Room 2.8 with SQLCipher, Hilt, WorkManager | `android/` |
| Server | Ktor 3.6 on Netty, JDBI 3 with hand-written SQL, Flyway 13, HikariCP | `backend/` |
| Shared code | Kotlin Multiplatform: enums and DTOs, and the money, quantity, memo, geo, target and promotion maths | `shared/contract`, `shared/rules` |
| Database | PostgreSQL 16, forward-only migrations | `db/` |
| Web | Next.js 16 (App Router), React 19, Tailwind 4, Node 22 | `web/` |
| Cloud | Azure Container Apps, PostgreSQL Flexible Server, Front Door, Key Vault, Blob Storage; Bicep | `infra/` |
| CI/CD | GitHub Actions, Azure sign-in by OIDC (no stored Azure secret) | `.github/workflows/` |

| Path | Content |
|---|---|
| `android/` | 31 Gradle modules: `app-sr`, `app-amo`, `app-tso`; `core-*` (common, database, network, session, sync, geo, printing, ui, system, media, map); `feature-*` (auth, home, attendance, stock, sale, memo, dayclose, outlet, tasks, amo, tso, tickets, programmes); `dpc` (legacy), `benchmark`, `ui-screenshots`, `core-ui-testing` |
| `backend/` | Modules `platform`, `auth`, `sync`, `masterdata`, `config`, `analytics`, `notify`, `media`, `app` |
| `shared/` | `contract`, `rules` |
| `db/` | `migrations/`, `preflight/`, `seed/`, `perf/`, tests in `src/test/` |
| `contract/` | `openapi.yaml`, generated `slices/`, `fixtures/` (shared test vectors), `redocly.yaml` |
| `web/` | App, BFF handlers, `mock/` API, `tests/` (Vitest), `e2e/` (Playwright) |
| `infra/` | `main.bicep`, `apps.bicep`, `modules/`, `params/`, `deploy.sh`, `scripts/`, `validate.sh` |
| `tools/` | `ci/` gate scripts, `slice-contract.py`, `data-dictionary/`, `loadgen/`, `final-move.ps1`, key-making scripts, packshot tools |
| `docs/` | Specs 00 to 35, `requests/`, `status/`, `runbooks/`, `setup/`, `reference/`, `reports/`, `ui-reference/`, `evidence/`, `reviews/`, `lanes/` |

One root Gradle build (`settings.gradle.kts`, project name `aron`). All versions are in `gradle/libs.versions.toml`; no dynamic versions. Android: compileSdk 37, targetSdk 36, minSdk 26, JVM target 17.

### 5.2 Backend

The server is one container image with three roles chosen by `ARON_ROLE`: `api`, `worker`, `migrate` (`backend/app/.../Main.kt`).

| Module | Job |
|---|---|
| `backend:platform` | Token verifier (`Principal.kt`), `AuthGuard.kt`, `Reach.kt`, `PortalLevels.kt`, `AdminModules.kt`, rate limiter, problem details, `Settings.kt`, `Database.kt` with the Flyway migrator, approval engine (`approval/`), KPI registry (`kpi/`), device proof, audit log |
| `backend:auth` | Login, refresh, MFA, device binding, password rules, `TokenIssuer.kt` |
| `backend:sync` | Bundle, delta, batch ingest (`IngestService.kt`, `SyncApi.kt`), day state, memo checks, dues ledger, geo re-check, programmes, nightly jobs |
| `backend:masterdata` | Admin CRUD (geography, outlets, routes, products, prices, offers, campaigns, loyalty, users), reach calculator (`SqlReach.kt`), targets, support tickets, loaders (`loader/`, `apsis/`) |
| `backend:config` | Config registry, scoped config, release admin |
| `backend:analytics` | Aggregation worker, dashboards, national dashboard, report engine and handlers, export jobs |
| `backend:notify` | Push (FCM), inbox, config-pull push, Play Integrity check |
| `backend:media` | Photo upload ledger, SKU images, client error intake |
| `backend:app` | Wiring (`Wiring.kt`) and `main()`; CLI tools `ApsisLoadCli.kt`, `FirstPasswordBatchCli.kt` |

`app` depends on every module; modules depend on `platform` and `shared`. A new module needs a line in `settings.gradle.kts` and in the module table of `docs/24` section 2.1.

**How a request flows.** All routes are under `/v1`. `/v1/health` is liveness and does not touch the database. Routes are wrapped in `authenticated(deps) { ... }`. The guard, in order:

1. verifies the ES256 token (signature by `kid`, issuer, one audience, expiry);
2. applies the portal-level check (SR and AMO have no web login; NATIONAL is read-only; BRAND sees brand routes only);
3. for phones, checks the `X-Device-Id` header against the token;
4. compares the token's scope version with the user's live `scope_version`; older gives `401 ERR_SCOPE_CHANGED`, and the phone refreshes and pulls a full bundle;
5. blocks a user who still has a temporary password;
6. checks device status (suspended or revoked);
7. applies the admin module check: an ADMIN token carries `modules: {module: "r"|"w"}`; a route that is not mapped to a module is refused (fail closed);
8. requires MFA on write routes for the roles in `cfg.auth.mfa_required_roles`;
9. rate-limits per device or user, then applies the PII reveal gate.

Token audiences: `aron-api`, `aron-upload`, `aron-bind`, `aron-mfa`, `aron-pwchange`. Roles: `SR, AMO, TSO, DMO, WM, TOP (retired), NATIONAL, BRAND, ANALYST, SUPPORT, ADMIN, SUPERADMIN`.

**Scope.** The client never sends scope ids. The server computes a `Reach` (national flag, zone ids, route ids, own-records-only) from the role, `user_scope` and `route_assignment`, keyed by `(user_id, scope_version)`. Any change to role, status, scope or assignment raises `scope_version`.

**Database access.** Handlers use JDBI with bound parameters only. Logins are least privilege (`api_rw`, `worker_rw`, `jobs_rw`, `web_ro`, `bi_reader`, from `V0014`); the grants are data in `app.db_role_grant`, proved by `DbRolesTest`.

**Server settings (names only).** `ARON_ROLE`, `ARON_ENV`, `ARON_DB_URL`, `ARON_DB_USER`, `ARON_DB_PASSWORD`, `ARON_DB_READ_URL`, `ARON_DB_POOL_MAX`, `ARON_JWT_SIGNING_KEY`, `ARON_JWT_KID`, `ARON_JWT_NEXT_PUBLIC_KEY`, `ARON_MFA_KEY`, `ARON_FCM_SERVICE_ACCOUNT_JSON`, `ARON_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON`, `ARON_LAB_GRANT_KEY`, `ARON_WORKER_PAUSED`, `ARON_BUILD`, `ARON_FRONT_DOOR_ID`. Also in `Settings.kt`: `ARON_DB_READ_POOL_MAX`, `ARON_JWT_NEXT_KID` and `ARON_MFA_KEY_PREVIOUS` (key rotation), `ARON_HASH_CONCURRENCY`, `ARON_HASH_QUEUE_MAX`. Read elsewhere in `backend/`: `ARON_BLOB_ACCOUNT`, `ARON_BLOB_CONTAINER_MEDIA`, `ARON_BLOB_CONTAINER_EXPORTS` (blob storage; they matter for the final-account move), `ARON_ATTESTATION_ROOTS`, `ARON_RELEASE_CERT_SHA`, `ARON_PUBLIC_API_URL`, `ARON_MDM_ENABLED`, `ARON_WAITING_SWEEP`. Each secret also accepts a `_FILE` variant. This list may still not be complete; search `backend/*/src/main` for `ARON_` to be sure. See `backend/platform/.../Settings.kt`.

### 5.3 API contract

- `contract/openapi.yaml` (OpenAPI 3.1, version 1.55.0) is the single source of truth. JSON is snake_case. Money is integer milli-taka in `*_mtk` fields. Quantities are in base units. Errors follow RFC 9457 with a stable `code`.
- `info.description` holds one changelog line per version.
- `shared/contract` mirrors the enums and DTOs for phone and server.
- Generated, never hand-edited: `contract/slices/` (742 schemas and 314 operations, per `contract/slices/INDEX.md`), `web/src/contract/openapi.d.ts`, `docs/data-dictionary.md`, `docs/data-events.md`, `docs/dw-view-contract.md`. CI fails when any is stale.
- **Breaking-change gate** (`tools/ci/contract-breaking.sh`, oasdiff): a breaking change (a removed field, or a new value in a response enum an old app does not know) fails CI unless the same push raises `info.version` and adds or changes a `docs/requests/contract-*.md` file that names the change. CI also runs Redocly lint (`@redocly/cli@2.59.0`); warnings fail.

### 5.4 Database and migrations

- Only Flyway builds the schema. `db/migrations/` holds 240 files, highest `V0321__cfg_programme_ladder_limits.sql`. `validateOnMigrate` is on.
- `tools/ci/migrations-check.sh` compares git blob ids with the base commit: a shipped file may never change, and a new version must be higher than every shipped one. `squawk` lints the new files.
- The only exception list is `db/migrations/REPLACED-UNAPPLIED.txt` (append-only; versions that never ran on a persistent database).
- **Pre-flight.** `db/preflight/*.sql` run read-only in the migrate job before Flyway for data-dependent migrations. On dev some repair test data; elsewhere a failed check fails the deploy (`docs/30` section 4a).
- **Schemas.** `app` (about 204 relations): transactions, master data, config, audit, programmes, approvals. `dw` (about 89): derived tables and the stable `dw.v_*` views. `stg`: reserved, empty. `apsis_hist` and `apsis_map` (V0245): imported vendor history and the id crosswalk; no app role may read them.
- **There is no schema called `cfg` or `outbox`.** Config is the table family `app.cfg_key`, `cfg_value`, `cfg_version`, `cfg_change`, `cfg_ack`. The outbox is `app.domain_event` with `app.domain_event_type`; consumers read in `(tx_id, id)` order below `app.outbox_horizon()`.
- Large tables are range-partitioned by month; `app.ensure_partitions()` creates partitions ahead.
- **Business date.** `app.dhaka_date(timestamptz)` returns the Asia/Dhaka date. Transaction rows keep UTC `timestamptz` plus `business_date`. The Kotlin twin is `shared/rules/.../BusinessDate.kt`.
- **Units.** Rows store `qty_base` (sticks, pieces, dozens) and also `qty_entered`, `unit_entered`, `pack_factor`; a CHECK ties them together. The apps count in packets, boxes and dozens (`EntryUnits` in `shared/rules/.../Memo.kt`). The dashboard shows base units.
- **Money.** Integer milli-taka (1 Tk = 1,000 mtk). No floats; a CI gate scans for them. `Money.divHalfUp` and its SQL twin `app.div_half_up` round half away from zero.
- **dw view contract.** `dw.view_contract_version()` returns `1.15`. `DwViewContractTest` holds a hash per version; a column change without a new version fails. Minor rises for an addition, major for a removal or rename.
- **Data origin.** Enum `app.data_origin` (production, pilot, test, seed), stamped by triggers.
- **Tests** need a real PostgreSQL 16. Set `ARON_TEST_PG_URL` to a JDBC URL whose role has `CREATEDB`; each test class creates and drops its own database. No H2. There is no fallback in code: `backend/platform/src/test/.../TestPg.kt` throws at start when `ARON_TEST_PG_URL` is blank (the Testcontainers library is on the test classpath and the docs mention it, but `TestPg.kt` does not use it). CI supplies a `postgres:16` service container.
- **Seeds** (`db/seed`, task `:db:seed`, needs `ARON_SEED_DB_URL`; never in production): the Mirpur fixture (3 SR routes, 60 outlets, 42 SKUs) that about 250 assertions depend on, plus the Gulshan-Banani dev geography and test accounts (`sr1001`, `amo1001`, `tso1001`, `dmo1001`, `admin1001`, `superadmin1001`, `support1001`; the password comes from `ARON_SEED_PASSWORD`).

### 5.5 Sync and idempotency

Phone routes: `GET /v1/sync/bundle` (and `/bundle/page`), `GET /v1/sync/delta`, `GET /v1/sync/generation`, `GET /v1/sync/totals`, `POST /v1/sync/digest`, and the one upload channel `POST /v1/sync/batch`.

| Rule | Detail |
|---|---|
| Body | gzip only. Size limits come from `cfg.api.max_batch_body_kb`. The phone signs the batch with its device key (`DeviceProof.kt`). |
| Record identity | Every record has a client `client_uuid`. Table `ingest_registry` (primary key `client_uuid`) is the one uniqueness point. |
| Same uuid, same content | Hash is SHA-256 of the RFC 8785 canonical JSON. Ack `duplicate`. Not applied again. |
| Same uuid, different content | Ack `quarantined` (`payload_conflict`). Never overwritten. |
| Batch replay | `(device, batch_uuid)` is stored with the response for 48 hours. Same set returns the stored response with `replayed: true`. A different set gives `409 ERR_SYNC_BATCH_UUID_REUSED`. |
| Outcome | Exactly one ack per record: `accepted`, `duplicate`, `rejected` (kept in `sync_rejected` with a stable code and a retryable flag) or `quarantined`. Nothing is dropped. |
| Transactions | Records of one family share a transaction; each record has a savepoint. A child that arrives before its parent is parked. |
| Scope | Each record is re-checked against the user's reach on its business date (`scope_stale`). |
| Online commands | Sales submit, final submit, tasks, cover and data void carry a client UUID and replay the first result. |

On the phone, `core-sync` `SyncEngine` drains a Room outbox. `WorkManagerSyncScheduler` (`core-sync/.../SyncWork.kt`) keeps one unique job per user, needs a connected network, and waits 5 seconds after a save. Sales Submit is expedited. A 15-minute periodic job runs only when the battery is not low. There is no polling, no foreground service and no continuous GPS; `NoPollingLintTest` guards this. Push (FCM) only nudges a pull and works only if `GOOGLE_SERVICES_JSON` is set.

The sync fuzz and property suites are in `backend/app/src/test/kotlin/com/aktcl/aron/backend/app/`: `SyncFaultScheduleFuzzTest.kt`, `SyncConvergenceFuzzTest.kt`, `SupervisorSyncFaultFuzzTest.kt`, `TsoSyncFaultFuzzTest.kt`, `SupportTicketSyncFuzzTest.kt`. They run in the normal `:backend:app` test task (CI job `jvm-app`). `SyncFaultScheduleFuzzTest` runs at a default of 240 schedules in CI; the 10,000-schedule run was one local acceptance run on 2026-10-17 (`docs/status/qa-n024-acceptance.txt`), not a CI run. Size is set with `ARON_SYNC_FUZZ_SCHEDULES`, `ARON_SYNC_FUZZ_PHONES` and `ARON_SYNC_FUZZ_SEED`.

### 5.6 Money, offers, dues and programmes

**Memo maths** (`shared/rules/.../Memo.kt`, `MemoMath`):

```
gross = sum of line grosses
raw   = gross - offer - drp - qc
net   = round raw to the paisa, half up;  round_adj = net - raw
due   = net - paid        (credit memo when due > 0)
```

`MemoMath.verify` checks every equation. Table CHECKs in V0007 repeat them. The server re-checks in `backend/sync/.../MemoChecks.kt`; a failed equation quarantines the whole memo family as `arithmetic_mismatch`.

**Offers and promotions.** One function, `Promotions.apply` (`shared/rules/.../Promotions.kt`, `PromoTiers.kt`), runs on the phone and on the server. Types: percent, amount per unit, free quantity. It supports quantity tiers (V0215), cross-SKU free goods (V0222), Entire Memo offers (V0224) and combos (V0229). One offer per line, the largest value wins (D-PROMO-V1-01); one stackable pair is allowed. The server re-check (`PromoRecheck.kt`) accepts a claimed offer version only if it had gone live. Campaigns (V0305) group offers; the portal code is `AdminCampaigns.kt`. Several of these rules are the smallest correct version, marked CHANGEABLE, because the vendor's rule was not read.

**Dues** (`backend/sync/.../DuesLedger.kt`): `app.due_ledger` is append-only, one row per source record and kind (`memo_due`, `collection`, `memo_void`, `memo_superseded`). A replay never posts twice. Dues age FIFO. Adjustments are maker-checker proposals. Opening dues start at zero.

**Programmes.** Tables: `app.programme`, `programme_version`, `programme_enrolment`, `gift`, `gift_choice`, `gift_photo`, `redemption`, `loyalty_ledger`, `astha_target`.

- Astha eligibility (`AsthaEligibility.kt`): volume at least 100 percent and memo count at least 100 percent, judged on the quarter. Tiers: Gold, Diamond, Platinum, Titanium. The memo count includes only memos with a cigarette line (vendor rule).
- Loyalty: `LoyaltyLedgerJob.kt` posts redemptions, reversals and expiry corrections exactly once. Cash-back maths is `LoyaltyMath` (`shared/rules/.../Loyalty.kt`). Points start at zero. The earning formula is NOT built.
- Match Box Lifting Star: `StarProgress.kt`, `SrStar.kt`. Ladder limits are settings (V0321).
- Diamond League exists as a programme kind in the tables; its rule maths is not confirmed.
- Switch `cfg.kpi.value_net_of_discount` (V0290) is OFF by default.

**Targets.** Tables `app.route_monthly_target`, `route_brand_kpi_target`, `route_programme_target`, `outlet_campaign_target`, `supervisor_target`, `target_set`, `target_revision`, `target_change_log`. Targets are entered or uploaded, never computed (D-TARGET-PORTAL-08). Every changed cell is logged.

**KPI registry** (V0313, V0314; `backend/platform/.../kpi/KpiRegistry.kt`): a KPI is a versioned definition that picks a measure from a fixed catalogue. There is no free-form SQL. The seed reproduces the old hard-coded figures, so nothing changes until someone edits a definition.

### 5.7 Approval engine and configuration portals

Code: `backend/platform/.../approval/` (`ApprovalEngine`, `ApprovalModel`, `ApprovalPolicyRules`, `ApprovalApi`). Tables (V0250, V0251): `app.approval_policy_version`, `approval_request`, `approval_decision`.

- Each subject type has a versioned policy. The default is `direct`, so behaviour is unchanged until a Super Admin saves a policy.
- `maker_checker` allows 1 to 5 levels, value bands, a scope rule, distinct approvers, a fallback approver and an expiry.
- A request stores a payload snapshot and hash and the policy at submit time. One pending request per subject at most. A maker can never decide their own request (enforced in the service and by a trigger).
- The change is applied in the same transaction as the last approval.

Nine registered subject types (`backend/app/.../Wiring.kt`):

| Subject type | Meaning |
|---|---|
| `route_target_commit` | Route volume targets |
| `route_kpi_target_commit` | Route brand/KPI targets |
| `supervisor_target_commit` | AMO call targets |
| `sales_plan_change` | Sales plan replacement |
| `astha_target_upload` | Astha target upload (also has `?dry_run=true`) |
| `campaign_publish` | Publishing a campaign |
| `kpi_def_commit` | A KPI definition version |
| `programme_activation` | Programme status change |
| `gift_change` | Creating or changing a gift |

Routes: `/v1/admin/approval-policies`, `/v1/admin/approvals`, `/v1/admin/approvals/{request_id}/decide`, `/v1/admin/approvals/{request_id}/withdraw`. Known mismatch: the web's `SUBJECT_KEYS` names only five of the nine, so the other four may show a raw key in the approvals list. Check this early. `target_revision` is described as a subject in V0300 comments but is not registered; the in-flight lane is expected to settle that.

### 5.8 Android apps

- **Store.** Room, schema version 13 (`AronDatabase.kt`), one database per user, encrypted with SQLCipher; the key is wrapped by the Android Keystore. Schemas are in `android/core-database/schemas/`.
- **Navigation.** No Navigation Compose. Each app has a saved screen enum with an explicit parent map (`app-sr/.../SrApp.kt`, `feature-amo/.../AmoApp.kt`, TSO's `TsoNav`).
- **Rule.** A feature module never depends on another feature or on an app.
- **Screens.** SR day flow (login, route pick, attendance, stock, sale, memo, edit, dues, summary, Sales Submit, outlet menu, requests, tasks, settings, support); SR programme screens (`feature-programmes`, from the owner's SR manual); AMO (control and joint calls, outlet forms, team, live dashboard, manual override); TSO (44 screens from the TSO manual; `docs/status/tso-manual-conformance.md`).
- **Look.** Parity with the vendor screenshots: gradient top bars, tile Home, purple totals panel, pack pictures. Tokens and proof rules are in `docs/ui-reference/PARITY-SPEC.md`.
- **Strings.** `values/` (English) and `values-bn/` (Bangla) per module. `HardcodedStringScanTest` fails on literals. Six Noto Sans fonts are bundled. Digits follow the language.

**Geofence and anti-spoofing, in layers:**

1. `shared:rules` `GeoVerdicts` (`shared/rules/.../Geo.kt`) decides on the phone against downloaded outlet coordinates and the territory radius. The server re-checks on sync.
2. `core-geo` takes on-demand, balanced-power fixes. No continuous GPS.
3. `core-geo/spoof` `SpoofEvaluator` (`core-geo/.../spoof/SpoofSignals.kt`): hard codes (`mock_flag`, `mock_app_selected`, `test_provider`) refuse the action. Soft codes (fake-GPS app installed, no satellites, stale fix, clock mismatch, jump, speed, provider disagreement, root hint, emulator, hook framework) never block; they are uploaded and shown to supervisors.
4. Key attestation and Play Integrity decoding exist (`core-geo/integrity`); verdicts stay unevaluated until the Play Console link exists.
5. The server maps phone signals to risk codes (`PhoneSignalRules`, in `backend/masterdata/.../RiskSignals.kt`).

Honest limits: spoofing is made hard and visible, not impossible. A rooted phone that hides its tools defeats the on-phone checks. An invisible mock app is caught only by the mock flag.

**Developer-options block (rule 17).** The gate is in `core-system/integrity`. It reads Developer options, USB debugging and wireless debugging, rechecks on resume, and shows a Bangla/English block screen. It never touches the local data or the outbox. Debug builds are exempt; release builds are not. A **lab exemption** lets a named test phone run with debugging on: the server signs a grant (1 to 14 days) and the phone verifies it offline with the public key resource `aron_lab_grant_public_key`. **That resource is empty in the repository**, so no exemption works until a key pair is made per environment (`tools/make-lab-grant-key.sh`; private half is the server secret `ARON_LAB_GRANT_KEY`). Runbook: `docs/runbooks/lab-exemption.md`. The old device-owner code is kept only to release device-owner mode on upgrade (`android/dpc`, `DeviceOwnerRelease`).

**Printing (MP-58N, 58 mm Bluetooth).** `core-printing`: SPP transport with three connect methods, ESC/POS, a Bangla shaping engine that prints as a bitmap, templates, a print ledger with reprint marking, and a diagnostics screen. The big bug (D-PRINT-07) was a regular expression that the JVM accepts and Android's engine rejects; `AndroidRegexBracesTest` now scans every regex. The only printer proof is the owner's word that printing worked on signed build 1546 (2026-10-24). Later print changes are unit-tested only.

**Budgets and gates.** APK size gate: 30 MB per ABI, 70 MB installed, warn at +5 percent and fail at +15 percent against `tools/ci/apk-size-baseline.json`. The last note (2026-11-18) put SR and AMO near 5.5 to 5.8 MB, in the warn range. The cold-start benchmark (`android/benchmark`) runs only on a device and was never run on the target phone.

**Signing.** On INT pushes CI signs release APKs with `apksigner` using secrets `ANDROID_SIGNING_KEYSTORE_BASE64`, `ANDROID_SIGNING_KEYSTORE_PASSWORD`, `ANDROID_SIGNING_KEY_ALIAS`, `ANDROID_SIGNING_KEY_PASSWORD`. Other app secrets: `MAPS_ANDROID_KEY`, `GOOGLE_SERVICES_JSON`.

### 5.9 Web

- One Next.js app. Route groups: `web/src/app/(dashboards)/` (dashboards and reports for all web roles) and `web/src/app/admin/` (the portal). About 113 pages and 44 route handlers.
- **BFF pattern.** The browser never calls the API. It calls Next handlers under `/api/bff/*`, which call the Ktor API server-side. Tokens stay in HttpOnly, SameSite=Strict cookies (`aron_rt`, `aron_sess`, `aron_mfa`). `web/src/proxy.ts` is the route gate; it also sets the CSP with a nonce.
- Login is a password step; ADMIN, SUPERADMIN and SUPPORT then need TOTP. Idle limit 30 minutes.
- **Seven portal levels** (`docs/34`): Super Admin (`SUPERADMIN`), Admins (`ADMIN` plus module grants), National User (`NATIONAL`, read), Brand User (`BRAND`, own brands), Wing Manager (`WM`), DMO (`DMO`), TSO (`TSO`). SR and AMO get `no_web_access`.
- Real enforcement is on the backend (`AdminModules.kt`). The web only hides what would be refused; `web/src/lib/admin/modules.ts` mirrors the backend's route-to-module table. There are 19 grantable modules.
- The menu matrix (`cfg.web.menu_by_role`) can be changed in the portal without a deploy.
- **Portal groups:** master data (generator-driven: one short file per entity, see `web/README.md`), targets, campaigns and discounts, KPI registry, programmes and loyalty, approvals and policies, devices and lab exemption, users and access, config (`/admin/config/*`), outlet operations, print templates, tickets, audit. Every write asks for a reason.
- **Dashboards:** home tiles, national dashboard (sale position, route map), daily tracking, sync health, exceptions, flagged memos, calls, targets, KPI, promotions, leave, routes, products, final submit, TSO entry pages.
- **i18n.** `web/src/lib/i18n/messages-en.ts` and `messages-bn.ts` plus topic files. A custom ESLint rule blocks hard-coded text; a test checks that both languages have the same keys.
- **Tests.** About 186 Vitest files and 73 Playwright specs. All e2e runs use the mock API built from the contract (`web/mock/`), never the real backend.
- **Run locally:** `cd web && npm ci`, `npm run mock`, then `ARON_API_BASE_URL=http://127.0.0.1:4010 ARON_COOKIE_INSECURE=1 npm run dev`. Gates: `bash web/scripts/ci.sh all`.
- Open point: the portal still has `/admin/mdm` and `/admin/config/app-block` pages although rule 17 retired built-in MDM. Whether they stay as server-side records or are leftovers was not confirmed.

### 5.10 Reports

- One engine. Web side: `web/src/lib/reports/catalog.ts` is data (67 catalog entries covering 66 distinct report keys, since `geo-fencing-progression` appears twice; each has slug, key, filters, roles, export flags) rendered by `/reports/[slug]`. Server side: handlers in `backend/analytics/.../Report*.kt`, registered in `ReportHandlers.all`. The engine does scope, validation, row limits (`cfg.ops.report_sync_max_rows`, `cfg.ops.report_export_max_rows`) and PII gating. Excel and PDF go through export jobs.
- Specs: `docs/reports/00` to `13` are sanitised versions of the owner's report documents; `docs/reports/README.md` has the status table. Partly built: 02 (channel split missing) and 03 (By Day layout missing).
- The contract's `ReportKey` enum has 80 keys; the train 156 row records 72 server handlers. A comparison made for this handover found 14 keys with no web catalog entry, and 8 of those appear to have no backend handler either: `attendance`, `sync-health`, `dues-ageing`, `stock-summary`, `target-allocation`, `campaign-gift-redemption`, `diamond-league`, `superstar-campaign`. This was a text comparison, not a run; treat it as a lead to check.
- No report was checked against vendor output on real data.

### 5.11 Infrastructure and CI

**Workflows** (`.github/workflows/`, all actions pinned by commit sha):

| File | Trigger | Job |
|---|---|---|
| `ci.yml` | push to `main`, `lane/**`, `claude/**`; pull requests | Build, test, gates |
| `deploy.yml` | after a green `ci` push on INT; manual | Deploy to Azure |
| `promote-prod.yml` | manual | Dormant until `ARON_FINAL_ACCOUNT=true` |
| `release-app.yml` | tag `app-v*` | Dormant until final-account settings and signing secrets exist |
| `codeql.yml` | pull request to `main`; nightly | Code scanning |
| `whatif.yml` | manual | Read-only Azure what-if |
| `ops-diagnose.yml` | manual | Read-only diagnostics |
| `cost-report.yml` | daily | Month-to-date cost of the dev group |
| `acr-purge.yml` | weekly | Registry clean-up |
| `drill.yml` | manual, needs an approval phrase | Failover or restore drill on dev. Agents never type the phrase. |
| `reset.yml` | manual, needs an approval phrase | Reset resources to the profile |
| `web-snapshots.yml` | manual | Playwright screenshot goldens |

**`ci.yml` jobs:** `changes` (path filter), `gates` (gitleaks, OSV, Semgrep, migration checks, oasdiff, slice check, Redocly, money-float scan, wall-clock scan), `jvm`, `jvm-app`, `jvm-analytics` (two shards, a and b; slowest) with `jvm-analytics-check`, `android`, `android-release` (R8, size gate, signing), `web`, `web-e2e` (five shards) with `web-check`, `images` (boot against PostgreSQL, Trivy, SBOM), `infra`, `powershell51` (parses the PowerShell scripts). `jvm-analytics-check` and `web-check` are single roll-up checks for the sharded jobs. INT and `main` runs are never cancelled.

**Deploy** (`infra/deploy.sh final` since 2026-12-04; `dev` and `dev-lite` are refused): lock and ordering guard; `main.bicep` (skipped if unchanged); seed Key Vault; build and push `aron-backend:<sha>` and `aron-web:<sha>`, deploy by digest; record the restore point; run the migrate job and wait; a failed migration leaves the old apps serving; create per-app database logins; start api, worker and web; health gate.

**Azure layout.** One resource group per environment (`rg-aron-dev` now). Names follow `<type>-aron-<env>` (for example `ca-aron-dev-api`). Parameter files: `infra/params/` (`dev`, `dev-lite`, `final`, `stage`, `stage-lite`, `prod`, each with an `.apps` twin). Templates are shared; only parameter files differ. `infra/validate.sh` checks everything that can be checked without Azure.

**GitHub environments:** `azure-dev`, `azure-final`, `azure-stage` (dormant), `azure-prod` (dormant), `app-release`. A job that names an environment reads that environment's values first; that is how the test and final accounts can coexist.

**Names of secrets and variables.** Azure: `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID`. Optional: `FCM_SERVICE_ACCOUNT_JSON`, `PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON`, `MAPS_WEB_KEY`. Variables: `AZURE_RESOURCE_GROUP`, `AZURE_LOCATION`, `ARON_ALERT_EMAILS`, `ARON_BUDGET_AMOUNT`, `ARON_NAME_SUFFIX`, `ARON_DEPLOY_FREEZE_DHAKA`, `ARON_FINAL_ACCOUNT`, `ARON_FINAL_REQUIRE_REVIEWER`, `ARON_PROD_API_BASE_URL` (CI APKs and release APKs both read it; `ARON_DEV_API_BASE_URL` is no longer read since 2026-12-04).

**Final profile** (`infra/params/final.bicepparam`, D-FINAL-INFRA-16): group `rg-aron-final`, Southeast Asia, VNet-injected Container Apps, private PostgreSQL (general purpose D8ds_v5, 1,024 GiB SSD v2, zone-redundant HA, geo-redundant backup, read replica, 35-day point-in-time restore; fleet size since D-OWNER-FINAL-PROD-SIZE-01, 2026-12-05), api 3 to 30 replicas, worker 3, web 2 to 6, Front Door Standard without WAF, Basic registry, LRS storage. Budget alert USD 7,000 a month; it alerts, it does not stop spend. Design pack: `docs/33-final-azure-architecture`, `docs/35-final-azure-design-pack`.

**Local build commands:**

| Step | Command |
|---|---|
| JVM build and tests | `./gradlew :shared:contract:build :shared:rules:build :db:build :backend:app:build` |
| Run the API | `ARON_ROLE=api ./gradlew :backend:app:run` |
| Debug APKs | `./gradlew :android:app-sr:assembleDebug :android:app-amo:assembleDebug :android:app-tso:assembleDebug` (run `tools/android-sdk.sh` first on a fresh Linux box) |
| Android unit tests | `./gradlew testDebugUnitTest` |
| Contract lint | `npx --yes @redocly/cli@2.59.0 lint contract/openapi.yaml --config contract/redocly.yaml` |
| Infra checks | `bash infra/validate.sh` |

**Agent tooling in the repository.** `.claude/settings.json` has one SessionStart hook that installs gstack in web sessions. `.claude/skills/` holds vendored Android and Azure skills (`SOURCES.md` lists the pins). `.mcp.json` defines the `azure` and `microsoftdocs` servers.

---

## 6. Progress

### 6.1 Train history

Full detail is in `docs/status/train.md`. The local git history of a fresh clone may be shallow; the train log is the record.

| Trains | Dates | What landed |
|---|---|---|
| Before trains | 10-07 to 10-18 | Foundation: backend core, database, infra and first deploy to dev, Android core, SR, AMO, TSO, print, geo, web config, admin, dashboard, reports. Lanes were promoted one at a time by "integrator" sessions. |
| 1 to about 36 | 10-18 to 10-24 | Hardening, look parity, authorisation, printer fixes, `docs/34` work. Branch `lane/lead-hardening-int` is HELD until the owner says "promote hardening". |
| about 37 to 78 | 10-25 to 11-05 | TSO manual build, Android parity, a Flyway idle-timeout fix for deploys, the MDM lane (later superseded). |
| about 79 to 108 | 11-05 to 11-12 | AMO and SR manual builds, programme screens. |
| 109 to 112 | 11-12 to 11-13 | SR manual server side, loyalty push. |
| 113 to 127 | 11-17 to 11-18 | After the stall: stock gate, master data, check-out, Developer-options gate, layered anti-spoofing. |
| 128 to 142 | 11-18 to 11-30 | Android gates, loyalty points adjustment, Astha quarter keys. |
| 143 to 154 | 12-01 to 12-03 | Promotion report and approval, slab offers, AMO/TSO parity rounds. |
| 155 | 12-03 | Vendor reports; Apsis dump loader (never run on real data). Contract 1.44.0. |
| 156 | 12-03 | Approval engine, SR day flow, AMO app, server KPI dashboard, portal pages, money/offers/programmes parity. Contract 1.51.0. APK `aron-release-signed-dev-2771` (from the lead's session, not written in the repository; confirm on the Actions run). |
| 157 | 12-04 | Configuration portals stage 2: target entry through approval, campaign portal, KPI registry, programme rules. Contract 1.55.0, V0321. Deploy was still running when this was written. |

### 6.2 Scope status

| Item | Status | Where to look |
|---|---|---|
| Ktor backend, PostgreSQL, Azure dev | built; test account only | `backend/`, `db/`, `infra/` |
| Idempotent sync | built; tested in CI at 240 fuzz schedules, 10,000 once locally | `backend/sync`, `android/core-sync` |
| Server-side scope, seven portal levels | built | `docs/status/backend-authz.md` |
| Dhaka business date | built | `db/migrations`, `BusinessDate.kt` |
| SR app day flow | built but unverified | `android/app-sr`, `docs/status/android-gates.md` |
| SR programme screens | built but unverified | `docs/status/sr-programmes-device-walk.md` (script, not walked) |
| AMO app | built; one partial phone walk (build 1860) | `docs/status/device-walk-amo-1860-findings.md` |
| TSO app | built but unverified | `docs/status/tso-manual-conformance.md` |
| Offline full day on a phone | built but unverified | `docs/status/device-checks.md` |
| Geofence and anti-spoofing | built; mechanism seen on one phone once | `docs/status/qa-n039-antispoofing.md` |
| Developer-options block | built but unverified | `docs/status/android-integrity.md` |
| Lab exemption | built; cannot work until a key pair exists | `docs/runbooks/lab-exemption.md` |
| Printing on MP-58N | built; one owner confirmation on an old build | `docs/status/android-print.md` |
| Units (packets, dozens, box of 25) | built but unverified; bidi unit not confirmed | `docs/status/android-units.md` |
| Look parity | built; checked by screenshot review, not on a phone | `docs/ui-reference/` |
| Web dashboards, national dashboard | built but unverified against real data | `web/src/app/(dashboards)` |
| Admin portal | built | `web/src/app/admin` |
| Approval engine | built | `backend/platform/.../approval/` |
| Target portal | partly; stage 2 in flight | section 7.5 |
| Campaign and promotion portal | built; caps and budgets stored but not enforced | `/admin/campaigns` |
| KPI registry | built; no payout | `/admin/kpi-registry` |
| Promotions on the memo | built with CHANGEABLE defaults | `Promotions.kt` |
| Reports | partly; about 67 on screen, some keys without a handler | `docs/reports/README.md` |
| Programme formulas with unknown vendor rule | not built | section 7.1 |
| Master-data loader | built; synthetic data only | `docs/reference/master-data-loader.md` |
| Apsis history loader | built for sales history only (8 of 26 tables); synthetic data only | `docs/runbooks/apsis-load.md` |
| Cutover tooling | partly | `docs/runbooks/cutover.md` |
| Final Azure account | not done | `docs/setup/move-to-final-account.md` |
| Staging and production environments | do not exist (dormant files only) | `infra/params/` |
| Battery (8-hour run), cold start on target phone | not measured | `android/benchmark` |
| Load test at 8,500 users | never run | `tools/loadgen` |
| Built-in MDM, device owner | removed by owner rule 17 | D-OWNER-MDM-02 |

---

## 7. Where it could not be made, and why

### 7.1 Not built because the vendor rule is not known

The owner's rule is: invent nothing. These wait for the rule from the owner or from the vendor's documents. **The owner asked to be reminded of this list once the final Azure move is done.**

| Item | State today |
|---|---|
| Magic Box, Multi Buy, Qps, Pack Redemption: thresholds and caps | Not built. Campaign caps and budgets are stored and shown with a "Not active" badge; nothing enforces them. |
| KPI payout formula | Not built. The registry computes figures, not pay. |
| Loyalty point earning formula | Not built. Redemption, reversal and expiry are built. |
| Wing and division target split formula | Not built. Splits are entered or uploaded. |
| Non-product gifts, match free pieces, plausibility band for targets | Not built. |
| Net-of-discount value figures | Built behind `cfg.kpi.value_net_of_discount`, OFF by default. Net columns in `dw` views are not built. |

References: `docs/reference/apsis-calculation-logic-2026-12.md`, D-MONEY-07, D-PROMO-PORTAL-07, D-KPI-REG-01, D-PROGRAMME-RULES-04, D-TARGET-PORTAL-08.

### 7.2 Things only the owner can do

- Sign in to the final Azure account (MFA) and run `tools/final-move.ps1`. The final environment is a separate step in a separate subscription: the script refuses a subscription that holds `rg-aron-dev`. The owner signs in with `az login` and `gh auth login` on the laptop, runs the one script, and types the final subscription id and a monitored alert address at its prompts. Neither value is ever written to the repository or a session.
- Create the release signing key for the final account and set the four `ANDROID_SIGNING_*` secrets; set Maps, Firebase and Play Integrity secrets.
- Generate the lab-exemption key pair per environment.
- Set the budget alert. Background (lead's notes, 2026-12-03): the owner moved the BILLING of the old test subscription to the new account. That was a billing transfer only: resources and directory are unchanged, `dev` still runs there, and no directory change was made because it would break the deploy identity. It is NOT the Aron move. A budget alert has to be set per subscription, so the transferred subscription needs the cost policy turned on, and the final one gets its alert from the move script.
- Approve the release flow (pull requests from INT to `main`).
- Hold the phones and the printer for device walks.
- Run anything that touches raw master data, credential workbooks or the Apsis dump, on the owner's laptop.
- Answer the open questions in section 8.

`docs/status/owner-actions.md` is stale: its only sections are dated 2026-10-15 and 2026-10-22, and it predates rule 17, the final account, the master data, the Apsis dump and the configuration portals. The list in this section, section 8, and section 3 of `docs/status/infra-final.md` (owner steps for the final account) are the current ones. Rewriting `owner-actions.md` from them is a housekeeping task.

### 7.3 Never verified anywhere

- The final-account move: bootstrap, what-if, first deploy, private networking, budget. The script has never been run (and was never run through a real PowerShell session by the lead, although CI parses PowerShell files).
- Real master data load. Apsis loader on real data. Any figure compared with vendor output.
- A full walk of any app on a real phone. Printer test after the late print changes. Browser walk of the portal against the real backend.
- Flyway output on dev for the late trains.
- Battery over a selling day; cold start on the target phone; Bangla rendering on devices; outdoor legibility; TalkBack.
- Load at 8,500 users; report speed on large tables; failover and restore drills at fleet size.
- Push notifications, the in-app updater and the inline map on a phone.

### 7.4 Known gaps by area

**Backend and data**
- Possibly 8 report keys in the contract without a handler (section 5.10).
- Fix-now items from the lead's vendor-logic reconcile of 2026-12-03 (37 listed there); some were fixed in trains 156 and 157. Re-read that file on `lane/lead-docs-1022` and tick each against INT.
- KPI registry: no channel filter, no non-month periods; phone screens do not yet read the registry's definitions (D-KPI-REG-05, D-KPI-REG-08).
- `tools/ops/memo-kind-lines-count.sql` (a check for old dev rows that break a memo rule) was never run.
- The national KPI read should move to SQL-side aggregation or a cache before fleet sizing (`docs/28`).

**Android**
- Lab exemption key pair and its `secretRef` in `infra/apps.bicep`.
- The empty device-admin receiver and `dpc` module should be deleted after all pilot phones upgrade.
- APK size is in the warn range; the baseline was not refreshed.
- A device test of the print template under Android's real text engine is still open.
- Real pack pictures exist only on the owner's laptop (`docs/runbooks/load-packshots.md`); CI builds use dev crops.
- Open owner rows: whole catalogue or sales plan only on the sale list; three zero-price SKUs; bidi packet counts.

**Web**
- Approval labels for four of nine subject types.
- 14 report keys without a catalog entry.
- Leftover MDM pages (confirm with D-OWNER-MDM-02 and D-AINT-01).
- No Playwright journey for the approvals pages against a real backend.

**Infra and cutover**
- Not built (`docs/runbooks/cutover.md`): TSO parallel mode, `dw.v_parallel_compare`, Apsis delta import, rollout switches (`cfg.flag.new_app_login_enabled`, `cfg.release.wave_pct`, `cfg.ops.kill_switch`), bulk account creation for AMO, TSO, DMO, WM and National users, the credential workbooks, final reconciliation and decommission tooling.
- `docs/status/infra-final.md` section 4 lists more: restore/loader job, private endpoints for Key Vault, registry and storage, drill and reset for stage and prod.
- The `dev` profile still carries zone-redundant resources kept under an owner exception with review date 2026-10-10. Whether it was closed or reset to `dev-lite` was not confirmed.

**Documents that are stale**
- `CLAUDE.md` stack block; `README.md` body (written 2026-10-04); `DECISIONS.md` rows D-01 (Flutter) and D-02 (Node), never formally amended.
- After rule 17: `docs/runbooks/honor-device-owner.md`, `docs/runbooks/mdm-work-hours-allowlist.md`, `docs/setup/device-owner-test-phone.md`.
- `docs/32` for the look (legibility, Sunlight mode and accessibility parts still apply).

### 7.5 In-flight work: `lane/target-portal-2`

- Reserved: contract 1.56.0, migrations V0329 to V0336.
- Scope: wing, division and territory target revisions; CSV/XLSX upload with a row preview; copy from the previous period; an Astha target page; web target pages.
- It continues `lane/target-portal` (on INT since train 157: target entry through approval, V0297 to V0301), whose known gaps were exactly these.
- **At the time of writing the branch was not on `origin`.** It may exist only in the lead's local worktrees. If it never appears, start it again from INT with the same reserved numbers and the brief above; the audit that motivates it is `config-portals-audit-2026-12-03.md` on `lane/lead-docs-1022`.
- When it is clean, it becomes train 158.

---

## 8. Open questions for the owner

Ask only after checking `CLAUDE.md` and `DECISIONS.md`; group the questions and offer a default for each.

| Topic | Question | Built default |
|---|---|---|
| Vendor rules | The rules in section 7.1 (thresholds, caps, payout, point earning, target split). | Not built. |
| Astha gifts (D-MONEY-12) | Block or only warn a gift choice below 100 percent? May the just-ended quarter stay choosable? | Warn only. |
| Approvals (D-APPROVAL-CORE-06) | Which subjects go maker-checker first? May an ADMIN approve? Expiry and notification? | Everything `direct`. |
| Combos and caps (D-PROMO-COMBO-02) | Is "per set" right? May two combos apply? How are caps counted (day, week, month, once per outlet)? | Smallest correct version; caps not enforced. |
| Reports (D-REPORTS-SALES-05) | Brand User access to sales reports; channel split; By Day layout; export cap. | Cap 200,000 rows. |
| Web Entry (D-WEBENTRY-READ-01) | Price type, cash or credit, how web entries count in memo and call figures. | Inferred from structure only. |
| AMO | Daily Manual Override cap (MQ-14). What counts as a "sales call". | Cap stays 10. |
| Day close (D-VENDOR-KPI-FOLLOW-05) | Does the midnight auto Final Submit also close weekend and unplanned days? | Auto submit ON. |
| Targets (D-TKPI-03, D-TKPI-05) | Day-count convention; brand target as the sum of route targets. | BEFORE_TODAY; sum. |
| Units | Bidi packet sizes. | Quantities show a dash. |
| SR manual | OTP once per device or once per version. | See D-SR-MAN-S1-08. |
| Cutover | Parallel-run mode for the pilot; usernames and prefixes per role; may the pilot start before the history load? | `cfg.flag.parallel_run_mode` off. |
| Release flow | Approve the pull-request flow and the first promotion to `main`. | No pull request opened. |
| MDM pages | Keep or remove the portal's MDM and app-block pages? | Still present. |
| Dev account | Reset `dev` to `dev-lite`, and when to retire the test account. | Untouched. |
| Old plan questions | About 100 plan-time MUST-CONFIRM items in sections O and Q of `DECISIONS.md` have no recorded answer. | Defaults in the rows. |

---

## 9. Next steps, in order

| # | Step | Start here | Who |
|---|---|---|---|
| 1 | Confirm train 157 on dev: health shows `bfe25179a`; read the migrate job's Flyway output in the deploy workflow's log; note the signed APK artifact number in `train.md`. | Section 4.4 (commands), `infra/scripts/smoke.sh` | Successor |
| 2 | Finish `lane/target-portal-2`; Opus review until clean; build and ship train 158. | Sections 4.2 to 4.4, 7.5 | Successor |
| 3 | Housekeeping: copy the five owner entries that are not on INT from `DECISIONS.md` on `lane/lead-docs-1022` (section 3.3); rewrite `docs/status/owner-actions.md`; add the four missing approval labels on the web; check the 8 report keys without handlers. | `web/src/lib/admin` (search `SUBJECT_KEYS`), `backend/analytics/.../ReportHandlersA.kt` | Successor |
| 4 | Move to the final Azure account. Read the runbook, then the owner runs the script in the final subscription (not the old test one, see section 7.2). After the move, later trains reach `final` only by a manual dispatch (section 4.4 step 6). Then set the per-environment secrets, the signing key and the lab key pair. | `docs/setup/move-to-final-account.md`, `tools/final-move.ps1`, `docs/status/infra-final.md` | Owner, with successor guiding |
| 5 | Remind the owner of the section 7.1 list and collect the rules. Build each rule as a lane once known. | `docs/reference/apsis-calculation-logic-2026-12.md` | Successor asks, owner answers |
| 6 | Load real master data in the final account. | `docs/reference/master-data-loader.md`, `docs/reference/master-data-mapping.md` | Owner's laptop session |
| 7 | Load real pack pictures. | `docs/runbooks/load-packshots.md` | Owner's laptop session |
| 8 | Device walks: SR day and programmes, AMO, TSO, the Developer-options gate, lab exemption, spoofing with real fake-GPS apps. Record results as dated files in `docs/status/`. | `docs/status/device-checks.md`, `docs/status/sr-programmes-device-walk.md`, `docs/status/qa-device-lab-honor.md`, `docs/setup/phones-adb.md` | Owner holds phones |
| 9 | MP-58N printer test on the newest signed build: stock slip, memo, summary, Bangla text, reprint. | `docs/status/android-print.md`, in-app Settings, Printer diagnostics | Owner |
| 10 | Browser walk of the portal and dashboards against the real backend, level by level (seven levels). | `docs/34-owner-directive-2026-10-22.md`, `docs/ui-reference/web/` | Successor with a browser tool, or owner |
| 11 | Parity check: the same day's figures from the vendor reports and ours, on real data, without the raw data leaving the owner's laptop. | `docs/reports/`, `docs/runbooks/cutover.md` | Owner's laptop session |
| 12 | When the owner says so: load the Apsis sales history in the final account (D-OWNER-APSIS-DUMP-01). The loader covers sales history only (8 of the 26 tables) and has never run on real data. `CLAUDE.md` rule 3 still says migration is out of scope and was not amended; confirm with the owner before running. | `docs/runbooks/apsis-load.md` | Owner's operator |
| 13 | Pilot/UAT with 5 to 10 users: accounts, first passwords, enrolment, parallel-run choice. | `docs/runbooks/cutover.md`, `backend/app/.../FirstPasswordBatchCli.kt` | Owner and successor |
| 14 | Release flow: once approved, open the first gate pull request from INT to `main` and tag. | `docs/30-environments-git-release.md`, `tools/github-governance.ps1` | Owner approves |
| 15 | Later, only on the owner's written yes: staging and production sizing for 8,500 users, load test, failover and restore drills, fleet cutover in waves. | `docs/28-environment-profiles.md`, `infra/params/stage*.bicepparam`, `infra/params/prod*.bicepparam`, `tools/loadgen`, `docs/18-scale-reliability-azure.md` | Owner and successor |

Keep the daily habit: one evening report to the owner (what landed, what is red, what is waiting on them), and say early when a date will slip.

---

## 10. Glossary

| Term | Meaning |
|---|---|
| Aron | The field-sales platform being rebuilt. |
| AKTCL | The company that owns Aron. |
| Apsis | The vendor that runs the current Aron. "Vendor rule" means how their system behaves. |
| The owner | The sponsor; the one human on the project. |
| SR | Sales Representative. Sells door to door with the SR app. |
| AMO | First-line supervisor of SRs. Uses the AMO app. No portal login. |
| TSO | Territory Sales Officer. Uses the TSO app and has a portal login. |
| DMO | Division-level manager. Portal only. |
| WM | Wing Manager. Portal only. |
| National User, Brand User | Read-only portal levels: whole country, or own brands. |
| Wing, division, territory, house, zone, cluster, route | The geography tree, largest to smallest. |
| Outlet | A retail shop on a route. |
| Memo | The sale receipt for one outlet visit; printed on the Bluetooth printer. |
| STD | Volume sold, in the SKU's unit (`docs/10`). Shown beside memo counts in targets and reports. |
| QC | Quality-claim return of damaged goods, credited on a memo. |
| DRP | Collection of empty packs or slides from an outlet, which earns a discount line on the memo. |
| Dues | Credit owed by an outlet; collected later. |
| Sales Submit / Final Submit | The SR's end-of-day submit / the TSO's daily approval of the territory. |
| Astha | The outlet loyalty programme with quarterly targets and tiers (Gold, Diamond, Platinum, Titanium). |
| Match Box Lifting Star, Superstar, Diamond League | Other programme kinds. |
| Packshot | A picture of the product pack shown in Stock and Sale. |
| mtk | Milli-taka. 1 taka = 1,000 mtk. All money is integer mtk. |
| Base unit | Stick, piece or dozen; what the database stores. Field units are packets, boxes and dozens. |
| Business date | The Asia/Dhaka calendar date of a transaction. |
| INT | The integration branch `claude/wonderful-thompson-k6ejnf`. |
| Lane | One unit of work on a branch `lane/<name>` with reserved contract version and migration range. |
| Train | A branch `lane/lead-trainN` that merges finished lanes and becomes the new INT head. |
| Lead | The orchestrating Claude session. |
| T1, T2 | Risk tiers of backlog rows. T1 gets an Opus checker, T2 a Sonnet checker. |
| Contract | `contract/openapi.yaml`, the API definition. |
| Slices | Generated per-area cuts of the contract in `contract/slices/`. |
| Re-pin | Update a test's exact expected count to the observed real number after a merge. |
| BFF | Backend-for-frontend: the Next.js handlers under `/api/bff/*`. |
| Reach | The server-computed set of zones and routes a user may see. |
| Outbox | On the phone, the queue of unsent records. On the server, `app.domain_event`. |
| Quarantine | A synced record kept aside for a human because it conflicts or fails a check. Never dropped. |
| Maker-checker | One person proposes, a different person approves. |
| Lab exemption | A signed, time-limited grant that lets one test phone run with Developer options on. |
| dev, final, stage, prod | Environments. Only `dev` exists. `final` is the planned pilot environment in the final account. |
| dev-lite | The cheapest parameter profile for the test account. |
| Pilot size | 5 to 10 users. |
| MP-58N | The 58 mm Bluetooth thermal printer used in the field. |
| UAT | User acceptance test with the pilot users. |
