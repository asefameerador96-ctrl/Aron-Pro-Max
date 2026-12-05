// Aron: stage 2 of the deploy. The ONE backend image runs in three roles (docs/24 s6.1, D24-27):
//   migrate  Container Apps job, started by the workflow BEFORE any app revision changes (Flyway, then exit)
//   api      Ktor on 8080, external ingress, reached through Front Door
//   worker   aggregation and scheduled jobs, no ingress
// plus the Next.js web app (BFF, server runtime) when its image is given, and the Front Door origins and routes.
//
// deployServices=false deploys ONLY the migrate job with the new image (the workflow runs it, waits, then deploys
// again with deployServices=true). Resources of stage 1 are referenced by name (lib/naming.bicep), never re-created.

targetScope = 'resourceGroup'

import { names, suffixFor, secretNames, roles } from 'lib/naming.bicep'

param namePrefix string = 'aron'
@description('dev = test account; final = the ONE pilot-size environment of the final account (D-OWNER-FINAL-AZURE-02); stage and prod = the dormant two-environment design (docs/30 s1).')
@allowed(['dev', 'stage', 'prod', 'final'])
param environmentName string
@description('Per-environment lab grant key pair (D-OWNER-MDM-02): the api reads the private half as ARON_LAB_GRANT_KEY from Key Vault. Off in dev (its key is made by tools/make-lab-grant-key.sh); on in stage and prod, where infra/scripts/seed-secrets.sh creates the vault secret once.')
param labGrantEnabled bool = false
@description('The ONE switch of enrolment and device management (owner instruction 2026-12-05, D-OWNER-PARK-DEVICES-01; docs/parked-enrolment-device-management.md). false = PARKED: the api and the worker get ARON_DEVICE_MGMT_ENABLED=0, the field apps sign in with username and password alone, and the enrolment, device, device-OTP and MDM routes answer 404. Off in every profile; turning it on is an owner decision made in the profile file.')
param deviceManagementEnabled bool = false
param location string = resourceGroup().location
param nameSuffix string = ''
param tags object = {}

@description('Backend image. deploy.sh passes the pushed digest (crarondevabc123.azurecr.io/aron-backend@sha256:...), so a re-pushed tag can never change what runs.')
param backendImage string
@description('The commit the image was built from (reported as `build` by /v1/health); empty = the image tag.')
param buildId string = ''
@description('Image of the migrate job; empty = backendImage. A rollback keeps the job on the newest image (deploy.sh).')
param migrateImage string = ''
@description('Web image; empty = no web app yet (web/ does not exist).')
param webImage string = ''
param deployServices bool = true
@description('Client image for the dblogins job (psql 16), imported into the registry by deploy.sh; empty = no job.')
param psqlImage string = ''
@description('Dev only (ARON_DEV_SEED=true): the dblogins job also references aron-dev-seed-password, so deploy.sh can run the dev seed image (db/seed) through it. Never true in stage or prod.')
param devSeed bool = false
@description('api and worker connect as their own least-privilege logins (app_api, app_jobs) instead of the server admin; needs psqlImage (the dblogins job creates the logins). The migrate job always uses the admin login.')
param dbPerAppLogins bool = false
@description('api revisions: Single (dev: the new revision takes all traffic once ready) or Multiple (stage and prod, docs/30 s3: the previous revision stays active at 0 % so deploy.sh can put traffic back on it when the health gate fails).')
@allowed(['Single', 'Multiple'])
param apiRevisionsMode string = 'Single'
@description('Must match the infra deployment: Front Door reaches the apps over Private Link.')
param frontDoorPrivateLink bool
@description('Must match the infra deployment (deployFrontDoor). false (TEST profile): clients use the api Container Apps address.')
param frontDoorEnabled bool = true

// Connection pools per replica (ARON_DB_POOL_MAX / ARON_DB_READ_POOL_MAX). A Burstable server allows about 35 client
// connections, so the TEST profile keeps them small; replicas x (pool + read pool) must stay below the server limit.
param apiDbPoolMax int = 10
param apiDbReadPoolMax int = 10
param workerDbPoolMax int = 10
param workerDbReadPoolMax int = 10

// api sizing (docs/18 s2.5 and s3.4)
param apiCpu string = '1.0'
param apiMemory string = '2Gi'
param apiMinReplicas int
param apiMaxReplicas int
@description('Concurrent requests per replica before the HTTP rule adds a replica.')
param apiConcurrentRequests int = 50
@description('Pre-scale replicas for the morning download and evening upload storms (Asia/Dhaka); 0 = no cron rule.')
param apiPrescaleReplicas int = 0
@description('Readiness probe path; the contract has /v1/health/ready (database check).')
param apiReadinessPath string = '/v1/health/ready'
// Device enrolment (N-031, backend AttestationTrust): SHA-256 fingerprints of the Android key-attestation root
// certificates. Public data; source URL and retrieval date in infra/params/attestation-roots.json.
param attestationRootsSha256 array = loadJsonContent('params/attestation-roots.json').sha256

// Apsis history loader (D-OWNER-APSIS-DUMP-01; the loader code is the apsis-migration lane's). Empty image = no loader and no
// identity (every profile today). Final account only: the job needs the private database and the dump landing account's
// private endpoint (docs/requests/apsis-dump-landing.md).
@description('Image of the Apsis loader job, built by the apsis-migration lane and pushed to the registry; empty = no loader.')
param apsisLoaderImage string = ''
@description('Key Vault secret holding the loader\'s OWN least-privilege database URL (the apsis_loader login, db-lane work). Empty = no loader, even with an image: the loader is never shipped on the admin database URL.')
param apsisLoaderDbSecretName string = ''
@description('Blob URL of the apsis-dump container (dumpContainerUrl output of the owner-deployed landing template); a locator, not a secret.')
param apsisDumpContainerUrl string = ''
@description('Blob URL of the apsis-reports container (reportsContainerUrl output of the landing template).')
param apsisReportsContainerUrl string = ''

