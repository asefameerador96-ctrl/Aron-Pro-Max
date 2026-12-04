#Requires -Version 5.1
<#
.SYNOPSIS
  One-time Azure + GitHub setup for ONE Aron environment (dev, final, stage or prod). Run it once per environment on your laptop.

.DESCRIPTION
  Creates an isolated resource group and a GitHub-only identity that can deploy
  ONLY into that group. Nothing else in the subscription is touched or readable
  by that identity, so the services that are already live cannot be interrupted.
  No password or secret is created: GitHub signs in with a short-lived token
  (OIDC federation).

  Secrets and variables are written into the GitHub ENVIRONMENT of this run (azure-dev, azure-stage or azure-prod), never
  repository-wide, so the test account and the final account coexist: a job that names an environment reads its values
  first. Repository-wide values of the same names (written by older runs) are left alone and are overridden.

  Before running, in this same PowerShell window:
      az login
      gh auth login

  The test account is retired (owner, 2026-12-04, D-OWNER-FINAL-ONLY-01): azure-dev is no longer an accepted value of
  -Environment, so this script cannot create the test environment or its identity again.
  Run (the ONE pilot environment of the final account, D-OWNER-FINAL-AZURE-02; tools/final-move.ps1 runs this for you):
      .\infra\bootstrap-azure.ps1 -SubscriptionId <final-subscription-id> -Environment azure-final -AlertEmails "<monitored-address>"
  Run (the dormant two-environment design; run tools/github-governance.ps1 FIRST: it creates azure-stage and azure-prod with their reviewer):
      .\infra\bootstrap-azure.ps1 -SubscriptionId <final-subscription-id> -ResourceGroup rg-aron-stage `
        -Environment azure-stage -AppName sp-aron-github-stage -AlertEmails "<monitored-address>"
      .\infra\bootstrap-azure.ps1 -SubscriptionId <final-subscription-id> -ResourceGroup rg-aron-prod `
        -Environment azure-prod -AppName sp-aron-github-prod -AlertEmails "<monitored-address>"
#>
[CmdletBinding()]
param(
  # No default: the repository is public and a subscription id does not belong in it (D-FINAL-INFRA-04).
  [Parameter(Mandatory = $true)]
  [ValidatePattern('^[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$')]
  [string]$SubscriptionId,
  [string]$Location       = 'southeastasia',
  # Empty = derived from -Environment (rg-aron-dev, rg-aron-stage, rg-aron-prod): the final account never inherits a dev name.
  [string]$ResourceGroup  = '',
  [string]$Repo           = 'asefameerador96-ctrl/Aron-Pro-Max',
  # azure-final (the one live environment), azure-stage or azure-prod, all in the final account. The OIDC subjects below name this
  # environment. azure-dev (the retired test account) is not accepted any more (D-OWNER-FINAL-ONLY-01).
  [ValidateSet('azure-final', 'azure-stage', 'azure-prod')]
  [string]$Environment    = 'azure-final',
  # azure-dev and azure-final: the only branch the environment (and so the Azure identity) accepts deployments from (the integration branch;
  # azure-final has NO required reviewer for now, D-FINAL-INFRA-15). azure-stage
  # (main) and azure-prod (server-v* and app-v* tags) get their policies from tools/github-governance.ps1.
  [string]$Branch         = 'claude/wonderful-thompson-k6ejnf',
  [string]$AppName        = '',
  # Who receives the budget and platform alerts (comma-separated). Stored as the GitHub variable ARON_ALERT_EMAILS.
  [string]$AlertEmails    = ''
)

$ErrorActionPreference = 'Stop'
. (Join-Path (Join-Path (Split-Path -Parent $PSScriptRoot) 'tools') 'ps-json.ps1')

function Step([string]$m) { Write-Host "`n== $m" -ForegroundColor Cyan }
function Check([string]$what) { if ($LASTEXITCODE -ne 0) { throw "FAILED: $what" } }

