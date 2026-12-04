// Resource names for one Aron environment, computed in ONE place so infra (main.bicep) and apps (apps.bicep) agree.
// Globally unique names carry a short suffix derived from the resource group id, so the same code deploys unchanged
// into another group or subscription (docs/23 s6: the move is re-running this code).

@export()
@description('Names of every resource of one environment.')
func names(prefix string, env string, suffix string) object => {
  vnet: 'vnet-${prefix}-${env}'
  logAnalytics: 'log-${prefix}-${env}'
  appInsights: 'appi-${prefix}-${env}'
  actionGroup: 'ag-${prefix}-${env}'
  keyVault: take('kv-${prefix}-${env}-${suffix}', 24)
  registry: take(toLower(replace('cr${prefix}${env}${suffix}', '-', '')), 50)
  storage: take(toLower(replace('st${prefix}${env}${suffix}', '-', '')), 24)
  // Data-lake account (hierarchical namespace; docs/status/data-architecture-review-2026-10-25.md s4).
  lakeStorage: take(toLower(replace('st${prefix}${env}lake${suffix}', '-', '')), 24)
  postgres: 'psql-${prefix}-${env}-${suffix}'
  postgresReplica: 'psql-${prefix}-${env}-${suffix}-r1'
  postgresDnsZone: '${prefix}-${env}-${suffix}.private.postgres.database.azure.com'
  containerEnv: 'cae-${prefix}-${env}'
  apiApp: 'ca-${prefix}-${env}-api'
  workerApp: 'ca-${prefix}-${env}-worker'
  webApp: 'ca-${prefix}-${env}-web'
  migrateJob: 'caj-${prefix}-${env}-migrate'
  dbLoginsJob: 'caj-${prefix}-${env}-dblogins'
  apsisLoaderJob: 'caj-${prefix}-${env}-apsis-loader'
  idApsisLoader: 'id-${prefix}-${env}-apsis-loader'
  // Real-account ops runner (D-REAL-ACCOUNTS-13): the in-VNet job that creates the real accounts, and its own identity.
  opsRunnerJob: 'caj-${prefix}-${env}-ops-runner'
  idOpsRunner: 'id-${prefix}-${env}-ops-runner'
  idApi: 'id-${prefix}-${env}-api'
  idWorker: 'id-${prefix}-${env}-worker'
  idWeb: 'id-${prefix}-${env}-web'
  idMigrate: 'id-${prefix}-${env}-migrate'
  frontDoor: 'afd-${prefix}-${env}'
  frontDoorEndpoint: 'fde-${prefix}-${env}-${suffix}'
  wafPolicy: toLower(replace('waf${prefix}${env}', '-', ''))
  budget: 'budget-${prefix}-${env}'
  eventGridTopic: 'evgt-${prefix}-${env}-storage'
}

@export()
@description('Short, stable suffix for globally unique names: from the resource group id unless one is given.')
func suffixFor(explicitSuffix string, resourceGroupId string) string =>
  empty(explicitSuffix) ? take(uniqueString(resourceGroupId), 6) : explicitSuffix

@export()
@description('Key Vault secret names (docs/24 s6.4 and s13.6). The app reads them through Key Vault references.')
var secretNames = {
  jwtSigningKey: 'aron-jwt-signing-key'
  jwtKid: 'aron-jwt-kid'
  fcmServiceAccount: 'aron-fcm-service-account'
  playIntegrityServiceAccount: 'aron-play-integrity-service-account'
  dbAdminPassword: 'aron-db-admin-password'
  dbUrl: 'aron-db-url'
  dbDirectUrl: 'aron-db-direct-url'
  dbReadUrl: 'aron-db-read-url'
  webSessionSecret: 'aron-web-session-secret'
  // MFA key (F-WEB-043): seals web admins' TOTP secrets; independent of the JWT key so a key rotation locks nobody out.
  mfaKey: 'aron-mfa-key'
  // Lab grant private key (D-OWNER-MDM-02; final account only): P-256 PKCS#8 in base64, one per environment; the public half is aron-lab-grant-public.
  labGrantKey: 'aron-lab-grant-key'
  // Per-app logins (infra/scripts/db-login-secrets.sh writes these; infra/sql/runtime-logins.sql creates the logins).
  dbPwAppApi: 'aron-db-pw-app-api'
  dbPwAppWorker: 'aron-db-pw-app-worker'
  dbPwAppJobs: 'aron-db-pw-app-jobs'
  dbApiUrl: 'aron-db-api-url'
  dbApiReadUrl: 'aron-db-api-read-url'
  dbJobsDirectUrl: 'aron-db-jobs-direct-url'
  dbJobsReadUrl: 'aron-db-jobs-read-url'
  // Read-only logins on the stable dw.v_* views (V0014/V0020 privilege role bi_reader): BI tools and the nightly
  // lake export (D-INFRA-LAKE-01).
  dbPwAppBi: 'aron-db-pw-app-bi'
  dbPwLakeExport: 'aron-db-pw-lake-export'
  dbBiReadUrl: 'aron-db-bi-read-url'
  dbLakeReadUrl: 'aron-db-lake-read-url'
}

@export()
@description('Built-in role definition ids (stable GUIDs, identical in every tenant).')
var roles = {
  acrPull: '7f951dda-4ed3-4680-a7ca-43fe172d538d'
  acrPush: '8311e382-0749-4cb8-b61a-304f252e45ec'
  keyVaultSecretsUser: '4633458b-17de-408a-b874-0445c86b69e6'
  keyVaultSecretsOfficer: 'b86a8fe4-44ce-4948-aee5-eccb2c155cd7'
  storageBlobDataContributor: 'ba92f5b4-2d11-453d-a403-e96b0029c9fe'
  storageBlobDelegator: 'db58b8e5-c6ad-4a2a-8342-4190687cbf4a'
  storageQueueDataMessageProcessor: '8a0f0c08-91a1-4084-bc3d-661d67233fed'
  storageQueueDataMessageSender: 'c6a89b2d-59bc-44d0-9896-0f6e12d7b80a'
}