// Real-account ops runner (D-REAL-ACCOUNTS-13, docs/runbooks/real-accounts-final.md): the in-VNet job that creates the first
// SUPERADMIN, loads the master data and the roster and issues first-time passwords. Off everywhere by default; it can exist
// only in the environment named `final`. The two containers live in the owner-deployed landing account (infra/ops-landing.bicep).
@description('Creates the ops-runner job and its identity. Only honoured when environmentName is final.')
param opsRunnerEnabled bool = false
@description('Key Vault secret holding the database URL of the ops runner. Empty = the migration login (aron-db-direct-url): accepted for the one-time run by D-REAL-ACCOUNTS-14 until a dedicated login exists; name its secret here then.')
param opsRunnerDbSecretName string = ''
@description('Blob URL of the ops-input container (inputContainerUrl output of infra/ops-landing.bicep); a locator, not a secret. Empty until the landing account exists: a run then fails before it touches anything.')
param opsInputContainerUrl string = ''
@description('Blob URL of the ops-output container (outputContainerUrl output of infra/ops-landing.bicep).')
param opsOutputContainerUrl string = ''

// worker sizing
param workerCpu string = '1.0'
param workerMemory string = '2Gi'
param workerMinReplicas int
param workerMaxReplicas int

// web sizing
param webCpu string = '0.5'
param webMemory string = '1Gi'
param webMinReplicas int
param webMaxReplicas int

var suffix = suffixFor(nameSuffix, resourceGroup().id)
var n = names(namePrefix, environmentName, suffix)
var allTags = union({ project: 'aron', environment: environmentName, owner: 'aktcl', 'managed-by': 'bicep' }, tags)
var privateLink = frontDoorPrivateLink

resource env 'Microsoft.App/managedEnvironments@2025-07-01' existing = { name: n.containerEnv }
resource acr 'Microsoft.ContainerRegistry/registries@2023-07-01' existing = { name: n.registry }
resource kv 'Microsoft.KeyVault/vaults@2024-11-01' existing = { name: n.keyVault }
resource st 'Microsoft.Storage/storageAccounts@2024-01-01' existing = { name: n.storage }
resource appi 'Microsoft.Insights/components@2020-02-02' existing = { name: n.appInsights }
// Conditional: an unconditional `existing` node is read at deployment time and fails when there is no Front Door.
resource fd 'Microsoft.Cdn/profiles@2024-09-01' existing = if (frontDoorEnabled) { name: n.frontDoor }
resource fdEndpoint 'Microsoft.Cdn/profiles/afdEndpoints@2024-09-01' existing = if (frontDoorEnabled) {
  parent: fd
  name: n.frontDoorEndpoint
}
resource idApi 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = { name: n.idApi }
resource idWorker 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = { name: n.idWorker }
resource idMigrate 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = { name: n.idMigrate }
resource idWeb 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = { name: n.idWeb }

// Never in dev (the dump may enter only the final account): environmentName must not be dev, whatever the parameters say.
// A NON-EMPTY name even when the loader is off: ARM validates the id of a conditional `existing` reference, and an empty name segment
// would break every dev deploy (D-FINAL-INFRA-13). The placeholder is never read: the resources are under a false condition.
var apsisSecretName = empty(apsisLoaderDbSecretName) ? 'apsis-loader-unused' : apsisLoaderDbSecretName
var apsisLoaderEnabled = environmentName != 'dev' && !empty(apsisLoaderImage) && !empty(apsisLoaderDbSecretName)
var kvSecretUrl = '${kv.properties.vaultUri}secrets/'
// Which Key Vault secret each app's database URLs come from (docs/requests/db-runtime-roles.md).
var perApp = dbPerAppLogins && !empty(psqlImage)
var apiDbUrlSecret = perApp ? secretNames.dbApiUrl : secretNames.dbUrl
var apiDbReadUrlSecret = perApp ? secretNames.dbApiReadUrl : secretNames.dbReadUrl
var workerDbUrlSecret = perApp ? secretNames.dbJobsDirectUrl : secretNames.dbDirectUrl
var workerDbReadUrlSecret = perApp ? secretNames.dbJobsReadUrl : secretNames.dbReadUrl
// The nightly lake export (action row 8) reads as lake_export (dw.v_* only). Without the per-app logins that login
// does not exist, so the variable is absent and the export must not run (never as the admin login).
var workerLakeSecrets = perApp ? [kvSecret('db-lake-url', secretNames.dbLakeReadUrl, kvSecretUrl, idWorker.id)] : []
var workerLakeDbEnv = perApp ? [{ name: 'ARON_LAKE_DB_URL', secretRef: 'db-lake-url' }] : []

func kvSecret(name string, secret string, baseUrl string, identityId string) object => {
  name: name
  keyVaultUrl: '${baseUrl}${secret}'
  identity: identityId
}

// Environment shared by every backend role (docs/24 s6.4). Role-specific variables are appended per container.
// The commit (deploy.sh passes it with the digest); the API reports it in /v1/health as `build`. deploy.sh reads it
// back from ARON_BUILD for its ordering guard.
var build = empty(buildId) ? last(split(backendImage, ':')) : buildId

// The backend knows only two server environments, dev and prod (Settings.kt; any other value stops every replica at
// start-up, and MigrationPreflight treats everything but the raw value `dev` as a final environment). Stage is
// prod-shaped by design (docs/30 s1), so it runs with prod semantics; resource names keep the real environment name.
var serverEnv = environmentName == 'dev' ? 'dev' : 'prod'

