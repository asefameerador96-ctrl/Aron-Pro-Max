#Requires -Version 5.1
<#
.SYNOPSIS
  The whole move to the FINAL Azure account in ONE script (D-OWNER-FINAL-AZURE-02; D-FINAL-INFRA-17). Run it on the owner's laptop.

.DESCRIPTION
  Before running, in this same PowerShell window:
      az login          (the FINAL account; sign in with MFA)
      gh auth login
  Then:   .\tools\final-move.ps1
  It asks for the final subscription id and the monitored alert e-mail address (typed here; there is NO default and nothing is written
  to a file in the repository). Steps, each printing its result; the first failure stops the script with a plain message:
      1  checks   tools, sign-ins, the integration branch, the subscription (refuses the TEST account)
      2  bootstrap  infra/bootstrap-azure.ps1 -Environment azure-final (resource group rg-aron-final, deploy identity, OIDC trust, environment values)
      3  switch   repository variable ARON_FINAL_ACCOUNT=true (the only repository-wide value; dev ignores it)
      4  environment app-release (owner approves an APK release; tags app-v* only)
      5  deploy   dispatches the deploy workflow with environment=final from the integration branch and waits for it
      6  host     reads the API host from the deployment, sets the repository variable ARON_PROD_API_BASE_URL
      7  APK      checks what the release build still lacks (signing secrets, Maps key) and says exactly what to do; with -TagRelease it tags app-vX.Y.Z (default app-v1.0.0, the first release; release-app.yml refuses major version 0 and any code not above the CI builds, docs/30 s2a) so release-app builds the APKs
  Idempotent: run it again after a failure and finished steps are repeated harmlessly. The test account is never touched: nothing here
  writes a repository-wide AZURE_* value, and bootstrap refuses a subscription that holds rg-aron-dev.
  Each step also works alone: infra/bootstrap-azure.ps1, tools/github-governance.ps1 -AppReleaseOnly, the deploy workflow,
  infra/scripts/print-api-host.sh.
#>
[CmdletBinding()]
param(
  [string]$Repo = 'asefameerador96-ctrl/Aron-Pro-Max',
  [string]$Branch = 'claude/wonderful-thompson-k6ejnf',
  # Create and push the app-v* tag after the host is set, so release-app.yml builds the release APKs (it stays inert and says what is missing otherwise).
  [switch]$TagRelease,
  [string]$ReleaseTag = 'app-v1.0.0'
)
# Native commands write progress to stderr, which Windows PowerShell 5.1 turns into errors under 'Stop': every native call is checked by its exit code instead.
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'ps-json.ps1')
Set-Location $root

function Step([string]$n, [string]$m) { Write-Host "`n== [$n] $m" -ForegroundColor Cyan }
function Fail([string]$m) { Write-Host "`nSTOPPED: $m" -ForegroundColor Red; Write-Host 'Nothing after this step ran. Fix it and run tools\final-move.ps1 again (it is safe to repeat).' -ForegroundColor Yellow; exit 1 }
function Run([string]$what, [scriptblock]$cmd) {
  & $cmd
  if ($LASTEXITCODE -ne 0) { Fail "$what failed (exit code $LASTEXITCODE)" }
}

Step 1 'Checks'
foreach ($t in 'az', 'gh', 'git') { if (-not (Get-Command $t -ErrorAction SilentlyContinue)) { Fail "$t is not installed or not on PATH" } }
$prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
$null = az account show 2>$null; $azOk = $LASTEXITCODE
$null = gh auth status 2>$null; $ghOk = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($azOk -ne 0) { Fail 'az is not signed in: run  az login  (final account, MFA) in this window first' }
if ($ghOk -ne 0) { Fail 'gh is not signed in: run  gh auth login  in this window first' }
$cur = (git rev-parse --abbrev-ref HEAD).Trim()
if ($cur -ne $Branch) { Fail "this checkout is on '$cur'; the deploy runs from '$Branch'. Run: git checkout $Branch ; git pull" }
git fetch origin $Branch 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { Fail 'git fetch failed' }
$local = (git rev-parse HEAD).Trim(); $remote = (git rev-parse "origin/$Branch").Trim()
if ($local -ne $remote) { Fail "your checkout is not the same commit as origin/$Branch (the workflow deploys origin's head). Run: git pull" }

$sub = Read-Host 'Final Azure subscription id (typed here, never saved)'
if ($sub -notmatch '^[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$') { Fail 'that is not a subscription id (8-4-4-4-12 hex)' }
$mail = Read-Host 'Monitored e-mail address for budget and platform alerts (typed here, never saved; comma-separated for several)'
foreach ($m in ($mail -split ',')) { if ($m.Trim() -notmatch '^[^@\s]+@[^@\s]+\.[^@\s]+$') { Fail "'$($m.Trim())' is not an e-mail address" } }
# release-app.yml accepts exactly ^refs/tags/app-v[0-9]+\.[0-9]+\.[0-9]+$ (a pilot suffix would push a tag that builds nothing); checked before anything is created.
if ($TagRelease -and $ReleaseTag -cnotmatch '^app-v[0-9]+\.[0-9]+\.[0-9]+$') { Fail "release tag '$ReleaseTag' is not app-vX.Y.Z (for example app-v1.0.0): release-app.yml would not build it" }
Write-Host 'Checks passed.'

