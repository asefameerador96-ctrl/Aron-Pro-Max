# Retire the test account (delete the old dev deployment)

Owner: infra lane with the lead. Written 2026-12-04 by lane `lane/retire-dev`. Decision: **D-OWNER-FINAL-ONLY-01** (owner, 2026-12-04):
"as long as it's the final product we are building in final azure, i don't think we need the aron pro max live on my other azure account"
and "do everything in the final azure account, i don't want to keep shifting again and again".

**Status: written, not run.** Nothing in this file has been executed by a lane. **Do not run any of this without the owner**: every
delete below is final, the owner runs it (or is present when the laptop operator runs it), and the owner says "delete it" for each part.

## What is deleted, and what is never touched

| Deleted | Where |
|---|---|
| resource group `rg-aron-dev` with everything in it (PostgreSQL server and its backups, Container Apps, Front Door, Key Vault, registry, storage, logs, alerts, budget) | Azure subscription `fdd05880-48dd-46bd-be4c-36f7039e71d7` (the old test account) |
| resource group `rg-aron-scope-probe` (the empty group the bootstrap made for the scope check) | the same subscription |
| the soft-deleted Key Vault of `rg-aron-dev` (purge) | the same subscription |
| the Entra application `sp-aron-github-dev` (the GitHub deploy identity of dev) and its service principal | the tenant of that subscription |
| repository-level secrets `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID` | GitHub repository `asefameerador96-ctrl/Aron-Pro-Max` |
| repository variable `AZURE_RESOURCE_GROUP` | the same repository |
| GitHub environment `azure-dev` | the same repository |

**Never touched:**

- **Every other resource group in subscription `fdd05880-48dd-46bd-be4c-36f7039e71d7` is unrelated to Aron and must not be touched.** Only the two
  groups named above are deleted, each by its exact name. No wildcard, no loop over groups, no subscription-level delete.
- The final account: `rg-aron-final`, `sp-aron-github-final`, the GitHub environment `azure-final` and its own `AZURE_*` secrets and
  variables. Every Azure command below names the old subscription, so a shell that is signed in to the final account cannot hit it.
- The repository-level Google and signing secrets (`MAPS_ANDROID_KEY`, `MAPS_WEB_KEY`, `GOOGLE_SERVICES_JSON`, `FCM_SERVICE_ACCOUNT_JSON`,
  `ANDROID_SIGNING_*`). CI and the final environment still read them (`docs/setup/move-to-final-account.md`). They are not part of this runbook.
- The repository variables `ARON_FINAL_ACCOUNT`, `ARON_PROD_API_BASE_URL`, `ARON_FINAL_REQUIRE_REVIEWER`.

## Before anything is deleted (all read-only)

1. **The code no longer needs dev.** This lane must be on the integration branch. The command prints nothing when no workflow names the old
   environment in code (one comment line in `deploy.yml` says that it is retired and is expected):

   ```powershell
   git fetch origin
   git grep -n -E "azure-dev|rg-aron-dev|azurefd.net" origin/claude/wonderful-thompson-k6ejnf -- .github/workflows
   ```

2. **The final environment stands on its own values.** Both lists must show the three `AZURE_*` secrets and `AZURE_RESOURCE_GROUP`,
   `AZURE_LOCATION`, `ARON_ALERT_EMAILS` (checked 2026-12-04: they do):

   ```powershell
   gh secret list --env azure-final --repo asefameerador96-ctrl/Aron-Pro-Max
   gh variable list --env azure-final --repo asefameerador96-ctrl/Aron-Pro-Max
   ```

3. **A final deploy and the scheduled jobs are green after this lane landed**: one `deploy` run with environment `final`, one `cost-report`
   run and one `acr-purge` dry run, all from the integration branch. If any of them is red, stop: fix that first.
4. **Nothing on dev is needed.** dev held synthetic data only (`docs/28`, `docs/30`). The owner confirms: no test phone still has unsent
   records for the dev server (open each app, the outbox is empty), and nobody wants a copy of the dev database or its photos.
   After the delete there is no way back: the backups go with the server.
5. **You are looking at the right subscription.** The first command shows who is signed in; the second lists the groups of the old
   subscription so the owner sees `rg-aron-dev` and `rg-aron-scope-probe` next to the unrelated ones:

   ```powershell
   az account show --query "{name:name, id:id, user:user.name}" -o table
   az group list --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --query "[].name" -o tsv
   ```

6. **What is inside the two groups** (read it; the second must be empty), whether a lock is on them, and the name of the Key Vault
   (write the vault name down now: it is needed for the purge after the group is gone):

   ```powershell
   az resource list --resource-group rg-aron-dev --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --query "[].{name:name, type:type}" -o table
   az resource list --resource-group rg-aron-scope-probe --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --query "[].{name:name, type:type}" -o table
   az lock list --resource-group rg-aron-dev --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 -o table
   az keyvault list --resource-group rg-aron-dev --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --query "[].name" -o tsv
   ```

   If `rg-aron-scope-probe` is not empty, or a lock is listed, stop and ask the lead.

## Step 1. Delete the two resource groups (owner says "delete it")