var commonEnv = [
  { name: 'ARON_ENV', value: serverEnv }
  // Enrolment and device management: parked unless the profile turns the switch on (Settings.deviceManagement reads exactly `1` as on).
  { name: 'ARON_DEVICE_MGMT_ENABLED', value: deviceManagementEnabled ? '1' : '0' }
  // The real environment name (dev, stage, prod, final): the server ignores it today (it knows dev and prod only); it makes a replica's
  // environment readable in `az containerapp show` and is there for the backend to echo in /v1/health and logs (D-FINAL-INFRA-19).
  { name: 'ARON_ENV_NAME', value: environmentName }
  { name: 'ARON_BUILD', value: build }
  { name: 'ARON_BLOB_ACCOUNT', value: st.name }
  { name: 'ARON_BLOB_CONTAINER_MEDIA', value: 'media' }
  { name: 'ARON_BLOB_CONTAINER_BUNDLES', value: 'bundles' }
  { name: 'ARON_BLOB_CONTAINER_EXPORTS', value: 'exports' }
  { name: 'ARON_MEDIA_EVENTS_QUEUE', value: 'media-events' }
  { name: 'ARON_FRONT_DOOR_ID', value: frontDoorEnabled ? fd!.properties.frontDoorId : '' }
  { name: 'APPLICATIONINSIGHTS_CONNECTION_STRING', value: appi.properties.ConnectionString }
]

// The public https base URL of the api (device enrolment challenges carry it): Front Door when there is one, else the
// api's own address in the Container Apps environment (no self-reference: built from the environment's default domain).
var publicApiUrl = frontDoorEnabled ? 'https://${fdEndpoint!.properties.hostName}' : 'https://${n.apiApp}.${env.properties.defaultDomain}'

// Token signing key: api replicas only (AUD-SEC-07, docs/requests/infra-worker-no-signing-key.md); the worker never
// signs or verifies tokens and starts without it.
var jwtSecretRefs = [
  { name: 'ARON_JWT_SIGNING_KEY', secretRef: 'jwt-signing-key' }
  { name: 'ARON_JWT_KID', secretRef: 'jwt-kid' }
]
// API only (N-027, docs/requests/backend-core-play-integrity-secret.md): Play Integrity decode account. The seeded
// placeholder is one space, which the API reads as absent and then decodes with the FCM account (same Google project).
var apiOnlySecretRefs = concat([
  { name: 'ARON_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON', secretRef: 'play-integrity-service-account' }
  // ARON_MFA_KEY_PREVIOUS is wired only during a real rotation (docs/runbooks/rotate-mfa-key.md): the API refuses a blank value.
  { name: 'ARON_MFA_KEY', secretRef: 'mfa-key' }
], labGrantEnabled ? [{ name: 'ARON_LAB_GRANT_KEY', secretRef: 'lab-grant-key' }] : [])
// Final account only: the api signs per-device lab grants with this key; one key per environment, so a test server can
// never sign a grant a production phone honours (docs/reviews/android-integrity-slice3-2026-11-18.md).
var labGrantSecrets = labGrantEnabled ? [kvSecret('lab-grant-key', secretNames.labGrantKey, kvSecretUrl, idApi.id)] : []
var appSecretRefs = [
  { name: 'ARON_FCM_SERVICE_ACCOUNT_JSON', secretRef: 'fcm-service-account' }
  { name: 'ARON_DB_READ_URL', secretRef: 'db-read-url' }
]

// ---------------------------------------------------------------------------------------------------- migrate job
resource migrate 'Microsoft.App/jobs@2025-07-01' = {
  name: n.migrateJob
  location: location
  tags: allTags
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idMigrate.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Manual'
      replicaTimeout: 1800
      replicaRetryLimit: 0
      manualTriggerConfig: { parallelism: 1, replicaCompletionCount: 1 }
      registries: [{ server: acr.properties.loginServer, identity: idMigrate.id }]
      secrets: [kvSecret('db-direct-url', secretNames.dbDirectUrl, kvSecretUrl, idMigrate.id)]
    }
    template: {
      containers: [
        {
          name: 'migrate'
          image: empty(migrateImage) ? backendImage : migrateImage
          resources: { cpu: json('0.5'), memory: '1Gi' }
          env: [
            { name: 'ARON_ROLE', value: 'migrate' }
            { name: 'ARON_ENV', value: serverEnv }
            { name: 'ARON_ENV_NAME', value: environmentName }
            { name: 'ARON_BUILD', value: build }
            // Flyway takes a session-level advisory lock, so it connects directly (5432), not through PgBouncer.
            { name: 'ARON_DB_URL', secretRef: 'db-direct-url' }
            { name: 'APPLICATIONINSIGHTS_CONNECTION_STRING', value: appi.properties.ConnectionString }
            { name: 'APPLICATIONINSIGHTS_ROLE_NAME', value: 'aron-migrate' }
            { name: 'AZURE_CLIENT_ID', value: idMigrate.properties.clientId }
          ]
        }
      ]
    }
  }
}