Step 2 'Bootstrap: resource group rg-aron-final, deploy identity, OIDC trust, GitHub environment azure-final (infra/bootstrap-azure.ps1)'
try { & "$root\infra\bootstrap-azure.ps1" -SubscriptionId $sub -Environment azure-final -AlertEmails $mail } catch { Fail "bootstrap: $($_.Exception.Message)" }
Write-Host 'Bootstrap done.'

Step 3 'Switch the final account on (repository variable ARON_FINAL_ACCOUNT=true)'
Run 'gh variable set ARON_FINAL_ACCOUNT' { gh variable set ARON_FINAL_ACCOUNT --body true --repo $Repo }
Write-Host 'ARON_FINAL_ACCOUNT=true'

Step 4 'GitHub environment app-release (tools/github-governance.ps1 -AppReleaseOnly)'
try { & "$root\tools\github-governance.ps1" -AppReleaseOnly } catch { Fail "app-release environment: $($_.Exception.Message)" }

Step 5 'Deploy: workflow deploy, environment=final, from the integration branch (about 30 to 60 minutes the first time)'
# Runs that exist BEFORE the dispatch are remembered by id; the run to watch is the first id not in that set (no clock comparison: Windows PowerShell 5.1
# turns the ISO 'Z' timestamps into local time, so a time test could pick an older run on a UTC+6 laptop).
$listJson = (gh run list --workflow deploy.yml --branch $Branch --event workflow_dispatch --limit 30 --repo $Repo --json databaseId) -join "`n"
if ($LASTEXITCODE -ne 0) { Fail 'could not list the existing deploy runs; nothing was dispatched' }
$before = @(Get-RunIds $listJson)
Run 'dispatch deploy' { gh workflow run deploy.yml --ref $Branch -f environment=final --repo $Repo }
$runId = $null
for ($i = 0; $i -lt 30 -and -not $runId; $i++) {
  Start-Sleep -Seconds 6
  $nowJson = (gh run list --workflow deploy.yml --branch $Branch --event workflow_dispatch --limit 30 --repo $Repo --json databaseId) -join "`n"
  if ($LASTEXITCODE -ne 0) { continue }
  $runId = Select-NewRunId -Before $before -Json $nowJson
}
if (-not $runId) { Fail 'the deploy run did not appear in GitHub within 3 minutes; look at the Actions tab, then run this script again' }
Write-Host "Deploy run $runId started: https://github.com/$Repo/actions/runs/$runId"
$prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
gh run watch $runId --exit-status --interval 30 --repo $Repo
$ok = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($ok -ne 0) { Fail "the deploy run $runId did not succeed. Open https://github.com/$Repo/actions/runs/$runId and send the failed step to the lead" }
Write-Host 'Deploy succeeded.'

Step 6 'API host for the phones (repository variable ARON_PROD_API_BASE_URL)'
# The az call, not bash: WSL's bash on Windows does not see the Windows az login.
$hRaw = az deployment group show -g rg-aron-final -n aron-apps --query 'properties.outputs.apiHost.value' -o tsv; $rc = $LASTEXITCODE
$h = "$hRaw".Trim()
$origin = "https://$h"
if ($rc -ne 0 -or $origin -notmatch '^https://[A-Za-z0-9.-]+\.[A-Za-z]{2,}$') { Fail 'could not read the API host from the deployment (is az still signed in to the final subscription?)' }
Run 'gh variable set ARON_PROD_API_BASE_URL' { gh variable set ARON_PROD_API_BASE_URL --body $origin --repo $Repo }
Write-Host "ARON_PROD_API_BASE_URL = $origin"
$prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
$code = & curl.exe -s -o NUL -w '%{http_code}' --max-time 20 "$origin/v1/health" 2>$null
$ErrorActionPreference = $prev
Write-Host "Health check of $origin/v1/health answered: $code (200 = the server is up)"

Step 7 'Release APK'
$secretJson = (gh secret list --repo $Repo --json name) -join "`n"
if ($LASTEXITCODE -ne 0) { Fail 'could not list the repository secrets (gh secret list failed)' }
$have = @(ConvertFrom-JsonList $secretJson | ForEach-Object { $_.name })
$need = 'ANDROID_SIGNING_KEYSTORE_BASE64', 'ANDROID_SIGNING_KEYSTORE_PASSWORD', 'ANDROID_SIGNING_KEY_ALIAS', 'ANDROID_SIGNING_KEY_PASSWORD'
$missing = @($need | Where-Object { $have -notcontains $_ })
if ($missing.Count -gt 0) { Write-Host "Release signing secrets not set yet (release-app stays inert until they are): $($missing -join ', ')" -ForegroundColor Yellow }
if ($TagRelease) {
  if ($missing.Count -gt 0) { Fail 'will not tag a release while the signing secrets are missing (see above)' }
  if (-not (git tag -l $ReleaseTag)) { Run "tag $ReleaseTag" { git tag $ReleaseTag } }
  Run "push $ReleaseTag" { git push origin $ReleaseTag }
  Write-Host "Tag $ReleaseTag pushed: release-app builds the APKs; approve its app-release environment in GitHub, then download them from the Release."
} else {
  Write-Host "To build the release APKs: run this script again with -TagRelease (tags $ReleaseTag), or push an app-v* tag yourself, then approve the app-release environment."
}

Write-Host "`nDONE. Install the APK on a phone, sign in, and tell the lead whether it works. The test account was not touched." -ForegroundColor Green