# Names follow the environment. A final environment must not end up with a test-account name (that would create rg-aron-dev and reuse
# the test deploy identity in the final subscription).
$short = $Environment -replace '^azure-', ''
if (-not $ResourceGroup) { $ResourceGroup = "rg-aron-$short" }
if (-not $AppName) { $AppName = "sp-aron-github-$short" }
if ($Environment -ne 'azure-dev' -and ($ResourceGroup -match '-dev$' -or $AppName -match '-dev$')) {
  throw "environment $Environment must not use the test names ($ResourceGroup, $AppName): leave -ResourceGroup and -AppName out, or give final names."
}

if ($Environment -eq 'azure-final' -and $ResourceGroup -ne 'rg-aron-final') { throw "azure-final deploys only into rg-aron-final (infra/deploy.sh refuses any other group), was $ResourceGroup." }

# FIRST, before anything is created in Azure: a final environment must already exist on GitHub with its required reviewer (made by
# tools/github-governance.ps1). `gh api` writes a 404 to stderr, which Windows PowerShell 5.1 turns into a terminating error under
# 'Stop', so the probe runs under 'Continue'.
if ($Environment -in @('azure-stage', 'azure-prod')) {
  $prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
  $reviewers = gh api "repos/$Repo/environments/$Environment" --jq '[.protection_rules[] | select(.type == "required_reviewers")] | length' 2>$null
  $ghExit = $LASTEXITCODE; $ErrorActionPreference = $prev
  if ($ghExit -ne 0 -or [int]$reviewers -lt 1) {
    throw "GitHub environment $Environment is missing or has no required reviewer: run tools/github-governance.ps1 first, then this script again. Nothing was created."
  }
}

Step 'Using the given subscription'
az account set --subscription $SubscriptionId; Check 'az account set'
$tenantId = az account show --query tenantId -o tsv; Check 'read tenant'
# A final environment must never be bootstrapped into the TEST subscription (same rule as infra/scripts/apsis-landing.sh): the test account
# holds rg-aron-dev. `az group exists` must answer exactly true or false.
if ($Environment -ne 'azure-dev') {
  $hasDev = (az group exists --name rg-aron-dev --subscription $SubscriptionId 2>$null | Out-String).Trim()
  if ($LASTEXITCODE -ne 0 -or ($hasDev -ne 'true' -and $hasDev -ne 'false')) { throw "cannot tell whether rg-aron-dev exists in the given subscription; nothing was created." }
  if ($hasDev -eq 'true') { throw "this subscription holds rg-aron-dev: it is the TEST account, and $Environment belongs to the final account. Nothing was created." }
}

# 1. Resource providers the platform needs (registration is idempotent and non-blocking).
Step 'Registering resource providers'
$providers = @(
  'Microsoft.App', 'Microsoft.ContainerRegistry', 'Microsoft.DBforPostgreSQL',
  'Microsoft.KeyVault', 'Microsoft.Storage', 'Microsoft.Insights',
  'Microsoft.OperationalInsights', 'Microsoft.Cdn', 'Microsoft.Network',
  'Microsoft.ManagedIdentity', 'Microsoft.LoadTestService', 'Microsoft.Cache',
  'Microsoft.ServiceBus', 'Microsoft.Consumption', 'Microsoft.AlertsManagement',
  'Microsoft.Authorization', 'Microsoft.EventGrid'
)
foreach ($p in $providers) { az provider register --namespace $p --only-show-errors | Out-Null; Check "register $p" }

# 2. The isolated resource group, plus an EMPTY probe group the GitHub identity gets no rights on: every deploy proves
#    the scope by attempting a test deployment into it and expecting AuthorizationFailed (infra/scripts/scope-check.sh).
Step "Creating resource group $ResourceGroup in $Location"
az group create --name $ResourceGroup --location $Location `
  --tags project=aron "environment=$($Environment -replace '^azure-', '')" owner=aktcl --only-show-errors | Out-Null
Check 'az group create'
az group create --name 'rg-aron-scope-probe' --location $Location `
  --tags project=aron purpose=scope-probe --only-show-errors | Out-Null