// ------------------------------------------------------------------------------------------------------- dblogins
// Creates or repairs the per-app logins (infra/sql/runtime-logins.sql, embedded at build time) as the admin login,
// inside the VNet. deploy.sh starts it after the migrations and before the apps; idempotent.
resource dblogins 'Microsoft.App/jobs@2025-07-01' = if (!empty(psqlImage)) {
  name: n.dbLoginsJob
  location: location
  tags: allTags
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idMigrate.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Manual'
      replicaTimeout: 300
      replicaRetryLimit: 0
      manualTriggerConfig: { parallelism: 1, replicaCompletionCount: 1 }
      registries: [{ server: acr.properties.loginServer, identity: idMigrate.id }]
      secrets: concat([
        kvSecret('db-direct-url', secretNames.dbDirectUrl, kvSecretUrl, idMigrate.id)
        kvSecret('pw-app-api', secretNames.dbPwAppApi, kvSecretUrl, idMigrate.id)
        kvSecret('pw-app-worker', secretNames.dbPwAppWorker, kvSecretUrl, idMigrate.id)
        kvSecret('pw-app-jobs', secretNames.dbPwAppJobs, kvSecretUrl, idMigrate.id)
        kvSecret('pw-app-bi', secretNames.dbPwAppBi, kvSecretUrl, idMigrate.id)
        kvSecret('pw-lake-export', secretNames.dbPwLakeExport, kvSecretUrl, idMigrate.id)
        // The SQL itself (not a secret): mounted as a file. As a 7 KB env value the replica was never created
        // ("No replicas found for execution"), while the same job with only the image and the four Key Vault refs
        // ran (deploy run 37659152959, probes A and B).
        // Checked-in SQL with no credentials (passwords arrive by \getenv from the Key Vault refs above), so not secure.
        #disable-next-line use-secure-value-for-secure-inputs
        { name: 'logins-sql', value: loadTextContent('sql/runtime-logins.sql') }
      ], devSeed ? [kvSecret('seed-pw', 'aron-dev-seed-password', kvSecretUrl, idMigrate.id)] : [])
    }
    template: {
      // Only the SQL file is projected (an empty secrets list would mount every secret, the database URL included).
      volumes: [{ name: 'sql', storageType: 'Secret', secrets: [{ secretRef: 'logins-sql', path: 'runtime-logins.sql' }] }]
      containers: [
        {
          name: 'dblogins'
          image: psqlImage
          resources: { cpu: json('0.25'), memory: '0.5Gi' }
          // The JDBC URL minus its "jdbc:" prefix is a libpq URI (host, port, sslmode, user, password parameters).
          command: ['/bin/sh', '-c', 'exec psql "\${ARON_DB_URL#jdbc:}" -X -q -f /sql/runtime-logins.sql']
          volumeMounts: [{ volumeName: 'sql', mountPath: '/sql' }]
          env: [
            { name: 'ARON_DB_URL', secretRef: 'db-direct-url' }
            { name: 'ARON_PW_APP_API', secretRef: 'pw-app-api' }
            { name: 'ARON_PW_APP_WORKER', secretRef: 'pw-app-worker' }
            { name: 'ARON_PW_APP_JOBS', secretRef: 'pw-app-jobs' }
            { name: 'ARON_PW_APP_BI', secretRef: 'pw-app-bi' }
            { name: 'ARON_PW_LAKE_EXPORT', secretRef: 'pw-lake-export' }
          ]
        }
      ]
    }
  }
}

// ------------------------------------------------------------------------------------------------------ apsis loader
// A run-to-completion job in the VNet (the only way to reach the private database and, through snet-pe, the landing account).
// Its OWN managed identity: AcrPull and Key Vault Secrets User here; Storage Blob Data Reader on apsis-dump and Contributor on
// apsis-reports are granted by the owner on the landing account (loaderPrincipalIds of the landing template, output
// apsisLoaderPrincipalId below). No secret is stored in the job: the database URL is a Key Vault reference and the dump is
// read with the identity's Entra token. Manual trigger only, scale to zero by nature (it exists only while a run runs).
// Logs: the loader prints counts and checksums only (its contract); nothing here turns verbose logging on.
resource idApsis 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = if (apsisLoaderEnabled) {
  name: n.idApsisLoader
  location: location
  tags: allTags
}

resource apsisAcrPull 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (apsisLoaderEnabled) {
  name: guid(acr.id, n.idApsisLoader, roles.acrPull)
  scope: acr
  properties: {
    principalId: idApsis!.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.acrPull)
  }
}

// Key Vault access scoped to the loader's ONE secret, not the whole vault.
resource apsisSecret 'Microsoft.KeyVault/vaults/secrets@2024-11-01' existing = if (apsisLoaderEnabled) {
  parent: kv
  name: apsisSecretName
}

resource apsisKvRead 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (apsisLoaderEnabled) {
  name: guid(kv.id, n.idApsisLoader, apsisSecretName, roles.keyVaultSecretsUser)
  scope: apsisSecret
  properties: {
    principalId: idApsis!.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.keyVaultSecretsUser)
  }
}

resource apsisLoader 'Microsoft.App/jobs@2025-07-01' = if (apsisLoaderEnabled) {
  name: n.apsisLoaderJob
  location: location
  tags: allTags
  dependsOn: [apsisAcrPull, apsisKvRead]
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idApsis!.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Manual'
      // A 52.5 GB load is hours (docs/status/apsis-migration.md: plan a 12-hour window); a stuck run must still end.
      replicaTimeout: 43200
      replicaRetryLimit: 0
      manualTriggerConfig: { parallelism: 1, replicaCompletionCount: 1 }
      registries: [{ server: acr.properties.loginServer, identity: idApsis!.id }]
      secrets: [kvSecret('db-direct-url', apsisSecretName, kvSecretUrl, idApsis!.id)]
    }
    template: {
      containers: [
        {
          name: 'apsis-loader'
          image: apsisLoaderImage
          resources: { cpu: json('2.0'), memory: '4Gi' }
          env: [
            { name: 'ARON_ENV', value: serverEnv }
            { name: 'ARON_ENV_NAME', value: environmentName }
            { name: 'ARON_DB_URL', secretRef: 'db-direct-url' }
            { name: 'ARON_APSIS_DUMP_URL', value: apsisDumpContainerUrl }
            { name: 'ARON_APSIS_REPORTS_URL', value: apsisReportsContainerUrl }
            // Which identity AzureCredential / AzCopy MSI must use (the job has exactly one, but the client id is explicit).
            { name: 'AZURE_CLIENT_ID', value: idApsis!.properties.clientId }
          ]
        }
      ]
    }
  }
}

