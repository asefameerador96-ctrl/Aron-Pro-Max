// final = the ONE pilot-size environment of the FINAL Azure account (D-OWNER-FINAL-AZURE-02, 2026-11-30; D-FINAL-INFRA-15 to -21).
// The same shape as the test account's dev (VNet, private PostgreSQL, Front Door Standard, same sizes) minus everything that is
// redundancy or fleet size: NO zone-redundant HA, NO geo-redundant backup, NO read replica, NO zone-redundant Container Apps
// environment, NO Front Door Premium, NO WAF policy (a later owner decision), LRS storage. Region Southeast Asia. Budget cap USD 5,000 a
// month with alerts at 50, 90 and 100 % and a 100 % forecast. Deploys only through infra/deploy.sh final (guards: ARON_FINAL_ACCOUNT,
// the signed-in subscription, rg-aron-final). The database starts EMPTY and is built by the migrations.
using '../main.bicep'

// Values from the deploy environment (infra/deploy.sh). An unset OR empty variable takes the default, because GitHub
// passes an unset repository variable as an empty string.
var envLocation = readEnvironmentVariable('AZURE_LOCATION', '')
var envSuffix = readEnvironmentVariable('ARON_NAME_SUFFIX', '')
var envEmails = readEnvironmentVariable('ARON_ALERT_EMAILS', '')
var envBudget = readEnvironmentVariable('ARON_BUDGET_AMOUNT', '')
var envBudgetStart = readEnvironmentVariable('ARON_BUDGET_START_DATE', '')
var envDeployBudget = readEnvironmentVariable('ARON_DEPLOY_BUDGET', '')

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
param logDailyQuotaGb = '1'
param alertEmails = map(split(empty(envEmails) ? 'alerts@aron.invalid' : envEmails, ','), e => trim(e))
// USD 5,000 a month cap (owner, D-OWNER-FINAL-AZURE-02); e-mails at 50, 90 and 100 % and forecast 100 %. The pilot is expected far below it.
param budgetAmount = int(empty(envBudget) ? '5000' : envBudget)
param budgetStartDate = empty(envBudgetStart) ? '2026-12-01' : envBudgetStart
// deploy.sh sets ARON_DEPLOY_BUDGET=false only when Azure reports the subscription's cost policy is off (budgets
// cannot exist then); it warns loudly and the owner turns the policy on (docs/status/infra.md).
param deployBudget = envDeployBudget != 'false'

param keyVaultPurgeProtection = false
param registrySku = 'Basic'
param storageSku = 'Standard_LRS'
// Data lake (action row 7): pilot size, no zone redundancy even here (the docs/28 ZRS exception covers only what
// already existed in rg-aron-dev).
param lakeStorageSku = 'Standard_LRS'

// Tier, storage type and geo backup are fixed at creation; the deploy refuses changes. 256 GiB SSD v2 since 2027-01-02 (D-FINAL-DISK-256: 89 % of 128 was used); storage grows, never shrinks.
param postgresSkuTier = 'GeneralPurpose'
param postgresStorageType = 'PremiumV2_LRS'
param postgresSkuName = 'Standard_D2ds_v5'
param postgresStorageSizeGb = 256
param postgresStorageIops = 3000
param postgresStorageThroughputMBps = 125
param postgresHaMode = 'Disabled'
// Live zones of an existing server (set by deploy.sh; a failover swaps them); the defaults apply at creation.
var envPgPrimaryZone = readEnvironmentVariable('ARON_PG_PRIMARY_ZONE', '')
var envPgStandbyZone = readEnvironmentVariable('ARON_PG_STANDBY_ZONE', '')
param postgresPrimaryZone = empty(envPgPrimaryZone) ? '1' : envPgPrimaryZone
param postgresStandbyZone = empty(envPgStandbyZone) ? '2' : envPgStandbyZone
param postgresBackupRetentionDays = 14
param postgresGeoRedundantBackup = false
param postgresReadReplica = false
param postgresAdminPassword = readEnvironmentVariable('ARON_DB_ADMIN_PASSWORD', '')

param frontDoorSku = 'Standard_AzureFrontDoor'
// No WAF policy in the pilot (D-FINAL-INFRA-16): the three values below only keep the template's parameter set complete.
param wafEnabled = false
param wafMode = 'Prevention'
param wafManagedRuleSetAction = 'Log'
param wafIpRateLimitPer5Min = 20000
param frontDoorPrivateLink = false
