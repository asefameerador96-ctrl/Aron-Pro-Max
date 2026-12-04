# Retire-dev lane status

## STATE (2026-12-04)

**Decision:** D-OWNER-FINAL-ONLY-01 to -04 in `DECISIONS.md`. The final Azure account (`rg-aron-final`, GitHub environment `azure-final`)
is the only cloud target; the test account (`rg-aron-dev`, `azure-dev`, repository-level `AZURE_*`) is retired in the code.

**Built (code, not run against Azure):**

- `deploy.yml`: no `workflow_run` trigger, no `dev` or `dev-lite`; default `final`; manual dispatch or `promote-prod` only; every final,
  stage and prod guard kept; new input `release_tag` and a "Release identity" step (tag on `main`, or the commit id).
- `cost-report.yml`, `acr-purge.yml`, `ops-diagnose.yml`, `whatif.yml`: environment `azure-final` behind `final-account-guard.sh`.
  The two scheduled ones skip their schedule once `ARON_FINAL_REQUIRE_REVIEWER` is true.
- `drill.yml`: final, `pitr` only (restore into a temporary copy); `failover` refused in the workflow and in `drill.sh`.
- `reset.yml`: throwaway only (guard job, literal environment `azure-throwaway`, group name check); `reset-to-profile.sh` refuses to
  delete outside `rg-aron-throwaway*`. No throwaway exists, so every run stops in the guard job.
- `ci.yml`: CI APKs read `ARON_PROD_API_BASE_URL`, else `https://api.aron-dev.invalid`. The variable was set on 2026-12-04 15:36 UTC (read
  with a read-only API call), so every CI APK, lane-branch and same-repository pull-request builds included, now talks to the final
  environment. That is the design (docs/30); with the variable unset the build stays green on the `.invalid` name.
- `release-app.yml`: version code guard; the first app tag is `app-v1.0.0`. `tools/final-move.ps1 -TagRelease` default changed to it.
- `tools/github-governance.ps1`: "Detect changed areas" added to the required checks, shard names documented as not required,
  new switch `-FinalReviewer`.
- `infra/deploy.sh`, `final-account-guard.sh`, `bootstrap-azure.ps1`: `dev`, `dev-lite` and `azure-dev` refused or not accepted.
- Docs: `docs/28`, `docs/30` (sections 1a and 2a), `docs/setup/move-to-final-account.md`, `docs/HANDOVER.md`, `infra/README.md`,
  `docs/runbooks/retire-dev-account.md`, `CHANGELOG.md`, `docs/releases/`.

**Gates run locally (Windows, Python 3.12, Git Bash; no Java, Docker, Bicep or az):** see the lane report of this commit. The
template-dependent tests of `infra/tests/check_infra.py` need the compiled Bicep and run only in CI (job "Infra validation").

**Not verified from this lane (say so, do not claim):**

- No workflow was dispatched and no `az` command that changes anything was run. The first `cost-report`, `acr-purge` (dry run),
  `whatif`, `ops-diagnose` and `drill` run against `azure-final` is still to come; the deploy identity is Contributor on the group, which
  the scripts need, but the cost reading and the restore drill have only ever run on the old account.
- `release_tag` cannot be used until `main` exists (the governance script creates it once the owner approves the flow).
- The runbook `docs/runbooks/retire-dev-account.md` is written and NOT run. Whether the dev Key Vault has purge protection was not read.
- actionlint and shellcheck are not on this machine; they run in CI.

**Not done, and why:**

- `CLAUDE.md` was not edited. The brief asked for a short edit of its environment section, but that brief was computed by the workflow
  and a lane does not rewrite its own standing instructions without the owner. Proposed wording for the owner or the lead to apply:
  - "Environment profiles": "The **final** Azure account is the home (owner, 2026-12-04, D-OWNER-FINAL-ONLY-01): one environment,
    `final`, pilot size (5 to 10 users), in `rg-aron-final`. The earlier test account is retired; nothing deploys to it. Never create
    fleet-sized resources, request big quotas, or enable zone/geo redundancy, WAF or Premium tiers without the sponsor's written yes.
    See `docs/28` and `docs/30` section 1a."
  - Rule 1: "**Final account only** (`docs/28`). Pilot size, minimal and cheap, until the owner orders fleet sizing."
  - Rule 11: "local, dev (CI ephemeral plus local, no cloud dev), qa (CI suites plus the device lab), pre-prod (the `stage` profile,
    not built), prod (the `final` profile today); releases are tags `server-vX.Y.Z` and `app-vX.Y.Z` (`docs/30` sections 1a, 2a)."
- `tools/checks/day1-check.ps1` to `day5-check.ps1` still default to the old dev host (historic laptop checks of the seven-day plan);
  pass `-ApiHost`. Older status, review and design-pack documents still describe dev as it was; they are history and were left.
- The repository variables `AZURE_LOCATION` and `ARON_ALERT_EMAILS` at repository level are test-account copies that nothing reads;
  they are not on the owner's deletion list and the runbook leaves them.

**Owner steps that remain:** run `docs/runbooks/retire-dev-account.md`; run `tools\github-governance.ps1 -FinalReviewer -AppReleaseOnly` before the Apsis load or the first real user.

**Review fix (2026-12-04):** a rollback was recorded under the name of the head it was started from. The "Release identity" step of
`deploy.yml` now names a rollback after the commit it goes back to (its own `server-v*` tag when that commit is on `main`, else its
commit id), refuses a `rollback_sha` that is not a full id of an earlier commit before any Azure sign-in, and the summary reads
"Rolling back to". `GIT_SHA` stays the head for the ancestor check of `deploy.sh`. Test: the release-identity case of `check_infra.py`.