// ------------------------------------------------------------------------------------------------------ ops runner
// The real-account commands (backend OpsRunner; docs/reference/real-accounts.md s5) as a run-to-completion job in the VNet: the
// only place that reaches the private database. Started by .github/workflows/ops-run.yml (infra/scripts/ops-run.sh), which
// overrides ONLY the ARON_OPS_* run values of one execution. As deployed the job is inert: ARON_OPS_COMMAND=none exits 2.
//   - its OWN identity: AcrPull, Key Vault Secrets User on ONE secret (the database URL), and, granted by the owner on the
//     landing account, Reader on ops-input and Contributor on ops-output. Nothing else;
//   - no Application Insights: JAVA_TOOL_OPTIONS is restated WITHOUT the agent the image attaches by default, and there is no
//     connection string, so nothing of a run is sent to telemetry;
//   - the target is stated here in plain values (ARON_OPS_EXPECT_ENV, ARON_OPS_EXPECT_DB_HOST from the server resource) and
//     compared by the runner with ARON_ENV and the host inside the Key Vault URL: two different sources, not a self-check.
var opsRunnerOn = environmentName == 'final' && opsRunnerEnabled
var opsSecretName = empty(opsRunnerDbSecretName) ? secretNames.dbDirectUrl : opsRunnerDbSecretName
// The start command of the job. infra/scripts/image-smoke.sh runs exactly this (plus --self-check) and ops-run.sh refuses a
// job whose command differs (infra/tests/check_infra.py compares the three).
var opsRunnerCommand = ['java', '-Djava.io.tmpdir=/tmp/aron-ops/tmp', '-cp', '/opt/aron/app/lib/*', 'com.aktcl.aron.backend.app.OpsRunnerKt']

resource pg 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' existing = if (opsRunnerOn) { name: n.postgres }

// The pack pictures the `packshot-load` command writes (D-PACKSHOT-OPS-01): the job's identity may write the ONE media container, no more (not the account).
resource stBlobs 'Microsoft.Storage/storageAccounts/blobServices@2024-01-01' existing = if (opsRunnerOn) {
  parent: st
  name: 'default'
}
resource stMedia 'Microsoft.Storage/storageAccounts/blobServices/containers@2024-01-01' existing = if (opsRunnerOn) {
  parent: stBlobs
  name: 'media'
}
resource opsMediaWrite 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (opsRunnerOn) {
  name: guid(stMedia.id, n.idOpsRunner, roles.storageBlobDataContributor)
  scope: stMedia
  properties: {
    principalId: idOps!.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.storageBlobDataContributor)
  }
}

resource idOps 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = if (opsRunnerOn) {
  name: n.idOpsRunner
  location: location
  tags: allTags
}

resource opsAcrPull 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (opsRunnerOn) {
  name: guid(acr.id, n.idOpsRunner, roles.acrPull)
  scope: acr
  properties: {
    principalId: idOps!.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.acrPull)
  }
}

// Key Vault access scoped to the ONE secret, not the vault.
resource opsSecret 'Microsoft.KeyVault/vaults/secrets@2024-11-01' existing = if (opsRunnerOn) {
  parent: kv
  name: opsSecretName
}

resource opsKvRead 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (opsRunnerOn) {
  name: guid(kv.id, n.idOpsRunner, opsSecretName, roles.keyVaultSecretsUser)
  scope: opsSecret
  properties: {
    principalId: idOps!.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', roles.keyVaultSecretsUser)
  }
}

resource opsRunner 'Microsoft.App/jobs@2025-07-01' = if (opsRunnerOn) {
  name: n.opsRunnerJob
  location: location
  tags: allTags
  dependsOn: [opsAcrPull, opsKvRead, opsMediaWrite]
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idOps!.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Manual'
      // The master load of about 740,000 rows is the long one; a stuck run must still end.
      replicaTimeout: 7200
      // Never retried: an apply runs once (a second start is a new, separately approved run).
      replicaRetryLimit: 0
      manualTriggerConfig: { parallelism: 1, replicaCompletionCount: 1 }
      registries: [{ server: acr.properties.loginServer, identity: idOps!.id }]
      secrets: [kvSecret('db-direct-url', opsSecretName, kvSecretUrl, idOps!.id)]
    }
    template: {
      containers: [
        {
          name: 'ops-runner'
          image: backendImage
          command: opsRunnerCommand
          resources: { cpu: json('2.0'), memory: '4Gi' }
          env: [
            // Replaces the image's value, which attaches the Application Insights agent.
            { name: 'JAVA_TOOL_OPTIONS', value: '-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError' }
            // Never the api role (it would demand the token signing key); the runner loads its settings as migrate.
            { name: 'ARON_ROLE', value: 'migrate' }
            { name: 'ARON_ENV', value: serverEnv }
            { name: 'ARON_ENV_NAME', value: environmentName }
            { name: 'ARON_BUILD', value: build }
            { name: 'ARON_DB_URL', secretRef: 'db-direct-url' }
            { name: 'ARON_OPS_EXPECT_ENV', value: serverEnv }
            { name: 'ARON_OPS_EXPECT_DB_HOST', value: pg!.properties.fullyQualifiedDomainName }
            { name: 'ARON_OPS_INPUT_URL', value: opsInputContainerUrl }
            { name: 'ARON_OPS_OUTPUT_URL', value: opsOutputContainerUrl }
            // The media container of the API's storage account, where `packshot-load` writes the pack pictures (the same two variables the API reads).
            { name: 'ARON_BLOB_ACCOUNT', value: st.name }
            { name: 'ARON_BLOB_CONTAINER_MEDIA', value: 'media' }
            // Scratch space of one execution (the downloaded input, the files before upload): the container's own ephemeral disk,
            // gone with the replica. Not a mounted volume: an execution started with a container override keeps only what the
            // override restates, and /tmp is writable by the image's user 10001 (the image smoke proves it; D-REAL-ACCOUNTS-17).
            { name: 'ARON_OPS_WORK_DIR', value: '/tmp/aron-ops' }
            // Inert as deployed: the runner refuses `none` with exit code 2. A run sets these per execution.
            { name: 'ARON_OPS_COMMAND', value: 'none' }
            { name: 'ARON_OPS_MODE', value: 'dry-run' }
            { name: 'AZURE_CLIENT_ID', value: idOps!.properties.clientId }
          ]
        }
      ]
    }
  }
}

