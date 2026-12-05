// RETIRED 2026-12-04 (owner, D-OWNER-FINAL-ONLY-01): the test account and rg-aron-dev are gone and NOTHING deploys this profile
// (deploy.yml does not offer it, infra/deploy.sh and final-account-guard.sh refuse it). The file stays only because
// infra/validate.sh compiles it and infra/tests/check_infra.py reads the compiled result. Do not use it for a new environment.
// dev-lite = the TEST profile of docs/28 (used only after an owner-approved reset): api 0 to 2 replicas (scale to zero), worker 1 at the minimum size, web 0 to 1.
using '../apps.bicep'

// Values from the deploy environment (infra/deploy.sh); unset or empty takes the default.
var envLocation = readEnvironmentVariable('AZURE_LOCATION', '')
var envSuffix = readEnvironmentVariable('ARON_NAME_SUFFIX', '')
var envBackendImage = readEnvironmentVariable('ARON_BACKEND_IMAGE', '')
var envServices = readEnvironmentVariable('ARON_DEPLOY_SERVICES', '')
var envReadiness = readEnvironmentVariable('ARON_API_READINESS_PATH', '')
var envWorkerMin = readEnvironmentVariable('ARON_WORKER_MIN_REPLICAS', '')

param environmentName = 'dev'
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
// Dev seed (db/seed without its global dev relaxations) + the SR slice smoke after every deploy (lead 2026-10-07).
// deploy.sh reads this exact line; stage and prod never carry it.
param devSeed = false
// ON (infra session 7, D-INFRA-LOGINS-LITE-01; finding 12): api and worker connect as app_api and app_jobs, as in dev
// since 2026-10-07 (V0029 closed docs/requests/db-runtime-roles-gaps.md). Stage and prod stay off until the final account.
param dbPerAppLogins = true
param deployServices = empty(envServices) ? true : bool(envServices)
param frontDoorPrivateLink = false
param frontDoorEnabled = false

// api: scale to zero between calls (a cold start of a few seconds is invisible to an offline-first phone, which
// retries); 0.5 vCPU / 1 GiB is the smallest size that runs the JVM with headroom.
param apiCpu = '0.5'
param apiMemory = '1Gi'
param apiMinReplicas = 0
param apiMaxReplicas = 2
param apiPrescaleReplicas = 0
param apiReadinessPath = empty(envReadiness) ? '/v1/health/ready' : envReadiness

// worker: one replica at the minimum size (scheduled jobs need a running process; idle replicas bill at the idle rate).
param workerCpu = '0.25'
param workerMemory = '0.5Gi'
param workerMinReplicas = int(empty(envWorkerMin) ? '1' : envWorkerMin)
param workerMaxReplicas = 1

param webCpu = '0.25'
param webMemory = '0.5Gi'
param webMinReplicas = 0
param webMaxReplicas = 1

// Burstable B1ms admits about 35 client connections: api 2 x (4 + 1) + worker (3 + 2) + migrate 2 = 17, and still
// 32 while a deploy briefly runs the old and new revisions side by side (the read URL is the same server here).
param apiDbPoolMax = 4
param apiDbReadPoolMax = 1
param workerDbPoolMax = 3
param workerDbReadPoolMax = 2