Check 'az group create (scope probe)'

# 3. The GitHub identity (app registration + service principal), created once.
Step "Creating the GitHub identity $AppName"
$appId = az ad app list --display-name $AppName --query '[0].appId' -o tsv
if (-not $appId) {
  $appId = az ad app create --display-name $AppName --query appId -o tsv; Check 'az ad app create'
  az ad sp create --id $appId --only-show-errors | Out-Null; Check 'az ad sp create'
}
$spObjectId = az ad sp show --id $appId --query id -o tsv; Check 'read service principal'
Write-Host "Client id: $appId"

# 4. Permissions: ONLY on the new resource group.
#    Contributor, plus Role Based Access Control Administrator LIMITED BY A CONDITION: the identity may create or delete
#    role assignments only for the data-plane roles the templates grant (infra/lib/naming.bicep), never Owner,
#    Contributor or User Access Administrator. An older unconditional assignment is replaced.
Step "Granting rights on $ResourceGroup only"
$scope = "/subscriptions/$SubscriptionId/resourceGroups/$ResourceGroup"
# No JMESPath functions in --query: az is a .cmd wrapper on Windows and cmd.exe breaks on the parentheses.
$hasJson = (az role assignment list --assignee $spObjectId --scope $scope --role 'Contributor' -o json) -join "`n"
Check 'list Contributor assignments (re-run in a minute if the new identity has not replicated yet)'
$has = @(ConvertFrom-JsonList $hasJson).Count
if ($has -eq 0) {
  az role assignment create --assignee-object-id $spObjectId --assignee-principal-type ServicePrincipal `
    --role 'Contributor' --scope $scope --only-show-errors | Out-Null
  Check 'role Contributor'
}
$rbacAdmin = 'f58310d9-a9f6-439a-9e8d-f62e7b41a168'
$allowed = @(
  '7f951dda-4ed3-4680-a7ca-43fe172d538d', # AcrPull
  '8311e382-0749-4cb8-b61a-304f252e45ec', # AcrPush
  '4633458b-17de-408a-b874-0445c86b69e6', # Key Vault Secrets User
  'b86a8fe4-44ce-4948-aee5-eccb2c155cd7', # Key Vault Secrets Officer
  'ba92f5b4-2d11-453d-a403-e96b0029c9fe', # Storage Blob Data Contributor
  'db58b8e5-c6ad-4a2a-8342-4190687cbf4a', # Storage Blob Delegator
  '8a0f0c08-91a1-4084-bc3d-661d67233fed', # Storage Queue Data Message Processor
  'c6a89b2d-59bc-44d0-9896-0f6e12d7b80a'  # Storage Queue Data Message Sender
) -join ', '
$condition = "((!(ActionMatches{'Microsoft.Authorization/roleAssignments/write'})) OR (@Request[Microsoft.Authorization/roleAssignments:RoleDefinitionId] ForAnyOfAnyValues:GuidEquals {$allowed})) AND ((!(ActionMatches{'Microsoft.Authorization/roleAssignments/delete'})) OR (@Resource[Microsoft.Authorization/roleAssignments:RoleDefinitionId] ForAnyOfAnyValues:GuidEquals {$allowed}))"
$assignJson = (az role assignment list --assignee $spObjectId --scope $scope --role $rbacAdmin --query '[].{id:id, condition:condition}' -o json) -join "`n"
Check 'list RBAC Administrator assignments'
$assignments = @(ConvertFrom-JsonList $assignJson)
function Normalize([string]$c) { if ($c) { ($c -replace '\s+', '') } else { '' } }
$good = @($assignments | Where-Object { (Normalize $_.condition) -eq (Normalize $condition) })
$stale = @($assignments | Where-Object { (Normalize $_.condition) -ne (Normalize $condition) })
if ($good.Count -eq 0) {
  $body = Join-Path $env:TEMP 'ra-rbac-admin.json'
  @{ properties = @{
       roleDefinitionId = "/subscriptions/$SubscriptionId/providers/Microsoft.Authorization/roleDefinitions/$rbacAdmin"
       principalId = $spObjectId; principalType = 'ServicePrincipal'
       condition = $condition; conditionVersion = '2.0' } } |
    ConvertTo-Json -Depth 5 | Set-Content -Path $body -Encoding utf8
  $raName = [guid]::NewGuid().ToString()
  az rest --method put --url "https://management.azure.com$scope/providers/Microsoft.Authorization/roleAssignments/${raName}?api-version=2022-04-01" `
    --body "@$body" --only-show-errors | Out-Null
  Check 'role RBAC Administrator (conditional)'
  Remove-Item $body -Force
}
# Only after the conditional assignment exists, remove any older one without the condition (no gap in rights).
foreach ($a in $stale) {
  Write-Host "Removing an RBAC Administrator assignment without the role condition: $($a.id)"
  az role assignment delete --ids $a.id --only-show-errors; Check 'delete unconditional RBAC Administrator'
}

# 5. GitHub may sign in as this identity ONLY from the named environment, which accepts deployments only from
#    $Branch (step 6). Pull requests get no Azure identity: a credential for them would let any PR act as the deployer.
Step 'Creating the GitHub sign-in trust (OIDC)'
$existing = az ad app federated-credential list --id $appId --query '[].name' -o tsv
if ($existing -contains 'github-pull-request') {
  az ad app federated-credential delete --id $appId --federated-credential-id 'github-pull-request' --only-show-errors
  Check 'remove the pull-request credential'
}
# GitHub issues the subject in one of two forms, depending on the repository's OIDC settings:
#   classic:   repo:<owner>/<repo>:environment:<env>
#   with IDs:  repo:<owner>@<owner-id>/<repo>@<repo-id>:environment:<env>   (seen on this repository, 2026-10-06)
# Both are trusted; each is an exact match for this one repository and environment, so nothing else gains access.
$repoInfo = gh api "repos/$Repo" | ConvertFrom-Json; Check 'read repository ids'
$idSubject = "repo:$($repoInfo.owner.login)@$($repoInfo.owner.id)/$($repoInfo.name)@$($repoInfo.id):environment:$Environment"
$creds = @(
  @{ name = "github-environment-$Environment"; subject = "repo:${Repo}:environment:$Environment" },
  @{ name = "github-environment-$Environment-ids"; subject = $idSubject }
)
foreach ($c in $creds) {
  if ($existing -notcontains $c.name) {
    $tmp = Join-Path $env:TEMP "fc-$($c.name).json"
    @{ name = $c.name; issuer = 'https://token.actions.githubusercontent.com'
       subject = $c.subject; audiences = @('api://AzureADTokenExchange') } |
      ConvertTo-Json | Set-Content -Path $tmp -Encoding utf8
    az ad app federated-credential create --id $appId --parameters "@$tmp" --only-show-errors | Out-Null
    Check "federated credential $($c.name)"
    Remove-Item $tmp -Force
  }
}

# 6. Tell GitHub (these three values are identifiers, not passwords). Everything goes into the GitHub ENVIRONMENT of this
#    run, so a second bootstrap (the final account) never overwrites the first (the test account).
Step "Writing settings into GitHub environment $Environment of $Repo"
if ($Environment -in @('azure-dev', 'azure-final')) {
  # The test account's environment and the pilot environment of the final account: created here (integration branch only).
  $envBody = Join-Path $env:TEMP 'gh-environment.json'
  # A re-run must not strip protection the owner added (a required reviewer, a wait timer): read the environment first and send those back.
  $keep = @{ deployment_branch_policy = @{ protected_branches = $false; custom_branch_policies = $true } }
  $prevPref = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
  $cur = gh api "repos/$Repo/environments/$Environment" 2>$null | ConvertFrom-Json
  $ErrorActionPreference = $prevPref
  if ($cur -and $cur.protection_rules) {
    $rev = @()
    foreach ($rule in $cur.protection_rules) {
      if ($rule.type -eq 'required_reviewers') {
        foreach ($r in $rule.reviewers) { $rev += @{ type = $r.type; id = $r.reviewer.id } }
        if ($null -ne $rule.prevent_self_review) { $keep['prevent_self_review'] = [bool]$rule.prevent_self_review }
      }
      if ($rule.type -eq 'wait_timer') { $keep['wait_timer'] = $rule.wait_timer }
    }
    if ($rev.Count -gt 0) { $keep['reviewers'] = $rev; Write-Host "Keeping $($rev.Count) required reviewer(s) already on $Environment." }
  }
  $keep | ConvertTo-Json -Depth 6 | Set-Content -Path $envBody -Encoding ascii
  gh api --method PUT "repos/$Repo/environments/$Environment" --input $envBody | Out-Null; Check 'create environment'
  Remove-Item $envBody -Force
  $policies = gh api "repos/$Repo/environments/$Environment/deployment-branch-policies" --jq '.branch_policies[].name'
  if ($policies -notcontains $Branch) {
    gh api --method POST "repos/$Repo/environments/$Environment/deployment-branch-policies" -f "name=$Branch" -f type=branch | Out-Null
    Check "environment branch policy $Branch"
  }
}
gh secret set AZURE_CLIENT_ID       --env $Environment --body $appId          --repo $Repo; Check 'secret AZURE_CLIENT_ID'
gh secret set AZURE_TENANT_ID       --env $Environment --body $tenantId       --repo $Repo; Check 'secret AZURE_TENANT_ID'
gh secret set AZURE_SUBSCRIPTION_ID --env $Environment --body $SubscriptionId --repo $Repo; Check 'secret AZURE_SUBSCRIPTION_ID'
gh variable set AZURE_RESOURCE_GROUP --env $Environment --body $ResourceGroup --repo $Repo; Check 'variable AZURE_RESOURCE_GROUP'
gh variable set AZURE_LOCATION       --env $Environment --body $Location      --repo $Repo; Check 'variable AZURE_LOCATION'
if ($AlertEmails) {
  gh variable set ARON_ALERT_EMAILS  --env $Environment --body $AlertEmails   --repo $Repo; Check 'variable ARON_ALERT_EMAILS'
} else {
  Write-Host "No -AlertEmails given: set the GitHub variable ARON_ALERT_EMAILS in environment $Environment before the first deploy." -ForegroundColor Yellow
}
$repoWide = gh variable list --repo $Repo --json name --jq '.[].name' 2>$null
if ($repoWide -contains 'AZURE_RESOURCE_GROUP') {
  Write-Host 'Note: repository-wide AZURE_* variables from an older run still exist; the environment values above win for jobs that name an environment.' -ForegroundColor Yellow
}

# 7. A snapshot of regional compute quota, so heavy load tests cannot starve live services.
Step "Saving a compute-quota snapshot for $Location"
# In the temp folder, never in the repository checkout (a public repository: nothing generated is left where `git add -A` finds it).
$q = Join-Path $env:TEMP "aron-quota-$Location.txt"
$usageJson = (az vm list-usage --location $Location -o json) -join "`n"
Check 'read the compute quota'
@(ConvertFrom-JsonList $usageJson) |
  Where-Object { $_.name.value -like '*ores*' } |
  Select-Object @{n='name'; e={$_.name.localizedValue}}, @{n='used'; e={$_.currentValue}}, limit |
  Format-Table -AutoSize | Out-File -Encoding utf8 $q
Write-Host "Saved $q"
Get-Content $q | Write-Host

Step 'Done'
Write-Host @"

Created:
  resource group   $ResourceGroup ($Location)
  GitHub identity  $AppName  (client id $appId)
  rights           Contributor + RBAC Administrator (data-plane roles only) on $ResourceGroup ONLY
  deploys from     the rules of GitHub environment '$Environment'
  GitHub           environment '$Environment': 3 secrets and 2 to 3 variables, scoped to it, in $Repo

Nothing outside $ResourceGroup was changed. Tell me when this finished.
"@