// ------------------------------------------------------------------------------------------------------------ api
var prescaleRules = apiPrescaleReplicas > 0 ? [
  {
    name: 'prescale-morning'
    custom: {
      type: 'cron'
      metadata: { timezone: 'Asia/Dhaka', start: '15 6 * * *', end: '0 10 * * *', desiredReplicas: string(apiPrescaleReplicas) }
    }
  }
  {
    name: 'prescale-evening'
    custom: {
      type: 'cron'
      metadata: { timezone: 'Asia/Dhaka', start: '45 16 * * *', end: '0 20 * * *', desiredReplicas: string(apiPrescaleReplicas) }
    }
  }
] : []

resource api 'Microsoft.App/containerApps@2025-07-01' = if (deployServices) {
  name: n.apiApp
  location: location
  tags: allTags
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idApi.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: apiRevisionsMode
      maxInactiveRevisions: 5
      ingress: {
        external: true
        targetPort: 8080
        transport: 'http'
        allowInsecure: false
        traffic: [{ latestRevision: true, weight: 100 }]
      }
      registries: [{ server: acr.properties.loginServer, identity: idApi.id }]
      secrets: concat([
        kvSecret('db-url', apiDbUrlSecret, kvSecretUrl, idApi.id)
        kvSecret('db-read-url', apiDbReadUrlSecret, kvSecretUrl, idApi.id)
        kvSecret('jwt-signing-key', secretNames.jwtSigningKey, kvSecretUrl, idApi.id)
        kvSecret('jwt-kid', secretNames.jwtKid, kvSecretUrl, idApi.id)
        kvSecret('fcm-service-account', secretNames.fcmServiceAccount, kvSecretUrl, idApi.id)
        kvSecret('play-integrity-service-account', secretNames.playIntegrityServiceAccount, kvSecretUrl, idApi.id)
        kvSecret('mfa-key', secretNames.mfaKey, kvSecretUrl, idApi.id)
      ], labGrantSecrets)
    }
    template: {
      containers: [
        {
          name: 'api'
          image: backendImage
          resources: { cpu: json(apiCpu), memory: apiMemory }
          env: concat(commonEnv, jwtSecretRefs, appSecretRefs, apiOnlySecretRefs, [
            { name: 'ARON_ROLE', value: 'api' }
            { name: 'PORT', value: '8080' }
            { name: 'ARON_PUBLIC_API_URL', value: publicApiUrl }
            { name: 'ARON_ATTESTATION_ROOTS', value: join(attestationRootsSha256, ',') }
            { name: 'ARON_DB_URL', secretRef: 'db-url' }
            { name: 'ARON_DB_POOL_MAX', value: string(apiDbPoolMax) }
            { name: 'ARON_DB_READ_POOL_MAX', value: string(apiDbReadPoolMax) }
            { name: 'APPLICATIONINSIGHTS_ROLE_NAME', value: 'aron-api' }
            { name: 'AZURE_CLIENT_ID', value: idApi.properties.clientId }
          ])
          probes: [
            {
              type: 'Startup'
              httpGet: { path: '/v1/health', port: 8080 }
              initialDelaySeconds: 5
              periodSeconds: 5
              failureThreshold: 30
            }
            {
              // Liveness checks the process only, so a database failover never restarts every replica.
              type: 'Liveness'
              httpGet: { path: '/v1/health', port: 8080 }
              periodSeconds: 10
              failureThreshold: 3
            }
            {
              type: 'Readiness'
              httpGet: { path: apiReadinessPath, port: 8080 }
              periodSeconds: 10
              failureThreshold: 3
            }
          ]
        }
      ]
      scale: {
        minReplicas: apiMinReplicas
        maxReplicas: apiMaxReplicas
        rules: concat([
          {
            name: 'http'
            http: { metadata: { concurrentRequests: string(apiConcurrentRequests) } }
          }
        ], prescaleRules)
      }
    }
  }
  dependsOn: [migrate]
}

// --------------------------------------------------------------------------------------------------------- worker
resource worker 'Microsoft.App/containerApps@2025-07-01' = if (deployServices) {
  name: n.workerApp
  location: location
  tags: allTags
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idWorker.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      maxInactiveRevisions: 5
      registries: [{ server: acr.properties.loginServer, identity: idWorker.id }]
      secrets: concat([
        kvSecret('db-direct-url', workerDbUrlSecret, kvSecretUrl, idWorker.id)
        kvSecret('db-read-url', workerDbReadUrlSecret, kvSecretUrl, idWorker.id)
        kvSecret('fcm-service-account', secretNames.fcmServiceAccount, kvSecretUrl, idWorker.id)
      ], workerLakeSecrets)
    }
    template: {
      containers: [
        {
          name: 'worker'
          image: backendImage
          resources: { cpu: json(workerCpu), memory: workerMemory }
          env: concat(commonEnv, appSecretRefs, workerLakeDbEnv, [
            { name: 'ARON_ROLE', value: 'worker' }
            // Data lake (modules/lake.bicep): written with this app's identity (Storage Blob Data Contributor there).
            { name: 'ARON_LAKE_ACCOUNT', value: n.lakeStorage }
            { name: 'ARON_LAKE_CONTAINER', value: 'lake' }
            // Run-once jobs take PostgreSQL advisory locks; session locks need a direct connection, not PgBouncer.
            { name: 'ARON_DB_URL', secretRef: 'db-direct-url' }
            { name: 'ARON_DB_POOL_MAX', value: string(workerDbPoolMax) }
            { name: 'ARON_DB_READ_POOL_MAX', value: string(workerDbReadPoolMax) }
            { name: 'APPLICATIONINSIGHTS_ROLE_NAME', value: 'aron-worker' }
            { name: 'AZURE_CLIENT_ID', value: idWorker.properties.clientId }
          ])
        }
      ]
      scale: {
        minReplicas: workerMinReplicas
        maxReplicas: workerMaxReplicas
      }
    }
  }
  dependsOn: [migrate]
}

