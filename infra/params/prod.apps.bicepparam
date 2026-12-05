using '../apps.bicep'

// Values from the deploy environment (infra/deploy.sh); unset or empty takes the default.
var envLocation = readEnvironmentVariable('AZURE_LOCATION', '')
var envSuffix = readEnvironmentVariable('ARON_NAME_SUFFIX', '')
var envBackendImage = readEnvironmentVariable('ARON_BACKEND_IMAGE', '')
var envApsisDbSecret = readEnvironmentVariable('ARON_APSIS_LOADER_DB_SECRET', '')
var envApsisImage = readEnvironmentVariable('ARON_APSIS_LOADER_IMAGE', '')
var envApsisDump = readEnvironmentVariable('ARON_APSIS_DUMP_URL', '')
var envApsisReports = readEnvironmentVariable('ARON_APSIS_REPORTS_URL', '')
var envServices = readEnvironmentVariable('ARON_DEPLOY_SERVICES', '')
var envReadiness = readEnvironmentVariable('ARON_API_READINESS_PATH', '')
var envWorkerMin = readEnvironmentVariable('ARON_WORKER_MIN_REPLICAS', '')

param environmentName = 'prod'
// Enrolment and device management are PARKED (owner instruction 2026-12-05; docs/parked-enrolment-device-management.md): off in every profile.
param deviceManagementEnabled = false

param frontDoorEnabled = true
// D8ds_v5 behind PgBouncer: the app pools stay at their defaults (10 per replica).
param location = empty(envLocation) ? 'southeastasia' : envLocation
param nameSuffix = envSuffix
// The quickstart image only lets the file compile offline; deploy.sh always sets the real image.
param backendImage = empty(envBackendImage) ? 'mcr.microsoft.com/k8se/quickstart:latest' : envBackendImage
param webImage = readEnvironmentVariable('ARON_WEB_IMAGE', '')
param buildId = readEnvironmentVariable('ARON_BUILD_ID', '')
param migrateImage = readEnvironmentVariable('ARON_MIGRATE_IMAGE', '')
// Per-app database logins (docs/requests/db-runtime-roles.md); deploy.sh imports the psql image and sets it.
param psqlImage = readEnvironmentVariable('ARON_PSQL_IMAGE', '')
// OFF in prod until the stage failover and restore drills have passed on the per-app logins (docs/status/infra-final.md D8); the
// logins are still created. Flipping it is one reviewed line: params/stage.apps.bicepparam is already true.
// Apsis loader job (apsis-migration lane): off until an image is given (export ARON_APSIS_LOADER_IMAGE before infra/deploy.sh).
param apsisLoaderImage = envApsisImage
param apsisLoaderDbSecretName = envApsisDbSecret
param apsisDumpContainerUrl = envApsisDump
param apsisReportsContainerUrl = envApsisReports
param dbPerAppLogins = false
// docs/30 s3: the previous api revision stays active at 0 % so a failed health gate puts traffic back on it.
param apiRevisionsMode = 'Multiple'
// Final account: one lab grant key pair per environment (D-OWNER-MDM-02); seed-secrets.sh creates the vault secret once.
param labGrantEnabled = true
param deployServices = empty(envServices) ? true : bool(envServices)
param frontDoorPrivateLink = true

// docs/18 s3.1 full fleet: api 3..30 (8 pre-scaled for the 06:15 and 16:45 storms), worker 1..10, web 2..6.
param apiMinReplicas = 3
param apiMaxReplicas = 30
param apiPrescaleReplicas = 8
param apiReadinessPath = empty(envReadiness) ? '/v1/health/ready' : envReadiness

param workerMinReplicas = int(empty(envWorkerMin) ? '1' : envWorkerMin)
param workerMaxReplicas = 10

param webMinReplicas = 2
param webMaxReplicas = 6
