package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.AggregationWorker
import com.aktcl.aron.backend.analytics.installAdmissionControl
import com.aktcl.aron.backend.platform.installParkedDeviceRoutes
import com.aktcl.aron.backend.platform.withDeviceManagement
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.MigrationPreflight
import com.aktcl.aron.backend.platform.Migrator
import com.aktcl.aron.backend.platform.PlatformContext
import com.aktcl.aron.backend.platform.ServerRole
import com.aktcl.aron.backend.platform.Settings
import com.aktcl.aron.backend.platform.SettingsException
import com.aktcl.aron.backend.platform.installAronPlatform
import com.aktcl.aron.backend.platform.installDrain
import com.aktcl.aron.backend.platform.installRequestIsolation
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ContractInfo
import com.aktcl.aron.contract.ProblemCode
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess

private val log = LoggerFactory.getLogger("aron.main")

/** One image, three roles chosen by ARON_ROLE (docs/24 s6.1, D24-27): api, worker, migrate. */
fun main() {
    val settings = try {
        Settings.load()
    } catch (e: SettingsException) {
        log.error("configuration error: {}", e.message)
        exitProcess(2)
    }
    when (settings.role) {
        ServerRole.MIGRATE -> {
            val code = Database.pool(settings.dbUrl, settings.dbUser, settings.dbPassword, 2, "aron-migrate", connectionTimeoutMs = Migrator.MIGRATE_CONNECTION_TIMEOUT_MS).use { ds ->
                runCatching {
                    // Pre-flight BEFORE Flyway applies anything (D-SV2-12): a migration whose guard would raise on existing data stops the deploy here, with the schema untouched.
                    MigrationPreflight.run(ds, System.getenv("ARON_ENV"), report = { line -> log.info("{}", line) })
                    Migrator.migrate(ds)
                }
                    .onSuccess { log.info("migrate: {} migration(s) applied", it) }
                    .onFailure { log.error("migrate failed", it) }
                    .fold({ 0 }, { 1 })
            }
            exitProcess(code)
        }
        ServerRole.API -> {
            val wiring = Wiring.production(settings)
            // D-LOY-API-28: the waiting-item sweep runs in the API process with the API role (least privilege: the worker login stays away from the ingest tables); never in migrate/worker.
            wiring.startBackgroundJobs()
            apiServer(wiring, settings.port).start(wait = true)
        }
        ServerRole.WORKER -> {
            if (settings.workerPaused) {
                // The deploy sets ARON_WORKER_PAUSED=true on a revision for the migration window (D-OPS-MIGRATE-PAUSE-02): this
                // replica stays up, so the revision is ready and the previous one drains, but opens no database connection and
                // runs no job; the deploy removes the variable afterwards and that next revision replaces this one.
                log.warn("aron worker PAUSED by ARON_WORKER_PAUSED: no database connection, no jobs, until the next revision")
                Thread.currentThread().join()
            }
            // Jobs registered so far: the aggregation worker (dirty keys into dw, F-SYS-015). Other lanes append theirs.
            val workerDb = Database.fromSettings(settings)
            // No schedule starts before ONE successful SELECT 1 on the pool (D-LOY-API-21): a new replica cannot always reach PostgreSQL in its first seconds.
            startWorker({ com.aktcl.aron.backend.platform.WorkerReadiness().await(workerDb.write) }) {
            // The admin's cfg.geo.suspicious_score_threshold, as the dashboards and reports read it (data-architecture review finding 18).
            AggregationWorker(workerDb, config = com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)).start()
            run {
                val workerClock = com.aktcl.aron.backend.platform.AronClock.SYSTEM
                val workerConfig = com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)
                val engine = com.aktcl.aron.backend.analytics.ReportEngine(workerDb, workerConfig, workerClock, com.aktcl.aron.backend.analytics.ReportHandlers.all)
                val reach = com.aktcl.aron.backend.masterdata.SqlReachResolver(workerDb, com.aktcl.aron.backend.masterdata.GeoRepository(workerDb, workerClock), workerClock)
                com.aktcl.aron.backend.analytics.ExportJobService(workerDb, engine, reach, com.aktcl.aron.backend.app.exportStoreFromEnvironment(), workerClock).start()
            }
            com.aktcl.aron.backend.masterdata.RiskSignalJob(com.aktcl.aron.backend.masterdata.RiskSignalEvaluator(workerDb, com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement))).start()
            com.aktcl.aron.backend.sync.RouteDayPlanningJob(workerDb, com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)).start()
            run {
                // F-SYS-067: D+1 bundles at 22:00, dirtied users at 03:30, coverage check at 04:30 (cfg.bundle.*).
                val workerClock = com.aktcl.aron.backend.platform.AronClock.SYSTEM
                val workerConfig = com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)
                val geo = com.aktcl.aron.backend.masterdata.GeoRepository(workerDb, workerClock)
                val bundles = com.aktcl.aron.backend.sync.BundleService(
                    workerDb, workerConfig, com.aktcl.aron.backend.masterdata.SqlRoutePlanner(workerDb, geo, workerConfig), workerClock,
                    reach = com.aktcl.aron.backend.masterdata.SqlReachResolver(workerDb, geo, workerClock),
                    // the pre-built D+1 bundle carries the same tutorial links as the live one (same date window), so the two are the same content
                    tutorialLink = BlobPorts.fromEnvironment().sas.let { issuer -> { path: String, date: java.time.LocalDate -> tutorialReadLink(issuer, path, date) } },
                )
                com.aktcl.aron.backend.sync.BundlePreGenerator(workerDb, workerConfig, bundles, workerClock).start()
            }
            com.aktcl.aron.backend.analytics.KpiEngineService(workerDb, config = com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)).start()   // D-KPI-ENGINE-05: the monthly preparation, the daily calculation and the run requests
            com.aktcl.aron.backend.sync.GeoRecheckSweepJob(workerDb).start()
            com.aktcl.aron.backend.sync.RetentionJob(workerDb).start()
            com.aktcl.aron.backend.masterdata.OutletRequestLapseJob(workerDb).start()
            com.aktcl.aron.backend.sync.LoyaltyLedgerJob(workerDb).start()   // push C: redemption posting and the replay-based expiry
            com.aktcl.aron.backend.sync.AudienceMaterializeJob(workerDb).start()   // lane audience-rules: one frozen membership run per audience version
            com.aktcl.aron.backend.notify.InboxPruneJob(workerDb, com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement)).start() // tso-manual B1
            com.aktcl.aron.backend.platform.DbServerConfig(workerDb, com.aktcl.aron.backend.platform.RegistryDefaults(settings.env)).withDeviceManagement(settings.deviceManagement).let { c -> com.aktcl.aron.backend.sync.AutoFinalSubmitJob(workerDb, c, com.aktcl.aron.backend.masterdata.SqlReachResolver(workerDb, com.aktcl.aron.backend.masterdata.GeoRepository(workerDb)), com.aktcl.aron.backend.notify.PushNotifier(workerDb, c, settings.fcmServiceAccountJson?.let { com.aktcl.aron.backend.notify.FcmPushSender(it) })).start() } // tso-manual B3: midnight auto Final Submit and start-up catch-up (D-TSO-MAN-30)
            log.info("aron worker started (aggregation, risk signals, route-day planning, bundle pre-generation, geo re-check sweep, retention, outlet request lapse, loyalty ledger, audience materialisation, kpi engine)")
            }
            Thread.currentThread().join()
        }
    }
}

