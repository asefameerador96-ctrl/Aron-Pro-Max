# 30 — Environments, Git governance and release (binding, 2026-10-07)

This page applies the full design of `docs/20` s5 (written for the long plan) to the 7-day build and to the **test account / final account** split of `docs/28`. Where `docs/20` s5 and this page differ, this page wins for the build; `docs/20` s5 is the target for the final account.

> **Update 2026-12-04 (owner, D-OWNER-FINAL-ONLY-01).** The test account is retired and the final account is the only cloud target.
> Sections 1a and 2a below are the current rules and win over every older line on this page that mentions `dev`, `rg-aron-dev`,
> `azure-dev` or an automatic deploy. The older text is kept as history.

## 1. Environments: what exists, what comes

| Environment | Purpose | Where | Data | Status today (2026-10-07) |
|---|---|---|---|---|
| **local** | engineer and lane loop | the lane's container or the owner's laptop; PostgreSQL 16 | synthetic seed (`db/seed`) | live |
| **CI (ephemeral)** | every push: build, unit, integration, contract, images booted against PostgreSQL | GitHub Actions | Testcontainers or service containers, discarded | live |
| **dev** | shared integration and device testing | Azure test account, `rg-aron-dev` (Front Door address in `docs/status/infra.md`) | synthetic seed only, never real data | live; deployed automatically from the integration branch when CI is green |
| **device lab** (this is our "QA" for the apps) | real behaviour: the owner's Galaxy A06, A07, Honor X5c Plus, the MP-58N; battery, print, GPS, device-owner, spoofing apps | the owner's desk | synthetic plus test accounts | live as a protocol: `docs/status/device-checks.md` |
| **staging** | production-shaped rehearsal: full-size synthetic fleet, load, failover and restore drills, release-candidate soak, move rehearsal | final Azure account | synthetic fleet (`N-054`) | **not created** (docs/28: no fleet-sized resources in the test account). The infra lane adds `infra/params/stage.bicepparam` (a parameter file only) |
| **prod / live** | the real system for 8,500 users. "Live" and "prod" are the same environment: prod serving the real fleet | final Azure account | real | **not created**. Parameter file exists: `infra/params/prod.bicepparam` |

"QA" is therefore not a separate Azure environment in the test account. QA means: the automated suites in CI, plus the device-lab protocol on real phones, plus the independent checker on every row. A separate QA Azure environment would double the cost for no extra signal at 5 to 10 users; it appears as staging in the final account.

**Rings for the apps** (staged rollout inside prod): ring 0 the owner's three test phones; ring 1 a pilot group of 20 to 50 SRs; ring 2 the fleet by `rollout_wave` and `wave_pct` (`docs/20` s5.8). The admin portal's release management and `cfg.release.*` keys already carry this (F-SYS-054, F-ADM-027).

**Rules.** No real data outside prod. Secrets only in GitHub secrets and Key Vault. Every environment is created from the same Bicep templates; only the parameter file differs. A change reaches prod only through dev (CI green) then staging (soak) then a manual promote with a recorded approver.

### 1a. The owner's five layers, mapped to this design (2026-12-04)

The owner's words: "you might be creating different environment and layers like local, dev, qa, pre-prod and prod through github;
please make sure we do the version controlling as well."

| Owner's word | What it is here | Where it runs | Status 2026-12-04 |
|---|---|---|---|
| local | the lane's or engineer's loop: Gradle, PostgreSQL 16, the web mock, synthetic seed | a lane container or a laptop | live |
| dev | **CI ephemeral plus local. There is no cloud dev any more**: every push builds and tests against throwaway databases and containers that are discarded | GitHub Actions (`ci.yml`) | live; `rg-aron-dev` is retired (`docs/runbooks/retire-dev-account.md`) |
| qa | the automated suites in CI (unit, integration, contract, e2e, image smoke, infra checks) plus the device lab on the owner's real phones and printer, plus the independent checker on every row | GitHub Actions and the owner's desk | live |
| pre-prod | the `stage` profile in the **final subscription** (`infra/params/stage*.bicepparam`, GitHub environment `azure-stage`, deployed from `main`, owner approves) | final Azure account | **not built, and not to be built now.** Azure allows one Container Apps environment per region in this subscription, and `final` uses the one in Southeast Asia. Stage therefore needs `AZURE_LOCATION` set to another region in `azure-stage`, or a quota ticket for a second environment in the same region. It is built when the owner asks for fleet sizing |
| prod | **the `final` profile today**: `rg-aron-final`, GitHub environment `azure-final`, deployed by manual dispatch from the integration branch. The separate fleet-size `prod` profile (`azure-prod`, `promote-prod.yml`) stays dormant: the `final` profile itself is fleet-sized since D-OWNER-FINAL-PROD-SIZE-01 | final Azure account | live (fleet size) |

