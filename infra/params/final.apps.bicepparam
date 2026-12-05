// final apps = the ONE pilot-size environment of the final account (D-OWNER-FINAL-AZURE-02): apps in the VNet-injected environment
// behind Front Door Standard (see final.bicepparam), kept small. Same sizes as dev. No dev seed, no synthetic data: the database starts
// empty and the migrations build it. The server runs with ARON_ENV=prod semantics (apps.bicep serverEnv); its name stays `final`.
using '../apps.bicep'

// Values from the deploy environment (infra/deploy.sh); unset or empty takes the default.
var envLocation = readEnvironmentVariable('AZURE_LOCATION', '')
var envSuffix = readEnvironmentVariable('ARON_NAME_SUFFIX', '')
var envBackendImage = readEnvironmentVariable('ARON_BACKEND_IMAGE', '')
var envServices = readEnvironmentVariable('ARON_DEPLOY_SERVICES', '')
var envReadiness = readEnvironmentVariable('ARON_API_READINESS_PATH', '')
var envWorkerMin = readEnvironmentVariable('ARON_WORKER_MIN_REPLICAS', '')
var envApsisDbSecret = readEnvironmentVariable('ARON_APSIS_LOADER_DB_SECRET', '')
var envApsisImage = readEnvironmentVariable('ARON_APSIS_LOADER_IMAGE', '')
var envApsisDump = readEnvironmentVariable('ARON_APSIS_DUMP_URL', '')
var envApsisReports = readEnvironmentVariable('ARON_APSIS_REPORTS_URL', '')

param environmentName = 'final'
// Enrolment and device management are PARKED (owner instruction 2026-12-05; docs/parked-enrolment-device-management.md): off in every profile.
param deviceManagementEnabled = false
param location = empty(envLocation) ? 'southeastasia' : envLocation
param nameSuffix = envSuffix
// The quickstart image only lets the file compile offline; deploy.sh always sets the real image.
param backendImage = empty(envBackendImage) ? 'mcr.microsoft.com/k8se/quickstart:latest' : envBackendImage
param webImage = readEnvironmentVariable('ARON_WEB_IMAGE', '')
param buildId = readEnvironmentVariable('ARON_BUILD_ID', '')
param migrateImage = readEnvironmentVariable('ARON_MIGRATE_IMAGE', '')
// Per-app database logins (docs/requests/db-runtime-roles.md); deploy.sh imports the psql image and sets it.
param psqlImage = readEnvironmentVariable('ARON_PSQL_IMAGE', '')
// No dev seed in the final account: deploy.sh runs the seed only for a dev profile whose file carries the dev-seed line; this file must not.
// Final account: one lab grant key pair per environment (D-OWNER-MDM-02); seed-secrets.sh creates the vault secret once.
param labGrantEnabled = true
// ON from day one: least-privilege logins (app_api, app_jobs), as dev has run on them since 2026-10-07 (V0029 closed docs/requests/db-runtime-roles-gaps.md).
param dbPerAppLogins = true
// Apsis loader job (apsis-migration lane): off until an image is given. Nothing is loaded before the owner starts it (docs/requests/apsis-dump-landing.md).
param apsisLoaderImage = envApsisImage
param apsisLoaderDbSecretName = envApsisDbSecret
param apsisDumpContainerUrl = envApsisDump
param apsisReportsContainerUrl = envApsisReports
// Real-account ops runner (D-REAL-ACCOUNTS-13): off until the repository variable ARON_OPS_RUNNER is exactly `true`. The container URLs are the
// outputs of the owner-deployed landing account (infra/scripts/ops-landing.sh); empty until then.
param opsRunnerEnabled = readEnvironmentVariable('ARON_OPS_RUNNER', '') == 'true'
param opsRunnerDbSecretName = readEnvironmentVariable('ARON_OPS_DB_SECRET', '')
param opsInputContainerUrl = readEnvironmentVariable('ARON_OPS_INPUT_URL', '')
param opsOutputContainerUrl = readEnvironmentVariable('ARON_OPS_OUTPUT_URL', '')
param deployServices = empty(envServices) ? true : bool(envServices)
param frontDoorPrivateLink = false
param frontDoorEnabled = true

// Front Door probes the api every 60 s, so it stays warm anyway: one replica, up to two.
param apiCpu = '0.5'
param apiMemory = '1Gi'
param apiMinReplicas = 1
param apiMaxReplicas = 2
param apiPrescaleReplicas = 0
param apiReadinessPath = empty(envReadiness) ? '/v1/health/ready' : envReadiness

param workerCpu = '0.25'
param workerMemory = '0.5Gi'
param workerMinReplicas = int(empty(envWorkerMin) ? '1' : envWorkerMin)
param workerMaxReplicas = 1

param webCpu = '0.25'
param webMemory = '0.5Gi'
param webMinReplicas = 0
param webMaxReplicas = 1