// ------------------------------------------------------------------------------------------------------------ web
var deployWeb = deployServices && !empty(webImage)

// The one public address of the API: Front Door, or the api app itself when there is no Front Door (TEST profile).
var apiHost = frontDoorEnabled ? fdEndpoint!.properties.hostName : (deployServices ? api!.properties.configuration.ingress.fqdn : '')

resource web 'Microsoft.App/containerApps@2025-07-01' = if (deployWeb) {
  name: n.webApp
  location: location
  tags: allTags
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${idWeb.id}': {} } }
  properties: {
    environmentId: env.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      maxInactiveRevisions: 5
      ingress: {
        external: true
        targetPort: 3000
        transport: 'http'
        allowInsecure: false
        traffic: [{ latestRevision: true, weight: 100 }]
      }
      registries: [{ server: acr.properties.loginServer, identity: idWeb.id }]
      secrets: [kvSecret('session-secret', secretNames.webSessionSecret, kvSecretUrl, idWeb.id)]
    }
    template: {
      containers: [
        {
          name: 'web'
          image: webImage
          resources: { cpu: json(webCpu), memory: webMemory }
          env: [
            { name: 'NODE_ENV', value: 'production' }
            { name: 'PORT', value: '3000' }
            { name: 'HOSTNAME', value: '0.0.0.0' }
            { name: 'ARON_ENV', value: serverEnv }
            { name: 'ARON_ENV_NAME', value: environmentName }
            // The BFF calls the API on the same public address as every other client (Front Door when there is one).
            { name: 'ARON_API_BASE_URL', value: 'https://${apiHost}' }
            // Seals the BFF session cookies; the web server refuses to start in production without it.
            { name: 'ARON_SESSION_SECRET', secretRef: 'session-secret' }
            // The storage origin the browser PUTs uploads to (web CSP connect-src; docs/requests/web-admin-asset-upload-csp.md).
            { name: 'ARON_BLOB_ORIGIN', value: 'https://${st.name}.blob.${environment().suffixes.storage}' }
            { name: 'APPLICATIONINSIGHTS_CONNECTION_STRING', value: appi.properties.ConnectionString }
          ]
        }
      ]
      scale: {
        minReplicas: webMinReplicas
        maxReplicas: webMaxReplicas
        rules: [{ name: 'http', http: { metadata: { concurrentRequests: '50' } } }]
      }
    }
  }
}

// ---------------------------------------------------------------------------------------------------- Front Door
func origin(host string, privateLink bool, envId string, location string) object => union({
  hostName: host
  originHostHeader: host
  httpPort: 80
  httpsPort: 443
  priority: 1
  weight: 1000
  enabledState: 'Enabled'
  enforceCertificateNameCheck: true
}, privateLink ? {
  sharedPrivateLinkResource: {
    privateLink: { id: envId }
    groupId: 'managedEnvironments'
    privateLinkLocation: location
    requestMessage: 'aron-frontdoor'
  }
} : {})

resource ogApi 'Microsoft.Cdn/profiles/originGroups@2024-09-01' = if (deployServices && frontDoorEnabled) {
  parent: fd
  name: 'og-api'
  properties: {
    loadBalancingSettings: { sampleSize: 4, successfulSamplesRequired: 3, additionalLatencyInMilliseconds: 50 }
    healthProbeSettings: { probePath: '/v1/health', probeRequestType: 'HEAD', probeProtocol: 'Https', probeIntervalInSeconds: 60 }
    sessionAffinityState: 'Disabled'
  }
}

resource originApi 'Microsoft.Cdn/profiles/originGroups/origins@2024-09-01' = if (deployServices && frontDoorEnabled) {
  parent: ogApi
  name: 'api'
  properties: origin(api!.properties.configuration.ingress.fqdn, privateLink, env.id, location)
}

resource routeApi 'Microsoft.Cdn/profiles/afdEndpoints/routes@2024-09-01' = if (deployServices && frontDoorEnabled) {
  parent: fdEndpoint
  name: 'rt-api'
  dependsOn: [originApi]
  properties: {
    originGroup: { id: ogApi.id }
    patternsToMatch: ['/v1/*', '/v1']
    supportedProtocols: ['Http', 'Https']
    httpsRedirect: 'Enabled'
    forwardingProtocol: 'HttpsOnly'
    linkToDefaultDomain: 'Enabled'
    enabledState: 'Enabled'
    // No caching: every /v1 answer is per user or per device (bundle, batch); never cache it at the edge.
  }
}

resource ogWeb 'Microsoft.Cdn/profiles/originGroups@2024-09-01' = if (deployWeb && frontDoorEnabled) {
  parent: fd
  name: 'og-web'
  properties: {
    loadBalancingSettings: { sampleSize: 4, successfulSamplesRequired: 3, additionalLatencyInMilliseconds: 50 }
    healthProbeSettings: { probePath: '/', probeRequestType: 'HEAD', probeProtocol: 'Https', probeIntervalInSeconds: 100 }
    sessionAffinityState: 'Disabled'
  }
}