One rule follows from the table: there is exactly one cloud environment, so nothing is "tried in the cloud first". A change is proven
in CI and on the device lab, then a person deploys it to `final`.

## 2. Promotion flow

1. Lanes push to their own branches `lane/<sublane>` and CI runs on every push; the **integrator** merges ready (green) lane heads into a candidate `lane/train-<time>`, CI runs on the candidate, and only a green candidate fast-forwards the **integration branch** (`claude/wonderful-thompson-k6ejnf`, "INT"). INT is therefore green by construction (docs/26 s3, docs/audit/2026-10-07-ci-audit.md).
2. CI green on INT builds the three debug APKs. (Until 2026-12-04 it also deployed **dev** automatically; that deploy is gone, see 1a and 2a.)
3. At the end of each day the lead cuts a **daily gate**: all CI green on the INT head, the day's 10-minute check done by the owner, sampled audit done. The head is tagged `gate-dayN-YYYYMMDD` and promoted to `main` by a pull request (merge commit, CI green on the merge).
4. In the final account, once fleet sizing is ordered (dormant today, see 1a; the live flow is 2a): `main` deploys **staging**; a manual `promote-prod` with the release tag and a required approver deploys **prod**; blue/green by traffic weights; rollback by shifting weights back; the database is forward-only (`docs/20` s5.6 expand/contract).
5. Android: a release tag `app-vX.Y.Z` builds signed APKs per ABI, attaches them to a GitHub Release, and creates a draft release in the admin portal for the rings.

### 2a. Version control and release flow for the final account (2026-12-04, D-OWNER-FINAL-ONLY-03)

Every server deploy and every APK is traceable to a tag, or to a commit id when no tag was cut.

**Server.**

1. Lanes merge into the integration branch (INT) as before; CI is green on the head.
2. The gate pull request merges INT into `main` (step 3 of section 2). `main` does not exist in this repository yet: it is created by
   `tools/github-governance.ps1` when the owner approves the flow (rule 11 of `CLAUDE.md`). Until then there are no server tags and
   every deploy is recorded by its commit id.
3. A **server release is the tag `server-vX.Y.Z` on a commit that is on `main`** (and so also on INT, because `main` only receives INT).
   Semantic versioning: X for a breaking contract or data change, Y for a feature, Z for a fix. `git tag server-v1.0.0 <commit>` then
   `git push origin server-v1.0.0`, by the lead after the owner's yes.
4. **Deploy to final**: Actions > `deploy` > Run workflow on the integration branch, environment `final`. Two ways:
   - `release_tag` empty: the head of INT is deployed. The run records the `server-v*` tag of that commit when it has one and the commit
     is on `main`, otherwise the commit id.
   - `release_tag = server-vX.Y.Z`: exactly the tagged commit is deployed, and only when the tag exists, its commit is on INT and it is
     on `main`. `deploy.sh` still refuses to replace the live commit by one of its ancestors; going back is a rollback (`rollback_sha`).
5. **The record**: the run summary starts with "Deploying <tag or commit> on final" (a rollback: "Rolling back to", named after the commit it goes back to), and the Application Insights release marker of the
   environment carries `Release` (the tag, or the commit) and `Commit`. The live API reports its commit in `/v1/health` as before.
6. A deploy is never automatic. No green CI run, push or schedule deploys anything (D-FINAL-INFRA-15, D-OWNER-FINAL-ONLY-01).

**Apps.**

1. An app release is the tag `app-vX.Y.Z`. `release-app.yml` builds the three apps against `ARON_PROD_API_BASE_URL`, signs them, and
   publishes a GitHub Release with the APKs and their SHA-256 after the owner approves the `app-release` environment.