/**
 * The API engine. Ktor's shutdown hook (SIGTERM) stops it with a 3 s grace period and a 25 s hard timeout
 * (AUD-REL-07): readiness turns 503 at once, the calls in flight finish (Drain), then the pools close.
 * [callThreads] is for tests that pin Netty's call group to the production size (one per vCPU).
 */
fun apiServer(w: Wiring, port: Int, callThreads: Int? = null) =
    embeddedServer(
        Netty,
        configure = {
            connectors.add(io.ktor.server.engine.EngineConnectorBuilder().apply { this.port = port })
            shutdownGracePeriod = 3_000
            shutdownTimeout = 25_000
            maxInitialLineLength = 16_384   // a filter of every zone but one is 1,048 ids in the query string (Netty's own limit is 4 KB)
            callThreads?.let { callGroupSize = it }
        },
    ) {
        aronApi(w)
        monitor.subscribe(ApplicationStopped) { runCatching { w.stopBackgroundJobs() }; runCatching { w.securityStore?.close() }; w.database?.close() }
    }

@Serializable
data class Health(val status: String, val api: String, val server_time: String, val generation: String, val build: String)

/** The API: platform plugins, health, then every context's routes under /v1 (docs/24 s3, s6.2). */
fun Application.aronApi(w: Wiring) {
    installAronPlatform(PlatformContext(w.clock, w.config, w.generation, w.build, w.frontDoorId, cachedGeneration = w.cachedGeneration, securityEvents = w.securityEvents))
    w.admission?.let { installAdmissionControl(it) }
    installDrain(w.drain)
    w.isolation?.let { installRequestIsolation(it) }
    // Enrolment and device management parked (the default): their routes stay mounted and answer 404 (docs/parked-enrolment-device-management.md).
    if (!w.config.deviceManagement) installParkedDeviceRoutes(ContractInfo.API_BASE_PATH)
    routing {
        route(ContractInfo.API_BASE_PATH) {
            healthRoutes(w)
            w.mount(this)
        }
    }
}

private fun Route.healthRoutes(w: Wiring) {
    // Liveness never touches PostgreSQL (contract getHealth).
    get("/health") { call.respond(Health("ok", ContractInfo.API_BASE_PATH, w.clock.now().wire(), w.cachedGeneration(), w.build)) }
    head("/health") { call.respond(HttpStatusCode.OK) }
    get("/health/ready") {
        if (w.drain.draining) {
            throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "shutting down", retryAfterS = 5, headers = mapOf("Retry-After" to "5"))
        }
        // The ping waits up to 2 s for a connection: on IO, never on the call thread liveness shares (AUD-PERF-02).
        if (withContext(Dispatchers.IO) { w.database?.ping() } != true) {
            throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "database unavailable", retryAfterS = 5, headers = mapOf("Retry-After" to "5"))
        }
        call.respond(Health("ok", ContractInfo.API_BASE_PATH, w.clock.now().wire(), w.generation(), w.build))
    }
}

/**
 * The worker's start sequence (D-LOY-API-21): [awaitReady] must return before ANY job is constructed or started; if it throws, no job starts. Extracted from `main` so a test can drive it with a fake.
 */
internal fun startWorker(awaitReady: () -> Unit, startJobs: () -> Unit) {
    awaitReady()
    startJobs()
}
