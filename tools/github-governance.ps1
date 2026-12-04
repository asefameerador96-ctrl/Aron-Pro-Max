#Requires -Version 5.1
<#
.SYNOPSIS
  One-time GitHub governance for Aron (docs/30 s3): creates `main`, protects it, tags the first green deploy, creates the
  `azure-stage` and `azure-prod` environments, and turns on secret scanning where the plan allows it.
  With -FinalReviewer it also makes the owner the required reviewer of `azure-final` (the one live environment) and sets
  the repository variable ARON_FINAL_REQUIRE_REVIEWER=true, the switch deploy.yml and the ops workflows check
  (D-FINAL-INFRA-15: before the Apsis load or the first real user). `-FinalReviewer -AppReleaseOnly` does only that and
  the app-release environment (no main, no azure-stage, no azure-prod).
  Run by the laptop operator, with the owner's approval, after `gh auth login`. Idempotent; it never deletes anything,
  never force-pushes, and never changes the default branch; on the integration branch it only blocks force-push and deletion.

  Uses only `gh api` with JSON files (no JMESPath: docs/status/laptop.md lesson).
#>
[CmdletBinding()]
param(
  [string]$Repo = 'asefameerador96-ctrl/Aron-Pro-Max',
  [string]$Int  = 'claude/wonderful-thompson-k6ejnf',
  [string]$BaselineSha = 'aac06e0',          # first green deploy through Front Door (CI run 37489113157)
  [string]$BaselineTag = 'baseline-2026-10-06',
  [int]$OwnerId = 252441038,                   # GitHub user id of the owner (required reviewer for prod)
  [switch]$MakePrivate,                         # also change the repository visibility from public to private
  # Only the app-release GitHub environment (owner approves; tags app-v* only) and nothing else: tools/final-move.ps1 uses it, so the pilot
  # move does not create main, protect it or create the dormant azure-stage / azure-prod environments (D-FINAL-INFRA-15).
  [switch]$AppReleaseOnly,
  # The owner becomes the required reviewer of azure-final and ARON_FINAL_REQUIRE_REVIEWER is set to true. The environment must already exist
  # (infra/bootstrap-azure.ps1 creates it with its Azure identity; this script never creates it, so it can never make an unbound copy).
  # Nothing is removed: the branch policy list is read first and the integration branch is added only when it is missing.
  [switch]$FinalReviewer
)
$ErrorActionPreference = 'Stop'
function Step([string]$m) { Write-Host "`n== $m" -ForegroundColor Cyan }
# A failed call is never silent: the exit code is checked and the response printed as a warning (a call that is allowed to
# fail, such as re-adding an existing deployment policy, is only a warning). The script counts failures and ends with an
# error summary, so "Done" is never printed after a failed step.
$script:ApiFailures = 0
function Api([string]$method, [string]$url, [string]$bodyJson) {
  if ($bodyJson) {
    # No byte-order mark: Windows PowerShell 5.1 writes one with -Encoding utf8, and GitHub then answers
    # "Problems parsing JSON" (HTTP 400).
    $f = New-TemporaryFile; [System.IO.File]::WriteAllText($f.FullName, $bodyJson, (New-Object System.Text.UTF8Encoding($false)))
    try { $out = gh api --method $method $url --input $f 2>&1 } finally { Remove-Item $f -ErrorAction SilentlyContinue }
  } else { $out = gh api --method $method $url 2>&1 }
  if ($LASTEXITCODE -ne 0) {
    $script:ApiFailures++
    Write-Warning "gh api $method $url failed (exit $LASTEXITCODE): $($out -join ' ')"
  }
  $out
}

