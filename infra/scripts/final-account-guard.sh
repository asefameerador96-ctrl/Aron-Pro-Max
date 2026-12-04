#!/usr/bin/env bash
# Where may an ops workflow (what-if, diagnose, cost report, registry purge, restore drill) run for this profile? One rule
# set for the workflows that are not deploys (deploy.yml keeps its own inline copy of the same rules, pinned by
# infra/tests/check_infra.py):
#   prod            REFUSED (azure-prod admits server-v* tags only; prod previews run from the laptop);
#   app-release     only checks that the environment has a required reviewer;
#   dev, dev-lite   REFUSED: the test account, rg-aron-dev and the GitHub environment azure-dev are retired (owner, 2026-12-04,
#                   D-OWNER-FINAL-ONLY-01); the parameter files stay only because the template tests compile them;
#   final           the ONE pilot environment of the final account: the integration branch, ARON_FINAL_ACCOUNT=true; a required reviewer only when
#                   the repository variable ARON_FINAL_REQUIRE_REVIEWER is true (the switch turned on before the Apsis load or the first real user);
#   stage, stage-lite   only in the FINAL account (ARON_FINAL_ACCOUNT=true) and only when the GitHub environment
#                   azure-stage / azure-prod exists WITH a required reviewer (GitHub creates a missing environment unprotected),
#                   from main. prod is refused here (see below). Fails closed: an unreadable environment is a refusal.
# Usage: GITHUB_REF=... GITHUB_REPOSITORY=... GH_TOKEN=... ARON_FINAL_ACCOUNT=... infra/scripts/final-account-guard.sh <profile>
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"
profile="${1:?profile: final, stage, stage-lite or prod (dev and dev-lite are retired)}"
ref="${GITHUB_REF:?GITHUB_REF}"
case "$profile" in
  dev|dev-lite)
    die "${profile} is retired: the test account and its GitHub environment azure-dev no longer exist; the only cloud target is the final account (profile final; D-OWNER-FINAL-ONLY-01)" ;;
  prod)
    die "read-only ops workflows do not run for prod: azure-prod admits only server-v* tags and its identity is the deployer. Run infra/validate.sh (what-if) and infra/scripts/diagnose.sh from the laptop with the owner's az sign-in instead" ;;
  app-release)
    # release-app.yml's release job: the environment must exist with a required reviewer (GitHub would create it unprotected)
    gh_env="app-release"
    reviewers="$(gh api "repos/${GITHUB_REPOSITORY:?GITHUB_REPOSITORY}/environments/${gh_env}" \
      --jq '[.protection_rules[]? | select(.type == "required_reviewers")] | length' 2>/dev/null)" \
      || die "cannot read the GitHub environment ${gh_env}; refusing the app release"
    if ! [[ "$reviewers" =~ ^[0-9]+$ ]] || [ "$reviewers" -lt 1 ]; then die "the GitHub environment ${gh_env} has no required reviewer; run tools/github-governance.ps1 first"; fi ;;
  final)
    # The ONE pilot environment of the final account (D-OWNER-FINAL-AZURE-02): integration branch, manual dispatch, the switch on. The
    # required reviewer is a documented switch, not a requirement, until the Apsis load or the first real user (D-FINAL-INFRA-15).
    [ "${ARON_FINAL_ACCOUNT:-}" = true ] || die "no final before the final account is switched on (ARON_FINAL_ACCOUNT, docs/28)"
    [ "$ref" = "refs/heads/claude/wonderful-thompson-k6ejnf" ] || die "final runs only from the integration branch, not ${ref}"
    if [ "${ARON_FINAL_REQUIRE_REVIEWER:-}" = true ]; then
      reviewers="$(gh api "repos/${GITHUB_REPOSITORY:?GITHUB_REPOSITORY}/environments/azure-final" \
        --jq '[.protection_rules[]? | select(.type == "required_reviewers")] | length' 2>/dev/null)" \
        || die "cannot read the GitHub environment azure-final; refusing final"
      if ! [[ "$reviewers" =~ ^[0-9]+$ ]] || [ "$reviewers" -lt 1 ]; then die "ARON_FINAL_REQUIRE_REVIEWER is true but azure-final has no required reviewer"; fi
    fi ;;
  stage|stage-lite)
    [ "${ARON_FINAL_ACCOUNT:-}" = true ] || die "no ${profile} before the final account exists (ARON_FINAL_ACCOUNT, docs/28)"
    [ "$ref" = "refs/heads/main" ] || die "${profile} runs only from main, not ${ref}"
    gh_env="azure-${profile%-lite}"
    reviewers="$(gh api "repos/${GITHUB_REPOSITORY:?GITHUB_REPOSITORY}/environments/${gh_env}" \
      --jq '[.protection_rules[]? | select(.type == "required_reviewers")] | length' 2>/dev/null)" \
      || die "cannot read the GitHub environment ${gh_env} (does it exist? does the token have actions: read?); refusing ${profile}"
    if ! [[ "$reviewers" =~ ^[0-9]+$ ]] || [ "$reviewers" -lt 1 ]; then
      die "the GitHub environment ${gh_env} has no required reviewer; run tools/github-governance.ps1 first"
    fi ;;
  *) die "unknown profile ${profile}" ;;
esac
note "${profile}: allowed from ${ref}"