Each command asks nothing (`--yes`) and returns when the group is gone; `rg-aron-dev` takes 10 to 30 minutes (Front Door and the
private network are slow to delete).

```powershell
az group delete --name rg-aron-dev --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --yes
az group delete --name rg-aron-scope-probe --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --yes
```

Check, both must print `false`:

```powershell
az group exists --name rg-aron-dev --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7
az group exists --name rg-aron-scope-probe --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7
```

## Step 2. Purge the Key Vault

A deleted Key Vault is kept for 90 days (soft delete) and still holds the dev secrets. List the deleted vaults, find the name written
down in the pre-check (it starts with `kv-aron-dev`), and purge that one only:

```powershell
az keyvault list-deleted --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --resource-type vault --query "[].{name:name, deleted:properties.deletionDate, purgeOn:properties.scheduledPurgeDate}" -o table
az keyvault purge --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 --name <the kv-aron-dev vault name from the list>
```

If Azure answers that purge protection is on, the purge is not possible and not needed: the vault is unreadable now and Azure removes it
by itself on the `purgeOn` date. Write that date into `docs/status/retire-dev.md`.

## Step 3. Delete the deploy identity of dev

The application is found by its exact display name. Read the list first: it must show exactly one row, `sp-aron-github-dev`. Then look
for role assignments that would be left behind (after step 1 the list should be empty; anything listed is outside the two groups, so stop
and ask the lead instead of deleting it):

```powershell
az ad app list --display-name sp-aron-github-dev --query "[].{name:displayName, appId:appId}" -o table
az role assignment list --all --assignee <appId from the list> --subscription fdd05880-48dd-46bd-be4c-36f7039e71d7 -o table
az ad app delete --id <appId from the list>
```

Deleting the application also deletes its service principal and its federated credentials (the GitHub trust). Check, the list must be empty:

```powershell
az ad app list --display-name sp-aron-github-dev --query "[].appId" -o tsv
```

Never delete `sp-aron-github-final`.

## Step 4. GitHub cleanup

The three repository-level secrets and the repository variable belonged to the test account. The final environment has its own values
in `azure-final` (pre-check 2), and a job that names an environment reads those first, so nothing reads the repository-level ones any more.

```powershell
gh secret list --repo asefameerador96-ctrl/Aron-Pro-Max
gh secret delete AZURE_CLIENT_ID --repo asefameerador96-ctrl/Aron-Pro-Max
gh secret delete AZURE_TENANT_ID --repo asefameerador96-ctrl/Aron-Pro-Max
gh secret delete AZURE_SUBSCRIPTION_ID --repo asefameerador96-ctrl/Aron-Pro-Max
gh variable delete AZURE_RESOURCE_GROUP --repo asefameerador96-ctrl/Aron-Pro-Max
gh api --method DELETE repos/asefameerador96-ctrl/Aron-Pro-Max/environments/azure-dev
```

Do not add `--env` to the delete commands: that would delete the values of an environment instead. Check:

```powershell
gh secret list --repo asefameerador96-ctrl/Aron-Pro-Max
gh variable list --repo asefameerador96-ctrl/Aron-Pro-Max
gh api repos/asefameerador96-ctrl/Aron-Pro-Max/environments --jq ".environments[].name"
gh secret list --env azure-final --repo asefameerador96-ctrl/Aron-Pro-Max
```

The first list has no `AZURE_*` name left, the second has no `AZURE_RESOURCE_GROUP`, the third has no `azure-dev`, the fourth still shows
the three `AZURE_*` secrets of the final environment.

Not on the owner's list and left in place (2026-12-04): the repository variables `AZURE_LOCATION` and `ARON_ALERT_EMAILS`. They are
copies from the test account, `azure-final` has its own, and nothing reads the repository-level ones. They can go in a later cleanup.

## Step 5. Prove that the final environment did not notice

1. Actions > `cost-report` > Run workflow (integration branch): green, and the summary names `rg-aron-final`.
2. Actions > `whatif` > Run workflow, environment `final`: green, changes nothing.
3. `curl -s https://<final host>/v1/health/ready` answers 200 (`infra/scripts/print-api-host.sh` prints the host).
4. Write the date, who ran it and the result of each step into `docs/status/retire-dev.md` and add a row to `DECISIONS.md`.

## After the retirement

- The old subscription holds nothing of Aron. Do not bootstrap anything there again: `infra/bootstrap-azure.ps1` no longer accepts
  `azure-dev`. Note that the scripts recognised the test account by the presence of `rg-aron-dev`; once it is gone that extra check
  cannot fire any more, and the remaining fences are the subscription id stored in `azure-final` and the fixed group name `rg-aron-final`.
- The old dev host (`fde-aron-dev-...azurefd.net`) stops answering. APKs built by CI before this lane still point at it and cannot sign in:
  install a build made after this lane (it points at the final host when `ARON_PROD_API_BASE_URL` is set) or a release APK.
- The laptop checks `tools/checks/day1-check.ps1` to `day5-check.ps1` default to the old dev host; pass `-ApiHost` with the final host.
- Whether the old subscription itself is cancelled is the owner's call and not part of this runbook (it holds unrelated resource groups).
