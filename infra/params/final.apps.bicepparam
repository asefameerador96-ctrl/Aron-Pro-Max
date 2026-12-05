// final apps = the ONE environment of the final account (D-OWNER-FINAL-AZURE-02), FLEET-SIZED since D-OWNER-FINAL-PROD-SIZE-01
// (2026-12-05, "Full size now"): apps in the VNet-injected environment behind Front Door Standard (see final.bicepparam). api 1 vCPU /
// 2 GiB, 3 to 30 replicas, 8 pre-scaled for the morning and evening windows; worker 1 vCPU / 2 GiB, 3 replicas; web 2 to 6. No dev seed,
// no synthetic data: a new database starts empty and the migrations build it. The server runs with ARON_ENV=prod semantics (apps.bicep
// serverEnv); its name stays `final`.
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

// docs/18 s3.1 full fleet, the prod figures: api 3..30, 8 pre-scaled for 06:15-10:00 and 16:45-20:00 Asia/Dhaka (apps.bicep cron rules).
param apiCpu = '1.0'
param apiMemory = '2Gi'
param apiMinReplicas = 3
param apiMaxReplicas = 30
param apiPrescaleReplicas = 8
// One replica runs at most 9 requests at a time (write pool 10 minus one, RequestIsolation), so the HTTP rule adds a replica at 12
// concurrent requests, not at the template's 50 (J-scale-audit finding 8). Its partner, cfg.api.inflight_batches_per_replica = 16, is a
// database config key: the lead sets it through the ops runner, nothing here seeds it.
param apiConcurrentRequests = 12
param apiReadinessPath = empty(envReadiness) ? '/v1/health/ready' : envReadiness

// Three fixed replicas (J-scale-audit finding 3): every worker job is written for several replicas (dirty-key drain FOR UPDATE SKIP LOCKED,
// run-once markers, advisory locks, idempotent inserts). The worker app has no scale rule, so min = max.
param workerCpu = '1.0'
param workerMemory = '2Gi'
param workerMinReplicas = int(empty(envWorkerMin) ? '3' : envWorkerMin)
param workerMaxReplicas = 3

// Size unchanged (0.25 vCPU / 0.5 GiB a replica; the owner's order named only the counts): 2 always on, up to 6.
param webCpu = '0.25'
param webMemory = '0.5Gi'
param webMinReplicas = 2
param webMaxReplicas = 6
