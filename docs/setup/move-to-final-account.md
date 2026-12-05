# Moving Aron from the TEST account to the FINAL account (runbook)

Owner: infra lane. Binding context: `docs/28-environment-profiles.md`, `docs/30-environments-git-release.md`, and the owner's decision
**D-OWNER-FINAL-AZURE-02 (2026-11-30)**: the final Azure account is in hand; region **Southeast Asia**; **ONE environment at first, pilot
size** (the shape of today's dev: 5 to 10 users, cheap, no zone or geo redundancy, no Front Door Premium, no WAF, no read replica), not
stage plus prod; **budget cap USD 5,000 a month**; the owner signs in on their laptop (`az login` with MFA); GitHub Actions deploys
through OIDC federation with **no stored secret**; the database starts **empty** and is built by the migrations; the test account stays
untouched and dev keeps working until the owner confirms the new one. Rewritten 2026-11-30 (D-FINAL-INFRA-15 to -21) by lane F-INFRA2.
**Size superseded 2026-12-05 (D-OWNER-FINAL-PROD-SIZE-01, "Full size now"):** the same environment is fleet-sized and its budget is USD 7,000;
the table and the steps are in `docs/28` (last section) and `docs/status/infra-final.md` section 9.
The earlier two-environment runbook (stage then prod) is in git history (`git log -- docs/setup/move-to-final-account.md`); its design
is kept dormant, see the last section. Nothing here ran against a live final subscription: **"live-only" marks what only the final account can
prove**, and `docs/status/infra-final.md` section 8 lists it.

**Update 2026-12-04 (owner, D-OWNER-FINAL-ONLY-01): the move is one way and the test account is retired.** The final account is the
only cloud target. No workflow deploys to or reads from the test account any more; `cost-report`, `acr-purge`, `ops-diagnose`, `whatif`
and the restore drill run against `azure-final`; `reset` cannot reach a real environment. The old resources are deleted by the owner
with `docs/runbooks/retire-dev-account.md`. Where the text below says that dev keeps working or that a workflow stays on `azure-dev`,
this paragraph wins.

**Placeholders.** The repository is public. The subscription id, tenant id and the alert address are typed on the laptop when the script
asks; they are never committed, never defaults, never written to a file.

## The owner does three things

1. On the laptop, in one PowerShell window: `az login` (the FINAL account, MFA) and `gh auth login`.
2. Run **one** script: `.\tools\final-move.ps1`. It asks for the final subscription id and the monitored alert e-mail address, then does
   everything below, prints each step's result and **stops at the first failure with a plain message**. It is safe to run again.
3. Install the release APK on a phone, sign in, and tell the lead whether it works.

## What `tools/final-move.ps1` does (each step also works alone)

| Step | What | Alone |
|---|---|---|
| 1 checks | az, gh, git present and signed in; the checkout is the integration branch at origin's head; the subscription id and e-mail are well formed | |
| 2 bootstrap | resource group **`rg-aron-final`** (+ the empty scope-probe group), deploy identity `sp-aron-github-final` limited to that group (Contributor + role-conditioned RBAC Administrator), the OIDC trust for the GitHub environment **`azure-final`** only (classic and id-qualified subject), resource providers; writes `AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_SUBSCRIPTION_ID` (secrets) and `AZURE_RESOURCE_GROUP`, `AZURE_LOCATION`, `ARON_ALERT_EMAILS` (variables) **into `azure-final` only**. **Refuses a subscription that holds `rg-aron-dev`** (that is the test account). The subscription id has no default | `infra\bootstrap-azure.ps1 -SubscriptionId <final-subscription-id> -Environment azure-final -AlertEmails "<monitored-address>"` |
| 3 switch | repository variable `ARON_FINAL_ACCOUNT=true`: every final workflow checks it | `gh variable set ARON_FINAL_ACCOUNT --body true` |
| 4 app-release | the GitHub environment `app-release` (the owner approves an APK release; tags `app-v*` only; no Azure identity). Nothing else of the governance script runs: no `main`, no branch protection, no `azure-stage`/`azure-prod` | `tools\github-governance.ps1 -AppReleaseOnly` |
| 5 deploy | dispatches workflow **deploy** with `environment=final` from the integration branch, remembers the ids of the runs that existed before and watches the new one (no clock comparison), and waits (30 to 60 minutes the first time) | Actions > deploy > Run workflow, branch = integration branch, environment `final` |
| 6 host | reads the API host from the deployment with `az` (not bash: WSL's bash does not see the Windows login) and sets the repository variable `ARON_PROD_API_BASE_URL` to it (`release-app.yml` reads it; the test account never sets it); health-checks it | `gh variable set ARON_PROD_API_BASE_URL --body "$(AZURE_RESOURCE_GROUP=rg-aron-final infra/scripts/print-api-host.sh)"` |
| 7 APK | reports which release signing secrets (`ANDROID_SIGNING_*`) are still missing; with `-TagRelease` it checks the tag against the pattern `release-app.yml` accepts (`app-vX.Y.Z`, default `app-v1.0.0`, the first release: `docs/30` section 2a; a pilot suffix would push a tag that builds nothing) and pushes it, which makes `release-app.yml` build, sign and publish the SR, AMO and TSO APKs once the owner approves `app-release` | push an `app-v*` tag |

### How the environment is named and wired

| Item | Value |
|---|---|
| Profile / environment name | `final` (`infra/params/final.bicepparam`, `final.apps.bicepparam`) |
| Resource group, identity, GitHub environment | `rg-aron-final`, `sp-aron-github-final`, `azure-final` |
| Resource names | `*-aron-final-*` (for example `ca-aron-final-api`, `psql-aron-final-<suffix>`, `kv-aron-final-<suffix>`) |
| Region | Southeast Asia (`deploy.sh final` refuses any other `AZURE_LOCATION`) |
| Deploys | manual dispatch only, from the integration branch; never after a ci run (no environment has an automatic deploy since 2026-12-04). A release deploy names its tag in `release_tag` (`docs/30` section 2a) |
| Guards, three lines | `deploy.yml` first step (switch on, manual dispatch, integration branch; reviewer only if the switch below is on); `deploy.sh final` (switch on, the signed-in subscription equals `AZURE_SUBSCRIPTION_ID`, group is exactly `rg-aron-final`, region); `infra/scripts/final-account-guard.sh final` for `whatif`, `ops-diagnose`, `cost-report`, `acr-purge` and `drill` |
| Scoping | secrets and variables live in the GitHub environment `azure-final`. A job that names an environment reads its own values before any repository value of the same name, so the environment never depends on a repository-wide `AZURE_*` value (those belonged to the test account and are deleted by `docs/runbooks/retire-dev-account.md`). Since 2026-12-04 `cost-report`, `acr-purge` and `drill` (restore into a copy only) run in `azure-final`; `reset` is hard-wired to a throwaway environment that does not exist |
| API host and the APK | Front Door **Standard** is on, so the API host is the Front Door host `*.azurefd.net`, **stable from the first deploy**: a later change of origin needs no new APK. It is the same host the server publishes as `ARON_PUBLIC_API_URL`; `deploy.sh` prints it in the job summary ("Phone API origin") and warns loudly when `ARON_PROD_API_BASE_URL` differs. A custom host name later is a parameter change plus a new APK, an owner decision |
| Server environment | `ARON_ENV=prod` semantics (the backend knows only dev and prod); the name `final` travels as `ARON_ENV_NAME` and in every resource name, app name, tag and log workspace (`log-aron-final`) |

### Shape and cost (estimates; the real figure is in Cost Management, live-only)

VNet-injected Container Apps environment (not zone redundant), private PostgreSQL Flexible Server (General Purpose D2ds_v5, 128 GiB
Premium SSD v2, **no HA, no geo-redundant backup, no replica**, 14-day point-in-time restore), Front Door **Standard** (no WAF policy,
no Premium, no Private Link), Key Vault, Basic registry, LRS storage, Log Analytics (1 GB a day cap), metric alerts, no log-search
alert rules. Expected about **USD 250 to 330 a month**; Front Door Standard's base fee (about USD 35) is part of it. The budget is
**USD 5,000** with e-mails at 50, 90 and 100 % of actual and 100 % forecast (to the address typed at the start); it is a cap that alerts,
not a limit that stops. WAF, Premium Front Door, zone-redundant HA and a replica are **later owner decisions**.

**Since 2026-12-05 (D-OWNER-FINAL-PROD-SIZE-01) the paragraph above is the PILOT shape, kept as history.** The live shape: PostgreSQL D8ds_v5 on
1,024 GiB Premium SSD v2 with zone-redundant HA, geo-redundant backup, 35-day point-in-time restore and an in-region read replica; api 3 to 30
replicas of 1 vCPU / 2 GiB (8 pre-scaled morning and evening); worker 3 replicas of 1 vCPU / 2 GiB; web 2 to 6; Log Analytics cap 8 GB a day;
budget **USD 7,000**. The owner was told about **USD 3,000 to 4,500 a month**. Still later owner decisions: WAF, Premium Front Door, Private Link,
a zone-redundant Container Apps environment, log-search alert rules.

## What `ARON_ENV=prod` changes versus dev (the audit the lead asked for)

The backend reads `ARON_ENV` in only these places (`Settings.kt`, `ServerConfig.kt`, `MasterDataLoader.kt`, `Wiring.kt`):

| Effect of prod | Consequence for the pilot |
|---|---|
| `ARON_DB_URL` is required (no localhost fallback) | the template always sets it |
| `cfg.device.require_enrolled` default is **true** (dev: false) | a registry default; the admin portal can change it. **Pilot phones must be enrolled, or the owner switches the setting off in the portal** |
| the master-data loader may run (dev needs a synthetic-data flag) | it runs only when someone starts it; nothing loads by itself |
| the enrolment QR carries `prod` as the environment label | cosmetic |
| infra: no dev seed, no dev smoke user, the Apsis loader job may exist | none of them runs in the pilot (`devSeed` is not set; the loader needs an image) |

Nothing else keys on `ARON_ENV`: **no SMS sending, no push fan-out limit, no fleet-size scheduler turns on because the environment is
prod**. The scale rules are the parameter file's (api 1 to 2 replicas, worker 1, web 0 to 1), the schedulers and sweeps are the
backend's own configuration registry, and push stays off until `FCM_SERVICE_ACCOUNT_JSON` is set in `azure-final`. To read the environment
name in health output and logs the backend would have to echo `ARON_ENV_NAME`; it does not yet (request to the lead). Until it does, the
resource group, the app names and the Log Analytics workspace say `final`.

## The required-reviewer switch (documented, off for now)

The owner is the only human and must not click every deploy, so `azure-final` has **no required reviewer** (lead ruling D-FINAL-INFRA-15;
the owner may change it). Turn it on **before the Apsis load or the first real user**: GitHub > Settings > Environments > `azure-final` >
Required reviewers (add the owner), then set the repository variable `ARON_FINAL_REQUIRE_REVIEWER=true`. From then on `deploy.yml`,
`whatif` and `ops-diagnose` refuse `final` while the environment has no reviewer (fail closed).

One command does both, in that order, and is safe to run again (it never creates the environment and never deletes anything):
`.\tools\github-governance.ps1 -FinalReviewer -AppReleaseOnly`. Without `-AppReleaseOnly` it also runs the whole governance script
(`main`, its protection, `azure-stage`, `azure-prod`). With the reviewer on, every job in `azure-final` waits for the owner's click,
so the scheduled `cost-report` and `acr-purge` skip themselves and are started by hand when wanted (D-OWNER-FINAL-ONLY-02).

## Optional values for the pilot (the owner, any time; the value is prompted for, never on a command line)

```powershell
gh secret set MAPS_WEB_KEY                    --env azure-final     # web map key of the final Google project
gh secret set FCM_SERVICE_ACCOUNT_JSON        --env azure-final     # new Firebase project; push is off without it
gh secret set PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON --env azure-final # optional until Play Integrity is live
gh secret set MAPS_ANDROID_KEY                --env app-release     # the APK's Maps key
gh secret set GOOGLE_SERVICES_JSON            --env app-release
```

**Plainly, for the owner: until these are set in `azure-final`, the `final` environment runs on the TEST account's Maps, Firebase (push) and Play Integrity
values**, because a job reads a repository-wide value when its environment has none of that name (the test Firebase account would be copied into the final
Key Vault). That is fine for a first look and wrong for real users: set them **before the first deploy** if you want final values from the start, otherwise set them and redeploy. `ci.yml` keeps reading the
repository values for the dev APKs. The signing secrets `ANDROID_SIGNING_KEYSTORE_BASE64`, `_KEYSTORE_PASSWORD`, `_KEY_ALIAS`, `_KEY_PASSWORD` stay
repository-wide (one release key for both accounts: `docs/24` D24-49).

## The Apsis dump landing place (private; later, when the owner is ready)

`infra/apsis-landing.bicep` + `infra/scripts/apsis-landing.sh` create a **private** storage account in its own group
`rg-aron-apsis-landing`: no public blob access, shared-key access off (**Microsoft Entra sign-in only**, no account key or SAS exists), TLS 1.2, network
default deny with the owner's IP address allowed for upload and a private endpoint for the loader, soft delete, a lifecycle rule and
diagnostic logs; the pipeline identity has no rights on that group. The script refuses a subscription that holds `rg-aron-dev` and accepts the
final one when it holds `rg-aron-final`. The private-endpoint subnet exists in the `final` VNet (`10.61.2.32/27`). Exact commands: `docs/requests/apsis-dump-landing.md`.
Apply every migration to the empty database **before** the load (the `migrate` job does it at the first deploy), and turn the reviewer switch on first.

## Phones (no MDM since D-OWNER-MDM-02)

There is **no device owner, no provisioning QR, no factory reset and no scheduled app blocking**; `docs/setup/device-owner-test-phone.md` is obsolete.

1. The **release APKs** come from `release-app.yml` (`app-v*` tag), built against `ARON_PROD_API_BASE_URL` (the Front Door host) and signed with the release key; they are on the GitHub Release with their SHA-256.
2. **Install and sign in again** (new host, new JWT key). A phone with an unsent outbox uploads to the TEST server first (the test server stays until the owner confirms the new one).
3. **Developer options must be off**: the apps refuse to run while they are on. Our own ADB walks need a per-device **lab exemption** granted from the server.
4. **Lab grant key pair, one per environment.** `seed-secrets.sh` creates `aron-lab-grant-key` and `aron-lab-grant-public` once per Key Vault for `final` (never printed); the deploy summary prints the public half ("Lab grant public key (final; not a secret)"), which is built into **this** environment's APK. Never reuse the test account's key. Until the public half is built in, no release build honours a grant (fail closed). Injecting it at release build time is a follow-up of the android lane.

## After the move

1. The owner installs the APK, signs in, and says it works. The test account is then retired: decided by the owner on 2026-12-04 (D-OWNER-FINAL-ONLY-01), done with `docs/runbooks/retire-dev-account.md` (the owner runs the deletes; nothing was deleted by a lane).
2. Run the pilot proofs in the final account (`docs/status/infra-final.md` section 8) and write the timings into `docs/status/infra.md`.
3. Real-user readiness (owner decisions, not done here): reviewer switch on, WAF, zone-redundant HA or a bigger SKU, custom host name, log-search alerts, the quota requests of `docs/setup/azure-quota-request.md` before any fleet sizing.

## The dormant two-environment design (kept, unreachable from the pilot)

`infra/params/stage*.bicepparam`, `prod*.bicepparam`, `promote-prod.yml`, `tools/github-governance.ps1` (main, protection, `azure-stage`,
`azure-prod`), the replica gate and the staging guards remain in the repository and in the tests. Nothing in the `final` path calls them. They
come back to life only when the owner decides to size for 8,500 users (then: quotas, `main` promotion flow, stage and prod bootstraps as in the
git history of this file).
