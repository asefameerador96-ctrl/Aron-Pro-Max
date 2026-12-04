#Requires -Version 5.1
<#
.SYNOPSIS
  One-time GitHub governance for Aron (docs/30 s3): creates `main`, protects it, tags the first green deploy, creates the
  `azure-stage` and `azure-prod` environments, and turns on secret scanning where the plan allows it.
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
  [switch]$AppReleaseOnly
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
    contexts = @(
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
# A re-run must never replace the LIVE required checks (the live list has more checks than the list above: e2e and analytics
# shards) with this script's older list. Protection that exists is left exactly as it is; change it by hand after re-reading it.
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

Step 'Environments for the final account: azure-stage (from main, owner approves) and azure-prod (owner approves; tags server-v*) and app-release (owner approves; tags app-v*). azure-dev is left alone.'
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
# AUD-DG-08: one set of names (azure-dev, azure-stage, azure-prod, app-release). This script only creates and updates; it never
# deletes. An unexpected environment is reported to the lead, not removed here.

Step 'Secret scanning and push protection (only where the plan supports it)'
try {
  Api PATCH "repos/$Repo" (@{ security_and_analysis = @{ secret_scanning = @{ status = 'enabled' }; secret_scanning_push_protection = @{ status = 'enabled' } } } | ConvertTo-Json -Depth 5) | Out-Null
  Write-Host 'secret scanning and push protection enabled'
} catch { Write-Warning "not available on this plan: $($_.Exception.Message) (gitleaks in CI covers it)" }

if ($script:ApiFailures -gt 0) { throw "$($script:ApiFailures) API call(s) failed: read the warnings above; nothing was deleted, the script is idempotent and can be re-run." }
Write-Host "`nDone. Next: the lead opens the first promotion PR (INT to main) at the first daily gate." -ForegroundColor Green