if ($FinalReviewer) {
  Step 'azure-final: the owner as required reviewer, then ARON_FINAL_REQUIRE_REVIEWER=true (D-FINAL-INFRA-15, D-OWNER-FINAL-ONLY-01)'
  gh api "repos/$Repo/environments/azure-final" 2>$null | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'the GitHub environment azure-final does not exist (or cannot be read): run infra/bootstrap-azure.ps1 -Environment azure-final first. Nothing was changed.' }
  # The reviewer first, the switch second: with the switch on and no reviewer every final workflow refuses (fail closed), never the other way round.
  $finalBody = @{ wait_timer = 0; reviewers = @(@{ type = 'User'; id = $OwnerId }); deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } } | ConvertTo-Json -Depth 5
  $before = $script:ApiFailures
  Api PUT "repos/$Repo/environments/azure-final" $finalBody | Out-Null
  # azure-final admits the integration branch only. The policy is added only when it is missing (a re-run changes nothing; nothing is deleted).
  $policies = @((gh api "repos/$Repo/environments/azure-final/deployment-branch-policies?per_page=100" | ConvertFrom-Json).branch_policies | ForEach-Object { $_.name })
  if ($LASTEXITCODE -ne 0) { $script:ApiFailures++; Write-Warning 'could not read the branch policies of azure-final' }
  elseif ($policies -notcontains $Int) { Api POST "repos/$Repo/environments/azure-final/deployment-branch-policies" (@{ name = $Int; type = 'branch' } | ConvertTo-Json) | Out-Null }
  if ($script:ApiFailures -gt $before) { throw 'azure-final could not be given its reviewer (see the warnings above); ARON_FINAL_REQUIRE_REVIEWER was NOT changed.' }
  Write-Host 'environment azure-final: the owner is the required reviewer (integration branch only)'
  # The repository variable: created when missing, updated when present (never deleted).
  $varBody = @{ name = 'ARON_FINAL_REQUIRE_REVIEWER'; value = 'true' } | ConvertTo-Json
  gh api "repos/$Repo/actions/variables/ARON_FINAL_REQUIRE_REVIEWER" 2>$null | Out-Null
  if ($LASTEXITCODE -eq 0) { Api PATCH "repos/$Repo/actions/variables/ARON_FINAL_REQUIRE_REVIEWER" $varBody | Out-Null }
  else { Api POST "repos/$Repo/actions/variables" $varBody | Out-Null }
  if ($script:ApiFailures -gt $before) { throw 'ARON_FINAL_REQUIRE_REVIEWER could not be set (see the warnings above). The reviewer is in place; set the variable to true by hand or re-run.' }
  Write-Host 'repository variable ARON_FINAL_REQUIRE_REVIEWER = true: every final deploy now waits for the owner; the scheduled cost report and registry purge stop and are run by hand (docs/30 s2a)'
}

if ($AppReleaseOnly) {
  Step 'Environment app-release only (owner approves; tags app-v* only)'
  $appOnly = @{ wait_timer = 0; reviewers = @(@{ type = 'User'; id = $OwnerId }); deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } } | ConvertTo-Json -Depth 5
  Api PUT "repos/$Repo/environments/app-release" $appOnly | Out-Null
  Api POST "repos/$Repo/environments/app-release/deployment-branch-policies" (@{ name = 'app-v*'; type = 'tag' } | ConvertTo-Json) | Out-Null
  if ($script:ApiFailures -gt 0) { throw "$($script:ApiFailures) GitHub call(s) failed (see the warnings above)" }
  Write-Host 'environment app-release ready'
  return
}

if ($MakePrivate) {
  Step 'Make the repository private (it is public today: docs/30 s3a)'
  gh repo edit $Repo --visibility private --accept-visibility-change-consequences
  if ($LASTEXITCODE -ne 0) { throw 'could not change visibility' }
}

Step 'Current state'
$branches = (gh api "repos/$Repo/branches?per_page=100" | ConvertFrom-Json) | ForEach-Object { $_.name }
Write-Host ("Branches: " + ($branches -join ', '))
$intSha = (gh api "repos/$Repo/branches/$Int" | ConvertFrom-Json).commit.sha
Write-Host "INT head: $intSha"

Step 'Create main from the INT head (only if it does not exist)'
if ($branches -contains 'main') { Write-Host 'main already exists: not touched' }
else { Api POST "repos/$Repo/git/refs" (@{ ref = 'refs/heads/main'; sha = $intSha } | ConvertTo-Json) | Out-Null; Write-Host "main created at $intSha" }

Step "Tag the baseline ($BaselineTag)"
$baseFull = (gh api "repos/$Repo/commits/$BaselineSha" | ConvertFrom-Json).sha
$tags = (gh api "repos/$Repo/tags?per_page=100" | ConvertFrom-Json) | ForEach-Object { $_.name }
if ($tags -contains $BaselineTag) { Write-Host 'tag exists: not touched' }
else { Api POST "repos/$Repo/git/refs" (@{ ref = "refs/tags/$BaselineTag"; sha = $baseFull } | ConvertTo-Json) | Out-Null; Write-Host "tag $BaselineTag at $baseFull" }

Step 'Protect main (PR + required CI checks, no force push, no deletion, zero required approvals: one human)'
$protection = @{
  required_status_checks = @{
    strict = $true
    # The job names of .github/workflows/ci.yml exactly as GitHub reports them (re-read 2026-12-04; pinned against ci.yml
    # by infra/tests/check_infra.py, so a renamed job fails CI instead of leaving a check that never reports).
    # NOT required, on purpose: the matrix jobs, which GitHub reports as "Backend analytics tests (a)", "Backend analytics
    # tests (b)" and "Web e2e (shard 1 of 5)" to "Web e2e (shard 5 of 5)", and the build job "Web (lint, types, tests, build)".
    # A matrix job that is skipped reports only under its unexpanded name, so a required shard would block every pull
    # request that does not touch its area. Their always-running aggregators are required instead: the checks named
    # Backend analytics tests and Web (lint, types, tests, build, e2e) fail when a shard or the build job fails.
    contexts = @(
      'Detect changed areas',
      'Repository gates (secrets, migrations, contract)',
      'Shared, db and backend (build and tests)',
      'Backend app tests',
      'Backend analytics tests',
      'Android debug APKs, unit tests and lint',
      'Release APKs and APK size gate',
      'Web (lint, types, tests, build, e2e)',
      'Container images (build and runtime smoke)',
      'Infra validation (Bicep, workflows)',
      'Windows PowerShell 5.1 (parse and self-test)'
    )
  }
  enforce_admins = $false
  required_pull_request_reviews = @{ required_approving_review_count = 0; dismiss_stale_reviews = $false }
  restrictions = $null
  required_linear_history = $false
  allow_force_pushes = $false
  allow_deletions = $false
  required_conversation_resolution = $true
} | ConvertTo-Json -Depth 6
# A re-run must never replace the LIVE required checks with this script's list. Protection that exists is left exactly
# as it is; change it by hand after re-reading it against the list above.
gh api "repos/$Repo/branches/main/protection" 2>$null | Out-Null
if ($LASTEXITCODE -eq 0) {
  Write-Host 'main protection already exists: NOT touched (re-read its required checks in Settings > Branches before the first gate pull request)'
} else {
  Api PUT "repos/$Repo/branches/main/protection" $protection | Out-Null
  Write-Host 'main protection set'
}