2. **Version codes.** A release gets versionCode `X*10000 + Y*100 + Z` (Y and Z at most 99). CI builds get versionCode = the `ci.yml` run
   number (near 2,800 on 2026-12-04) and version name `0.<n>.<m>`, are signed with the same key, and are on the test phones. Android
   refuses an update whose code is not higher than the installed one. **Decision: the scheme stays and the first tag is fixed:
   the first app release is `app-v1.0.0` (versionCode 10000).** The workflow enforces it and fails closed: major version 0 is refused,
   and the code must be above the newest `ci.yml` run number and above every published `app-v*` release. `tools/final-move.ps1
   -TagRelease` now defaults to `app-v1.0.0` (it defaulted to `app-v0.1.0`, code 100, which every test phone would have refused).
   Known limit: when the CI run number reaches the release codes (run 10,000 at the earliest), the next release tag is refused until
   its code is above the run number, which then needs a major version bump or a new CI code scheme. Reopen this before run 9,000.
3. **Release notes**: `docs/releases/app-vX.Y.Z.md`, Bangla and English, committed before the tag (copy `docs/releases/TEMPLATE.md`).
   The workflow stops without it. The first entry, `docs/releases/app-v1.0.0.md`, exists.

**Changelog.** `CHANGELOG.md` at the repository root (Keep a Changelog). Every lane adds its line under Unreleased in the same commit
as the change; the lead moves the lines under the tag heading when a tag is cut. It replaces "CHANGELOG.md generated per release" in
the table of section 3.

**Protection of the final environment.** `tools/github-governance.ps1 -FinalReviewer -AppReleaseOnly` makes the owner the required
reviewer of `azure-final` and sets `ARON_FINAL_REQUIRE_REVIEWER=true` (to be run before the Apsis load or the first real user). From
then on every job in `azure-final` waits for the owner, so the scheduled cost report and registry purge skip themselves and are run by
hand (D-OWNER-FINAL-ONLY-02).

## 3. Git and GitHub governance