resource originWeb 'Microsoft.Cdn/profiles/originGroups/origins@2024-09-01' = if (deployWeb && frontDoorEnabled) {
  parent: ogWeb
  name: 'web'
  properties: origin(web!.properties.configuration.ingress.fqdn, privateLink, env.id, location)
}

resource routeWeb 'Microsoft.Cdn/profiles/afdEndpoints/routes@2024-09-01' = if (deployWeb && frontDoorEnabled) {
  parent: fdEndpoint
  name: 'rt-web'
  dependsOn: [originWeb, routeApi]
  properties: {
    originGroup: { id: ogWeb.id }
    patternsToMatch: ['/*']
    supportedProtocols: ['Http', 'Https']
    httpsRedirect: 'Enabled'
    forwardingProtocol: 'HttpsOnly'
    linkToDefaultDomain: 'Enabled'
    enabledState: 'Enabled'
  }
}

// ------------------------------------------------------------------------------------------------- app alerts
// AUD-REL-04: the cheap platform-metric alerts (no application metrics), here because the apps exist only after this
// stage. Each description names the owner and the runbook (docs/18 s7.6). Metric alerts cost cents a month each.
resource actionGroup 'Microsoft.Insights/actionGroups@2023-01-01' existing = { name: n.actionGroup }

var appAlerts = concat([
  {
    name: 'api-5xx'
    app: n.apiApp
    metric: 'Requests'
    aggregation: 'Total'
    operator: 'GreaterThan'
    threshold: 10
    window: 'PT5M'
    severity: 1
    dimensions: [{ name: 'statusCodeCategory', operator: 'Include', values: ['5xx'] }]
    description: 'api answered more than 10 5xx in 5 minutes. Owner: infra lane (backend for the cause). Runbook: RB-01 (docs/runbooks/rollback-bad-deploy.md).'
  }
], flatten(map([{ key: 'api', app: n.apiApp, sev: 1, min: apiMinReplicas }, { key: 'worker', app: n.workerApp, sev: 2, min: workerMinReplicas }], a => concat([
  {
    name: '${a.key}-restarts'
    app: a.app
    metric: 'RestartCount'
    aggregation: 'Maximum'
    operator: 'GreaterThan'
    threshold: 2
    window: 'PT15M'
    severity: a.sev
    dimensions: []
    description: '${a.key}: a replica has restarted more than twice in its life (RestartCount is cumulative per replica: a crash loop, or repeated out-of-memory kills; it clears when the replica is replaced). Owner: infra lane (backend for the cause). Runbook: RB-01.'
  }
], a.min > 0 ? [
  {
    // Only where the profile keeps a replica running (dev-lite scales the api to zero when idle).
    name: '${a.key}-no-replica'
    app: a.app
    metric: 'Replicas'
    aggregation: 'Maximum'
    operator: 'LessThan'
    threshold: 1
    window: 'PT5M'
    severity: a.sev
    dimensions: []
    description: '${a.key}: no running replica for 5 minutes although the profile keeps at least one. Owner: infra lane. Runbook: RB-01.'
  }
] : []))), deployWeb ? [
  {
    name: 'web-restarts'
    app: n.webApp
    metric: 'RestartCount'
    aggregation: 'Maximum'
    operator: 'GreaterThan'
    threshold: 2
    window: 'PT15M'
    severity: 3
    dimensions: []
    description: 'web: a replica has restarted more than twice in its life (cumulative per replica; clears when it is replaced). Owner: infra lane (web for the cause). Runbook: RB-01.'
  }
] : [])

resource appMetricAlerts 'Microsoft.Insights/metricAlerts@2018-03-01' = [for a in appAlerts: if (deployServices) {
  name: '${namePrefix}-${environmentName}-${a.name}'
  location: 'global'
  tags: allTags
  properties: {
    description: a.description
    severity: a.severity
    enabled: true
    scopes: [resourceId('Microsoft.App/containerApps', a.app)]
    evaluationFrequency: 'PT1M'
    windowSize: a.window
    criteria: {
      'odata.type': 'Microsoft.Azure.Monitor.SingleResourceMultipleMetricCriteria'
      allOf: [
        {
          criterionType: 'StaticThresholdCriterion'
          name: a.metric
          metricName: a.metric
          metricNamespace: 'Microsoft.App/containerApps'
          operator: a.operator
          threshold: a.threshold
          timeAggregation: a.aggregation
          dimensions: a.dimensions
        }
      ]
    }
    autoMitigate: true
    actions: [{ actionGroupId: actionGroup.id }]
  }
  dependsOn: [api, worker, web]
}]

output migrateJobName string = migrate.name
output apsisLoaderPrincipalId string = !apsisLoaderEnabled ? '' : idApsis!.properties.principalId
output apsisLoaderJobName string = !apsisLoaderEnabled ? '' : apsisLoader.name
@description('Object id of the ops runner identity: runnerPrincipalIds of infra/ops-landing.bicep (the owner grants it the two containers).')
output opsRunnerPrincipalId string = !opsRunnerOn ? '' : idOps!.properties.principalId
output opsRunnerJobName string = !opsRunnerOn ? '' : opsRunner.name
output dbLoginsJobName string = empty(psqlImage) ? '' : dblogins.name
output dbPerAppLogins bool = perApp
output apiFqdn string = deployServices ? api!.properties.configuration.ingress.fqdn : ''
output webDeployed bool = deployWeb
output apiHost string = apiHost
@description('Where the web app answers: the Front Door endpoint (route /*), or its own address without Front Door.')
output webHost string = deployWeb ? (frontDoorEnabled ? apiHost : web!.properties.configuration.ingress.fqdn) : ''