Step "Protect the integration branch ($Int) from force-push and deletion only (lanes keep pushing directly: no PR, no required checks)"
$intProtection = @{
  required_status_checks = $null
  enforce_admins = $false
  required_pull_request_reviews = $null
  restrictions = $null
  allow_force_pushes = $false
  allow_deletions = $false
} | ConvertTo-Json -Depth 4
Api PUT "repos/$Repo/branches/$Int/protection" $intProtection | Out-Null
Write-Host "${Int}: force-push and deletion blocked"

Step 'Environments for the final account: azure-stage (from main, owner approves) and azure-prod (owner approves; tags server-v*) and app-release (owner approves; tags app-v*). azure-final is touched only by -FinalReviewer; the retired azure-dev is not touched (deleting it is the owner''s step in docs/runbooks/retire-dev-account.md).'
# Names match deploy.yml, promote-prod.yml, release-app.yml and the OIDC federated subjects (infra lane). deploy.yml refuses
# a stage or prod run whose environment has no required reviewer (D-FINAL-INFRA-03), so BOTH carry the owner as reviewer.
# Run this BEFORE the first workflow run that names them: GitHub creates a missing environment unprotected.
$stageBody = @{ wait_timer = 0; reviewers = @(@{ type = 'User'; id = $OwnerId }); deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } } | ConvertTo-Json -Depth 5
Api PUT "repos/$Repo/environments/azure-stage" $stageBody | Out-Null
Api POST "repos/$Repo/environments/azure-stage/deployment-branch-policies" (@{ name = 'main'; type = 'branch' } | ConvertTo-Json) | Out-Null
Write-Host 'environment azure-stage ready (owner is the required reviewer; branch main only)'
$prodBody = @{ wait_timer = 0; reviewers = @(@{ type = 'User'; id = $OwnerId }); deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } } | ConvertTo-Json -Depth 5
Api PUT "repos/$Repo/environments/azure-prod" $prodBody | Out-Null
Api POST "repos/$Repo/environments/azure-prod/deployment-branch-policies" (@{ name = 'server-v*'; type = 'tag' } | ConvertTo-Json) | Out-Null
# release-app.yml runs its release job in its OWN environment app-release (final Maps and Firebase values, owner approves, tags
# app-v* only). It has no Azure identity: no federated credential trusts it, so an app-v* job can never sign in to Azure.
$appBody = @{ wait_timer = 0; reviewers = @(@{ type = 'User'; id = $OwnerId }); deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } } | ConvertTo-Json -Depth 5
Api PUT "repos/$Repo/environments/app-release" $appBody | Out-Null
Api POST "repos/$Repo/environments/app-release/deployment-branch-policies" (@{ name = 'app-v*'; type = 'tag' } | ConvertTo-Json) | Out-Null
Write-Host 'environment app-release ready (owner is the required reviewer; tags app-v* only)'
# AUD-DG-08: one set of names (azure-final, azure-stage, azure-prod, app-release). This script only creates and updates; it never
# deletes. An unexpected environment is reported to the lead, not removed here.

Step 'Secret scanning and push protection (only where the plan supports it)'
try {
  Api PATCH "repos/$Repo" (@{ security_and_analysis = @{ secret_scanning = @{ status = 'enabled' }; secret_scanning_push_protection = @{ status = 'enabled' } } } | ConvertTo-Json -Depth 5) | Out-Null
  Write-Host 'secret scanning and push protection enabled'
} catch { Write-Warning "not available on this plan: $($_.Exception.Message) (gitleaks in CI covers it)" }

if ($script:ApiFailures -gt 0) { throw "$($script:ApiFailures) API call(s) failed: read the warnings above; nothing was deleted, the script is idempotent and can be re-run." }
Write-Host "`nDone. Next: the lead opens the first promotion PR (INT to main) at the first daily gate." -ForegroundColor Green