**State today (2026-10-07 05:23 UTC, verified by the laptop operator with read-only API calls after the owner's approval):** governance is **applied**. `main` exists (created at the INT head c433001) and is protected: pull request required, strict (branch up to date), 0 required approvals (one human), conversation resolution on, no force-push, no deletion, admins not enforced, **8 required checks** (Repository gates (secrets, migrations, contract); Contract lint; Shared, db and backend (build and tests); Android debug APKs, unit tests and lint; Release APKs and APK size gate; Web (lint, types, tests, build, e2e); Container images (build and runtime smoke); Infra validation (Bicep, workflows)); the tag `baseline-2026-10-06` is at aac06e0; INT blocks force-push and deletion (no checks, no PR requirement, lanes keep pushing merge-first); environments `azure-dev` (branch INT, unchanged), `azure-stage` (branch main) and `azure-prod` (tags `server-v*` only, the owner is the required reviewer); secret scanning and push protection are on; the repository is public and INT is still the default branch. CODEOWNERS, the PR template and Dependabot are in the repository. Not yet done: the first daily gate pull request (INT to main), gate tags, CodeQL on pull requests (workflow exists).

**Target (applied by `tools/github-governance.ps1`, run by the laptop operator with the owner's approval):**

| Item | Rule |
|---|---|
| Branches | `main` = always releasable, protected. INT (`claude/wonderful-thompson-k6ejnf`) = integration, lanes push here with the merge-first, no-force protocol of `docs/26` s3. Hotfix branches `hotfix/*` from `main`. |
| `main` protection | pull request required; status checks required (`ci` jobs: contract, jvm, android, web, images, infra); branch up to date; no force push; no deletion; conversation resolution; **zero required approvals** because there is one human, so the gate is CI plus the lead's checks, not a rubber stamp. Admin may override in an emergency, and the override is visible. |
| Commits | one per finished row, `F-XXX-nnn: summary`; body lists tests run; trailer `Co-Authored-By: Claude <noreply@anthropic.com>`; never force-push or rewrite INT. |
| Pull requests | only for promotion INT to `main`, daily at the gate, with the gate report from `.github/pull_request_template.md`; the lead opens them once the owner has approved the flow. |
| Tags | `gate-dayN-YYYYMMDD` at each daily gate; `baseline-2026-10-06` at the first green deploy; `app-vX.Y.Z` per Android release; `server-vX.Y.Z` per backend release. Semantic versioning; `CHANGELOG.md` generated per release. |
| Releases | GitHub Release per `app-v*` tag with the signed APKs (SHA-256 listed) and the release notes in Bangla and English. |
| CODEOWNERS | the owner for everything, with the lane-to-folder map as comments (`docs/26` s2); there is one human reviewer. |
| Supply chain | Dependabot for Gradle, npm, GitHub Actions and Docker; Actions pinned by SHA (already true); secret scanning and push protection on; CodeQL for Kotlin and TypeScript; `gitleaks` in CI. |
| Migrations | forward-only, checksum-checked, expand/contract (`docs/20` s5.6). A shipped migration is never edited. |
| Contract | `oasdiff` breaking-change check in CI; a breaking change needs a `schema_version` bump and a lead-approved request file. |

### 3a. Repository visibility (found 2026-10-07; owner decision: stays public until the product is complete)

The repository `asefameerador96-ctrl/Aron-Pro-Max` has been **public** since it was created on 2026-10-04 (GitHub reports `visibility: public`). It holds AKTCL's whole rebuild: code, infra, specs, price catalogue seed, UI reference images, sales-data aggregates, the Azure subscription and tenant ids in `infra/bootstrap-azure.ps1` and `docs/23`. No secret is committed (secrets live in GitHub secrets and Key Vault; forked PRs get none), but the content is company IP and should be private. Consequences of going private: GitHub Actions minutes become metered (free plan 2,000 a month; the owner sets a spending limit under Billing so CI never stops); CodeQL and secret scanning need GitHub Advanced Security, so CI uses gitleaks, OSV-scanner and Semgrep, which work either way. `tools/github-governance.ps1 -MakePrivate` does the change after the owner approves.

**Made private on 2026-10-24 by the owner (D-REPO-PRIVATE-01 in `DECISIONS.md`).** Actions minutes and artifact storage now count against the owner's plan, so `ci.yml` changed in three ways: a push to a lane branch cancels that branch's older running ci run (pull requests cancel as before; a started run on the integration branch or `main` is never cancelled and a manual run cancels nothing, so the newest INT head still gets a verdict and the dev deploy is untouched); artifact retention went from 90 to 30 days for the SBOMs and the data dictionary, and the release-signed dev APKs keep 30 days for the owner's device checks (debug APKs 14, failure reports 7, unchanged); the dependency-review step is skipped on the private repository because it needs GitHub Advanced Security, and OSV-Scanner in the gates job covers dependency vulnerabilities there. CodeQL (`codeql.yml`, pull requests to `main` and nightly) needs GitHub Advanced Security too, so its analysis job now runs only when a first job reads the repository as public from the GitHub API (a scheduled run has no event payload, so the event's `repository.private` cannot decide it); the workflow and its schedule stay and resume as soon as the repository is public again, and enabling Advanced Security on the private repository means removing that guard.

**Public again since 2026-10-24 ~13:33 UTC (owner's decision, D-REPO-PUBLIC-02 in `DECISIONS.md`):** the owner reversed the switch the same day; the rule of 2026-10-07 holds again (public until the product is complete, private at go-live with the Actions spending limit set first). The `ci.yml` and `codeql.yml` changes above stay in place and simply read the visibility at run time: dependency review and CodeQL run again while the repository is public, the lane-only concurrency cancel and the 30-day retention stay on either way.

## 4. Rollback and recovery

| What | How | Proof |
|---|---|---|
| Bad API or worker deploy | shift Container Apps traffic back to the previous revision (seconds); in-flight batches are replayed by `batch_uuid` | dev drill once; staging drill in the final account |
| Bad migration | forward fix (expand/contract keeps the old code working); point-in-time restore of the database as the last resort | restore drill on dev (Day 6) |
| Bad Android build | no downgrade; roll-forward release inside 24 hours; `cfg.release.blocked_versions` stops new captures only, never blocks upload | upgrade drill on the A06 |
| Lost data on a phone | none by design: the outbox holds every record until the server confirms it | kill-and-relaunch tests, device checks |
| Bad config change | `cfg` versions with rollback in the admin portal (F-ADM-043); blast-radius and what-if before applying | config tests |

## 4a. Pre-flight of data-dependent migrations (D-SV2-12, 2026-11-17)

Found on deploy 44170414803 (train 113): Flyway applied V0186..V0190 and then V0191 raised its own data guard (near-duplicate cluster names in dev), leaving the dev schema half way through a train. Rules, from then on:

1. **Every raising data guard of a pending migration has a mirror in the pre-flight.** The mirror is a READ-ONLY check (SQL in `db/preflight/`, packaged at `classpath:db/preflight`, run by `backend:platform` `MigrationPreflight` in the migrate role, in the same job and image, BEFORE Flyway applies anything). It prints zone codes, counts and ids only, never a name or other master data. It skips cleanly when its migration is already applied or the tables it reads do not exist.
2. **Outcome by environment**, decided from the environment the deploy itself declares (`ARON_ENV`, the Bicep `environmentName` of the job, never a caller-set input): every environment except `dev` (staging, prod, anything unknown) FAILS the deploy before any migration, changes nothing, and says what to do (for V0191: rename or merge the listed clusters in the admin portal). In `dev` only it repairs its test data (V0191: per group the lowest cluster id keeps its name, the others get an ` #<id>` suffix, one transaction, one audit row each through the platform's audit writer (no actor, via `job`), ids printed, never names), re-checks and fails if anything is left.
3. **Guards go in the FIRST migration of a train** (or only in the pre-flight), so that a stop leaves the schema at the old version, not half way.
4. **Pending migrations are rehearsed on a restored copy of the target database** (final account: a PITR restore of production) before a production window; the rehearsal runs the pre-flight too.
5. **Dev repair only for the raw value `dev`** of the job's `ARON_ENV` (an unset value, staging, prod or anything else fails); the repair takes its lock before it reads, picks another suffix when the candidate name is taken (exact or normalised), and logs only the SQLState of a database error, never its detail. Applicability of a check is keyed on Flyway's history (a successful row of the migration), not on an object the migration creates.
6. **Known untested path:** V0191's own ALTERs (route_day_event, outlet_change_request) run under `lock_timeout = '5s'` and have never run on dev with the old app serving; a lock timeout there rolls V0191 back cleanly and needs a re-run of the deploy.
7. **Checks in force.** `V0191-cluster-names` (zone codes and cluster ids; dev repairs). `V0199-titanium-tier` (the mirror of V0199's two raising data guards: a `Titanium` sub-channel, or the `titanium` sub_channel code-list item, under a channel other than Astha; channel codes and row ids only; NO automatic repair, because the right channel is a business decision, so it fails the deploy in EVERY environment, dev included: `Check.devRepair = false`; applies while V0199 is pending, keyed on `flyway_schema_history`). In dev the `V0191` repair runs (and commits) before `V0199-titanium-tier` can stop the deploy; the repair is idempotent and dev-only. The other raises in V0195..V0200 are 60 s lock-wait guards, not data guards, and the VALIDATE migrations V0196, V0198 and V0200 validate widened checks or new constraints on empty columns, so they cannot fail on existing rows.
8. A new check is a `MigrationPreflight.Check` plus its SQL file plus a test that seeds the offending rows, shows the non-dev failure (nothing changed, no data in the output) and the pass-through of a clean and of an already-migrated database.

## 5. What is not done yet (tracked, owner in brackets)

1. `main`, protection, baseline tag, environments, CODEOWNERS, Dependabot: **done 2026-10-07** (section 3). Open: the first daily gate pull request and the gate tags (lead), the Actions spending limit before the repository is made private (owner).
2. What exists for the final account (infra lane, checked 2026-10-07): `infra/params/stage.bicepparam` and `stage.apps.bicepparam` (compiled by `infra/validate.sh`, never deployed), `promote-prod.yml` and `release-app.yml` (inert until the repository variable `ARON_FINAL_ACCOUNT=true`), and the GitHub environments `azure-stage` (branch `main`) and `azure-prod` (owner as required reviewer, tags `server-v*` only) in `tools/github-governance.ps1`. Not there yet: a `stage` profile in `deploy.sh` and `deploy.yml` (so the staging deploy that `promote-prod.yml` checks cannot run), the `azure-stage`/`azure-prod` identities (`infra/bootstrap-azure.ps1 -Environment azure-prod` against the final subscription). The `deploy.yml` manual dispatch offers only `dev` and `dev-lite`. None of it is validated against Azure until the final account exists.
3. Device-lab protocol file and the 8-hour battery run: QA lane and the owner (Day 6).
