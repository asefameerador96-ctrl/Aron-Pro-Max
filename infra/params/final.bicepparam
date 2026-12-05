// final = the ONE environment of the FINAL Azure account (D-OWNER-FINAL-AZURE-02, 2026-11-30; D-FINAL-INFRA-15 to -21), FLEET-SIZED
// since the owner's "Full size now" (D-OWNER-FINAL-PROD-SIZE-01, 2026-12-05): it carries 7,000+ SRs, 1,050 AMOs and 291 TSOs.
// Database as the prod profile: D8ds_v5, Premium SSD v2 1,024 GiB at 12,000 IOPS and 300 MB/s, zone-redundant HA, 35-day
// point-in-time restore, GEO-REDUNDANT backup (creation-only: the server is created with it), in-region read replica (added by the
// first deploy that finds a completed backup, as prod), PgBouncer pool 40. Kept as they were, each a later owner decision: Front Door
// Standard with NO WAF policy and no Private Link, NO zone-redundant Container Apps environment (creation-only: the environment would
// have to be rebuilt), Basic registry, LRS storage, no Key Vault purge protection, no log-search alert rules. Region Southeast Asia.
// Budget cap USD 7,000 a month with alerts at 50, 90 and 100 % and a 100 % forecast. Deploys only through infra/deploy.sh final
// (guards: ARON_FINAL_ACCOUNT, the signed-in subscription, rg-aron-final). A new server starts EMPTY and is built by the migrations.
using '../main.bicep'

// Values from the deploy environment (infra/deploy.sh). An unset OR empty variable takes the default, because GitHub
// passes an unset repository variable as an empty string.
var envLocation = readEnvironmentVariable('AZURE_LOCATION', '')
var envSuffix = readEnvironmentVariable('ARON_NAME_SUFFIX', '')
var envEmails = readEnvironmentVariable('ARON_ALERT_EMAILS', '')
var envBudget = readEnvironmentVariable('ARON_BUDGET_AMOUNT', '')
var envBudgetStart = readEnvironmentVariable('ARON_BUDGET_START_DATE', '')
var envDeployBudget = readEnvironmentVariable('ARON_DEPLOY_BUDGET', '')
var envReplica = readEnvironmentVariable('ARON_PG_READ_REPLICA', '')

param environmentName = 'final'
param location = empty(envLocation) ? 'southeastasia' : envLocation
param nameSuffix = envSuffix

param privateNetworking = true
param deployFrontDoor = true
// Metric alerts and the budget stay; log-search alert rules are billed per rule, so they wait for the owner's call.
param enableLogAlerts = false
param containerEnvZoneRedundant = false

param vnetAddressPrefix = '10.61.0.0/16'
param acaSubnetPrefix = '10.61.0.0/24'
param postgresSubnetPrefix = '10.61.2.0/28'
// Private endpoints (the Apsis dump landing account first); /27 leaves room for the later ones.
param privateEndpointSubnetPrefix = '10.61.2.32/27'

param logRetentionDays = 30
// 8 GB a day as prod: at 3 to 30 api replicas the pilot's 1 GB cap would stop ingestion mid-day, and with it the log evidence of an
// incident and the deploy's own job logs (D-OWNER-FINAL-PROD-SIZE-01). A cap, not a commitment: billed per GB ingested.
param logDailyQuotaGb = '8'
param alertEmails = map(split(empty(envEmails) ? 'alerts@aron.invalid' : envEmails, ','), e => trim(e))
// USD 7,000 a month, the prod profile's figure (D-OWNER-FINAL-PROD-SIZE-01; was 5,000 for the pilot, D-OWNER-FINAL-AZURE-02): the owner
// was told about USD 3,000 to 4,500 a month, which would fire the old cap's 90 % e-mail in an ordinary month. E-mails at 50, 90 and 100 %
// and forecast 100 %; it alerts, it never stops anything. The repository variable ARON_BUDGET_AMOUNT, when set, wins over this default.
param budgetAmount = int(empty(envBudget) ? '7000' : envBudget)
param budgetStartDate = empty(envBudgetStart) ? '2026-12-01' : envBudgetStart
// deploy.sh sets ARON_DEPLOY_BUDGET=false only when Azure reports the subscription's cost policy is off (budgets
// cannot exist then); it warns loudly and the owner turns the policy on (docs/status/infra.md).
param deployBudget = envDeployBudget != 'false'

param keyVaultPurgeProtection = false
param registrySku = 'Basic'
param storageSku = 'Standard_LRS'
// Data lake (action row 7): no zone redundancy (a later owner decision; LRS and ZRS cannot be converted in place by the deploy).
param lakeStorageSku = 'Standard_LRS'

// Tier, storage type and geo backup are fixed at creation; the deploy refuses changes (whatif-guard.py, reset-to-profile.sh CHECK_ONLY),
// so the pilot server (D2ds_v5, 128 GiB, no geo backup) is deleted by the lead BEFORE the first deploy of this file and created anew.
// D8ds_v5 (IOPS cap 12,800) on SSD v2 1,024 GiB at 12,000 IOPS; 300 MB/s is just above the D8 290 MiB/s cap (the prod figures).
// SSD v2 has no autogrow: grow by hand at 70 % (the storage alert); storage grows, never shrinks.
param postgresSkuTier = 'GeneralPurpose'
param postgresStorageType = 'PremiumV2_LRS'
param postgresSkuName = 'Standard_D8ds_v5'
param postgresStorageSizeGb = 1024
param postgresStorageIops = 12000
param postgresStorageThroughputMBps = 300
param postgresHaMode = 'ZoneRedundant'
// Live zones of an existing server (set by deploy.sh; a failover swaps them); the defaults apply at creation.
var envPgPrimaryZone = readEnvironmentVariable('ARON_PG_PRIMARY_ZONE', '')
var envPgStandbyZone = readEnvironmentVariable('ARON_PG_STANDBY_ZONE', '')
param postgresPrimaryZone = empty(envPgPrimaryZone) ? '1' : envPgPrimaryZone
param postgresStandbyZone = empty(envPgStandbyZone) ? '2' : envPgStandbyZone
param postgresBackupRetentionDays = 35
param postgresGeoRedundantBackup = true
// Premium SSD v2 must finish its first backup before an in-region replica can be created (Learn), so deploy.sh's replica gate sets
// ARON_PG_READ_REPLICA=false while the primary has no completed backup and the next deploy adds the replica (the prod rule).
// With the replica, aron-db-read-url (ARON_DB_READ_URL of the api and the worker) points at it; without it, at the primary.
param postgresReadReplica = empty(envReplica) ? true : bool(envReplica)
// PgBouncer: 40 server connections per (login, database) on the 8-vCPU server (J-scale-audit finding 8; 20 is the template default).
param postgresPgbouncerPoolSize = 40
param postgresAdminPassword = readEnvironmentVariable('ARON_DB_ADMIN_PASSWORD', '')

param frontDoorSku = 'Standard_AzureFrontDoor'
// No WAF policy (D-FINAL-INFRA-16; unchanged by D-OWNER-FINAL-PROD-SIZE-01): the three values below only keep the template's parameter set complete.
param wafEnabled = false
param wafMode = 'Prevention'
param wafManagedRuleSetAction = 'Log'
param wafIpRateLimitPer5Min = 20000
param frontDoorPrivateLink = false
