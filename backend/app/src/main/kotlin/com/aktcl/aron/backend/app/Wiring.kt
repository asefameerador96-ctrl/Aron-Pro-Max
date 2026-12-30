package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.DashboardDeps
import com.aktcl.aron.backend.analytics.DashboardService
import com.aktcl.aron.backend.analytics.OpsDeps
import com.aktcl.aron.backend.analytics.OpsService
import com.aktcl.aron.backend.analytics.ReportDeps
import com.aktcl.aron.backend.analytics.ReportEngine
import com.aktcl.aron.backend.analytics.ReportHandlers
import com.aktcl.aron.backend.analytics.DailyTrackingDeps
import com.aktcl.aron.backend.analytics.DailyTrackingService
import com.aktcl.aron.backend.analytics.AppTeamDeps
import com.aktcl.aron.backend.analytics.TeamService
import com.aktcl.aron.backend.analytics.dailyTrackingRoutes
import com.aktcl.aron.backend.analytics.devices.AttestationTrust
import com.aktcl.aron.backend.analytics.devices.DeviceDeps
import com.aktcl.aron.backend.analytics.devices.DeviceService
import com.aktcl.aron.backend.analytics.devices.EnrolmentSettings
import com.aktcl.aron.backend.analytics.devices.deviceRoutes
import com.aktcl.aron.backend.analytics.mdm.MdmDeps
import com.aktcl.aron.backend.analytics.mdm.MdmPush
import com.aktcl.aron.backend.analytics.mdm.MdmService
import com.aktcl.aron.backend.analytics.mdm.mdmRoutes
import com.aktcl.aron.backend.analytics.dashboardRoutes
import com.aktcl.aron.backend.analytics.NationalDashboardService
import com.aktcl.aron.backend.analytics.BrandScopeResolver
import com.aktcl.aron.backend.analytics.NationalDeps
import com.aktcl.aron.backend.analytics.nationalDashboardRoutes
import com.aktcl.aron.backend.analytics.appTeamRoutes
import com.aktcl.aron.backend.analytics.AmoTeamReads
import com.aktcl.aron.backend.analytics.amoTeamRoutes
import com.aktcl.aron.backend.analytics.opsRoutes
import com.aktcl.aron.backend.analytics.reportRoutes
import com.aktcl.aron.backend.auth.AuthDeps
import com.aktcl.aron.backend.auth.HashLimiter
import com.aktcl.aron.backend.auth.JdbiLockoutStore
import com.aktcl.aron.backend.auth.JdbiRefreshStore
import com.aktcl.aron.backend.auth.JdbiUserStore
import com.aktcl.aron.backend.auth.LoginService
import com.aktcl.aron.backend.auth.JdbiDeviceStore
import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.auth.RefreshService
import com.aktcl.aron.backend.auth.TokenIssuer
import com.aktcl.aron.backend.auth.authRoutes
import com.aktcl.aron.backend.config.ConfigDeps
import com.aktcl.aron.backend.config.ConfigResolver
import com.aktcl.aron.backend.config.ConfigPermissions
import com.aktcl.aron.backend.config.ConfigPermissionsDeps
import com.aktcl.aron.backend.config.ConfigPublic
import com.aktcl.aron.backend.config.ConfigPublicDeps
import com.aktcl.aron.backend.config.configPermissionRoutes
import com.aktcl.aron.backend.config.configPublicRoutes
import com.aktcl.aron.backend.config.ReleaseAdmin
import com.aktcl.aron.backend.config.ReleaseAdminDeps
import com.aktcl.aron.backend.config.releaseAdminRoutes
import com.aktcl.aron.backend.config.ConfigService
import com.aktcl.aron.backend.config.ConfigTools
import com.aktcl.aron.backend.config.ConfigToolsDeps
import com.aktcl.aron.backend.config.configToolRoutes
import com.aktcl.aron.backend.config.ConfigDelta
import com.aktcl.aron.backend.config.ConfigDeltaDeps
import com.aktcl.aron.backend.config.configAdminRoutes
import com.aktcl.aron.backend.config.configDeltaRoutes
import com.aktcl.aron.backend.masterdata.DataVoidDeps
import com.aktcl.aron.backend.masterdata.dataVoidRoutes
import com.aktcl.aron.backend.masterdata.EntryUnlockDeps
import com.aktcl.aron.backend.masterdata.entryUnlockRoutes
import com.aktcl.aron.backend.masterdata.PaperAck
import com.aktcl.aron.backend.masterdata.PaperBackfillDeps
import com.aktcl.aron.backend.masterdata.PaperIngest
import com.aktcl.aron.backend.masterdata.PaperIngestResult
import com.aktcl.aron.backend.masterdata.paperBackfillRoutes
import com.aktcl.aron.backend.masterdata.BackfillMatchDeps
import com.aktcl.aron.backend.masterdata.BackfillMatchOut
import com.aktcl.aron.backend.masterdata.BackfillMatcher
import com.aktcl.aron.backend.masterdata.backfillMatchRoutes
import com.aktcl.aron.backend.masterdata.DuesAdjustmentDeps
import com.aktcl.aron.backend.masterdata.CampaignPublishSubject
import com.aktcl.aron.backend.masterdata.RouteTargetCommitSubject
import com.aktcl.aron.backend.masterdata.RouteKpiTargetCommitSubject
import com.aktcl.aron.backend.masterdata.SupervisorTargetCommitSubject
import com.aktcl.aron.backend.masterdata.SalesPlanChangeSubject
import com.aktcl.aron.backend.masterdata.AsthaTargetUploadSubject
import com.aktcl.aron.backend.masterdata.supervisorTargetRoutes
import com.aktcl.aron.backend.masterdata.TargetRevisionSubject
import com.aktcl.aron.backend.masterdata.levelTargetRoutes
import com.aktcl.aron.backend.masterdata.AdminCampaignsDeps
import com.aktcl.aron.backend.masterdata.adminCampaignsRoutes
import com.aktcl.aron.backend.masterdata.adminAudiencesRoutes
import com.aktcl.aron.backend.masterdata.AdminAudiencesDeps
import com.aktcl.aron.backend.masterdata.AudiencePublishSubject
import com.aktcl.aron.backend.masterdata.KpiDefCommitSubject
import com.aktcl.aron.backend.masterdata.KpiRegistryDeps
import com.aktcl.aron.backend.masterdata.kpiRegistryRoutes
import com.aktcl.aron.backend.masterdata.RouteTargetDeps
import com.aktcl.aron.backend.platform.approval.ApprovalDeps
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRegistry
import com.aktcl.aron.backend.platform.approval.approvalRoutes
import com.aktcl.aron.backend.masterdata.routeKpiTargetRoutes
import com.aktcl.aron.backend.masterdata.routeTargetRoutes
import com.aktcl.aron.backend.masterdata.territoryTargetSetRoutes
import com.aktcl.aron.backend.masterdata.TerritoryTargetReviseSubject
import com.aktcl.aron.backend.masterdata.TerritoryTargetSetSubject
import com.aktcl.aron.backend.masterdata.duesAdjustmentRoutes
import com.aktcl.aron.backend.masterdata.WebEntryDeps
import com.aktcl.aron.backend.masterdata.webEntryRoutes
import com.aktcl.aron.backend.masterdata.DeviceOtpDeps
import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.AdminLoyaltyDeps
import com.aktcl.aron.backend.masterdata.GiftChangeSubject
import com.aktcl.aron.backend.masterdata.ProgrammeActivationSubject
import com.aktcl.aron.backend.masterdata.AsthaTargetUploadDeps
import com.aktcl.aron.backend.masterdata.asthaTargetUploadRoutes
import com.aktcl.aron.backend.sync.ProgrammeReadDeps
import com.aktcl.aron.backend.sync.programmeReadRoutes
import com.aktcl.aron.backend.masterdata.AdminOffersDeps
import com.aktcl.aron.backend.masterdata.AdminPricesDeps
import com.aktcl.aron.backend.masterdata.AdminProductsDeps
import com.aktcl.aron.backend.masterdata.OtpCipher
import com.aktcl.aron.backend.masterdata.AdminMasterDeps
import com.aktcl.aron.backend.masterdata.adminMasterRoutes
import com.aktcl.aron.backend.masterdata.CallTargetsDeps
import com.aktcl.aron.backend.masterdata.callTargetsRoutes
import com.aktcl.aron.backend.masterdata.CallPhotoReviewDeps
import com.aktcl.aron.backend.masterdata.callPhotoReviewRoutes
import com.aktcl.aron.backend.masterdata.VisitPlanDeps
import com.aktcl.aron.backend.masterdata.visitPlanRoutes
import com.aktcl.aron.backend.masterdata.RouteAssignmentsDeps
import com.aktcl.aron.backend.masterdata.routeAssignmentRoutes
import com.aktcl.aron.backend.masterdata.LeaveDeps
import com.aktcl.aron.backend.masterdata.leaveRoutes
import com.aktcl.aron.backend.masterdata.TutorialsDeps
import com.aktcl.aron.backend.masterdata.tutorialRoutes
import com.aktcl.aron.backend.masterdata.SupportUploadDeps
import com.aktcl.aron.backend.masterdata.supportUploadRoutes
import com.aktcl.aron.backend.masterdata.FeedbackDeps
import com.aktcl.aron.backend.masterdata.feedbackRoutes
import com.aktcl.aron.backend.masterdata.AdminContentDeps
import com.aktcl.aron.backend.masterdata.adminContentRoutes
import com.aktcl.aron.backend.masterdata.BlobSasIssuer
import com.aktcl.aron.backend.masterdata.adminLoyaltyRoutes
import com.aktcl.aron.backend.masterdata.adminOffersRoutes
import com.aktcl.aron.backend.masterdata.adminPricesRoutes
import com.aktcl.aron.backend.masterdata.adminProductsRoutes
import com.aktcl.aron.backend.masterdata.deviceReplaceRoutes
import com.aktcl.aron.backend.masterdata.deviceOtpRoutes
import com.aktcl.aron.backend.masterdata.auditReadRoutes
import com.aktcl.aron.backend.masterdata.AuditReadDeps
import com.aktcl.aron.backend.masterdata.OutletsDeps
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.masterdata.outletRoutes
import com.aktcl.aron.backend.platform.AccessTokenVerifier
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.JwtKeys
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.Settings
import com.aktcl.aron.backend.platform.withDeviceManagement
import io.ktor.server.routing.Route
import com.aktcl.aron.backend.masterdata.SqlRoutePlanner
import com.aktcl.aron.backend.platform.RecordHandler
import com.aktcl.aron.backend.platform.RecordHandlers
import com.aktcl.aron.backend.sync.BundleService
import com.aktcl.aron.backend.sync.IngestService
import com.aktcl.aron.backend.sync.ServerGeneration
import com.aktcl.aron.backend.sync.SyncDeps
import com.aktcl.aron.backend.sync.syncRoutes
import com.aktcl.aron.backend.sync.dayRoutes
import com.aktcl.aron.backend.sync.memoRoutes
import com.aktcl.aron.backend.sync.callDetailRoutes
import com.aktcl.aron.backend.sync.nearbyRoutes
import com.aktcl.aron.backend.sync.riskSignalRoutes
import com.aktcl.aron.backend.media.mediaRoutes
import com.aktcl.aron.backend.media.MediaDeps
import com.aktcl.aron.backend.sync.taskRoutes
import com.aktcl.aron.backend.notify.inboxRoutes
import com.aktcl.aron.backend.masterdata.supportTicketRoutes
import com.aktcl.aron.backend.notify.notificationRoutes
import com.aktcl.aron.backend.notify.pushRoutes

/** How long a KPI dashboard answer is kept where the national cards are cached (a PROD environment): its figures run through the last closed day, so minutes change nothing but a new target. */
private const val KPI_CACHE_MS = 300_000L

/** The object graph of the API process; tests build their own with throwaway keys and in-memory stores. */
class Wiring(
    val clock: AronClock,
    val config: ServerConfig,
    val database: Database?,
    val generation: () -> String,
    val build: String,
    val mount: Route.() -> Unit,
    val frontDoorId: String? = null,
    /** Admission control and backpressure (N-056); null in tests that do not exercise it. */
    val admission: com.aktcl.aron.backend.analytics.AdmissionControl? = null,
    /** [generation] without I/O, for the health probes (AUD-REL-01). */
    val cachedGeneration: () -> String = generation,
    /** Bounded dispatcher and 25 s timeout for every non-probe call (AUD-PERF-02); production always sets it. */
    val isolation: com.aktcl.aron.backend.platform.RequestIsolation? = null,
    /** Graceful drain on stop (AUD-REL-07). */
    val drain: com.aktcl.aron.backend.platform.Drain = com.aktcl.aron.backend.platform.Drain(),
    /** Security events (AUD-SEC-03): the log line, and in production the `app.security_event` writer. */
    val securityEvents: com.aktcl.aron.backend.platform.SecurityEvents = com.aktcl.aron.backend.platform.SecurityEvents.LOG,
    /** Closed on stop before the pools: flushes the queued security events. */
    val securityStore: AutoCloseable? = null,
    /** The waiting-item sweep (D-LOY-API-28), built with the API role's ingest service; null in tests that build a Wiring by hand. It is STARTED only by [startBackgroundJobs] (Main's API role). */
    val waitingSweep: com.aktcl.aron.backend.sync.WaitingChildSweepJob? = null,
) {
    /** Starts the background jobs that live in the API process. Called by Main for the API role only (never by the migrate or worker role, never by [production] itself, so tests start nothing). */
    fun startBackgroundJobs() { waitingSweep?.start() }

    /** Stops them cleanly (called when the server stops, before the pools close). */
    fun stopBackgroundJobs() { waitingSweep?.stop() }

    companion object {
        /**
         * The ingest extension point (docs/24 s4.2): type-specific checks and side effects of device records, one line
         * per handler, append-only (each module registers its own; see backend/platform RecordHandler.kt).
         */
        @Suppress("UNUSED_PARAMETER")
        fun recordHandlers(db: Database, clock: AronClock): List<RecordHandler> = listOf(
            com.aktcl.aron.backend.config.ConfigAckHandler(),
            com.aktcl.aron.backend.masterdata.DomainEventProducer(),
            com.aktcl.aron.backend.masterdata.DataVoidBarrierHandler(com.aktcl.aron.backend.sync.TypeRules.BY_TYPE.keys),
            com.aktcl.aron.backend.sync.GeoRecheckHandler(),
            com.aktcl.aron.backend.sync.ConsentRecords(),
            com.aktcl.aron.backend.masterdata.SupportTicketHandler(), // tso-manual B1
            com.aktcl.aron.backend.masterdata.LeaveApplicationHandler(), // tso-manual B3: leave on sync judged as POST /v1/leave (D-TSO-MAN-33)
            com.aktcl.aron.backend.masterdata.FeedbackChecks(), // tso-manual B3: feedback precheck shared with POST /v1/feedback (D-TSO-MAN-36)
            com.aktcl.aron.backend.sync.VisitPlanRecords(), // tso-manual B3: Set Plan records (SP-03)
        )

        /** THE ingest service with every production record handler: the API builds it, and the waiting-item sweep (D-LOY-API-30) is built from it too and runs in the API process, so a released child runs the very handlers of its first delivery. */
        fun ingestService(
            db: Database, config: com.aktcl.aron.backend.platform.ServerConfig, reach: com.aktcl.aron.backend.platform.ReachResolver, clock: AronClock, generation: () -> String,
            push: com.aktcl.aron.backend.notify.PushNotifier, extraRecordHandlers: List<RecordHandler> = emptyList(),
        ): IngestService = IngestService(
            db, config, reach, clock, generation,
            RecordHandlers(recordHandlers(db, clock) + com.aktcl.aron.backend.sync.TaskRecords(reach, push) + com.aktcl.aron.backend.sync.GiftChoiceRecords(reach, config) + com.aktcl.aron.backend.sync.GiftPhotoRecords(reach, config) + com.aktcl.aron.backend.sync.RiskReviewRecords(reach) + com.aktcl.aron.backend.masterdata.OutletRequestVerificationHandler(reach) + com.aktcl.aron.backend.masterdata.OutletChangeRequestHandler() + extraRecordHandlers),
        )

        /** [extraRecordHandlers], [pushSender] and [blobPorts] are for tests only; production handlers are listed in [recordHandlers]. */
        fun production(
            s: Settings, clock: AronClock = AronClock.SYSTEM, extraRecordHandlers: List<RecordHandler> = emptyList(),
            /** Tests only: a push sender in place of FCM. */
            pushSender: com.aktcl.aron.backend.notify.PushSender? = null,
            /** Tests only: an in-memory blob store in place of Azure (or of the 503 answers where blob storage is not configured). */
            blobPorts: BlobPorts? = null,
        ): Wiring {
            val db = Database.fromSettings(s)
            // THE switch of enrolment and device management (ARON_DEVICE_MGMT_ENABLED, default off = parked): every server-side read of it goes through
            // this config (ServerConfig.deviceManagement), and the parked routes are refused in aronApi. docs/parked-enrolment-device-management.md.
            val config = DbServerConfig(db, RegistryDefaults(s.env), clock).withDeviceManagement(s.deviceManagement)
            val keys = JwtKeys.fromSettings(s)
            val users = JdbiUserStore(db, clock)
            val piiReveals = com.aktcl.aron.backend.platform.JdbiPiiRevealLog(db)
            val guard = AuthGuardDeps(AccessTokenVerifier(keys, clock), users, config, clock, piiReveals)
            val geo = GeoRepository(db, clock)
            val reach = SqlReachResolver(db, geo, clock)
            val issuer = TokenIssuer(keys, config, clock, grants = users)
            // Its own one-connection pool: the writer never takes a request connection, and never counts as a pool
            // waiter (admission control sheds reads when the write pool has waiters).
            val securityDb = Database(Database.pool(s.dbUrl, s.dbUser, s.dbPassword, 1, "aron-security"))
            val securitySink = com.aktcl.aron.backend.platform.JdbiSecurityEvents(securityDb)
            val securityStore = AutoCloseable { runCatching { securitySink.close() }; securityDb.close() }
            val securityEvents = com.aktcl.aron.backend.platform.LogSecurityEvents(then = securitySink)
            val refresh = RefreshService(JdbiRefreshStore(db), config, keys.derivedSecret("aron-refresh-rotation-v1"), clock, securityEvents = securityEvents)
            val devices = JdbiDeviceStore(db)
            val outlets = OutletsDeps(db, geo, reach, guard, clock)
            val dashboardService = DashboardService(db, clock)
            val dashboards = DashboardDeps(dashboardService, reach, guard, clock, brandScope(users))
            // Row 3 (D-ROLES-02): a BRAND user's brands are read from app.user_brand_scope on every call, not from the token,
            // so a grant change narrows the next card at once; no brand row answers 403 (fail closed), every other level null.
            // D-SCALE-04: the national cards' answer cache. 15 s in a PROD environment, off elsewhere (the dev account and the tests read their own writes);
            // ARON_NATIONAL_CARD_CACHE_SECONDS (0..30) overrides either.
            val cardCacheSeconds = (System.getenv("ARON_NATIONAL_CARD_CACHE_SECONDS")?.trim()?.toLongOrNull() ?: if (s.env == com.aktcl.aron.backend.platform.ServerEnv.PROD) 15L else 0L).coerceIn(0L, 30L)
            val national = NationalDeps(NationalDashboardService(db, clock, config), reach, guard, brandScope(users), clock = clock, cards = com.aktcl.aron.backend.analytics.NationalCardCache(cardCacheSeconds * 1000))
            // Enrolment (N-031): the public API URL the QR carries and the SHA-256 of the Google attestation roots to trust in production (new environment values, docs/requests/backend-reports-device-env.md).
            val enrolment = EnrolmentSettings(
                System.getenv("ARON_PUBLIC_API_URL") ?: "https://localhost:8080", s.env.name.lowercase(),
                AttestationTrust(System.getenv("ARON_ATTESTATION_ROOTS").orEmpty().split(',').map { it.trim().lowercase() }.filter { it.length == 64 }.toSet()),
            )
            // N-027: Play Integrity decode with its own service account, else the FCM one (same Google project); verdicts stay unevaluated without either.
            val integrityDecoder = (s.playIntegrityServiceAccountJson ?: s.fcmServiceAccountJson)?.let { sa ->
                runCatching { com.aktcl.aron.backend.notify.GooglePlayIntegrityDecoder(sa) }
                    .onFailure { org.slf4j.LoggerFactory.getLogger("aron.wiring").error("play integrity service account unreadable (${it.javaClass.simpleName}); verdicts stay unevaluated") }.getOrNull()
            }
            // D-OWNER-MDM-02 iii: the lab-grant signing key is the secret ARON_LAB_GRANT_KEY (Settings.labGrantKey, PKCS#8 base64): never logged or stored; unset or unreadable = no lab exemption can be granted (409).
            // The audience of a lab grant is the host of the public API URL (the host the phones of this environment talk to); one key pair per environment, see the runbook.
            val labAudience = runCatching { java.net.URI(enrolment.apiBaseUrl).host?.lowercase() }.getOrNull().orEmpty()
            val labExemptions = com.aktcl.aron.backend.analytics.devices.LabExemptionService(db, com.aktcl.aron.backend.analytics.devices.LabGrantSigner(s.labGrantKey?.reveal()), labAudience, clock)
            if (s.labGrantKey != null && labExemptions.unavailableReason != null) org.slf4j.LoggerFactory.getLogger("aron.wiring").warn("lab exemptions are off: " + labExemptions.unavailableReason)   // the reason only, never the key
            val deviceEnrolment = DeviceDeps(DeviceService(db, config, keys, enrolment, clock, integrity = integrityDecoder, lab = labExemptions), reach, guard, clock)
            // Accepting a quarantined record re-runs it through ingest (the sync service is built below).
            var ingestForReview: com.aktcl.aron.backend.sync.IngestService? = null
            val acceptor = object : com.aktcl.aron.backend.analytics.QuarantineAcceptor {
                private fun ingest() = ingestForReview ?: throw com.aktcl.aron.backend.platform.ApiProblem(com.aktcl.aron.contract.ProblemCode.ERR_SERVICE_UNAVAILABLE, "ingest is not ready")
                override fun accept(quarantineId: Long, fixedRecord: kotlinx.serialization.json.JsonObject?, resolver: Long, reason: String) = ingest().acceptQuarantined(quarantineId, fixedRecord, resolver, reason)
                // C-R3: a gift photo held with a record a reviewer discards is stored and flagged, not left in review for ever
                override fun discarded(quarantineId: Long, resolver: Long) = ingest().followDiscardedParent(quarantineId, resolver)
            }
            val ops = OpsDeps(OpsService(db, config, clock, acceptor), dashboardService, reach, guard, clock)
            val tracking = DailyTrackingDeps(DailyTrackingService(db, config, clock), reach, guard, clock)
            val team = AppTeamDeps(TeamService(db, dashboardService, clock), reach, guard, clock)
            val reportEngine = ReportEngine(db, config, clock, ReportHandlers.all)
            val exportService = com.aktcl.aron.backend.analytics.ExportJobService(db, reportEngine, reach, exportStoreFromEnvironment(), clock)
            val reports = ReportDeps(db, reportEngine, reach, guard, clock, exportService, exportService)
            val configResolver = ConfigResolver(db, clock)
            val toolsReach = com.aktcl.aron.backend.config.NodeReach { p, z -> reach.reach(p.userId, p.role, p.scopeVersion, com.aktcl.aron.rules.BusinessDate.of(clock.now().toEpochMilli()).let { d -> java.time.LocalDate.of(d.year, d.monthNumber, d.dayOfMonth) }).coversZone(z) }
            val configService = ConfigService(db, configResolver, clock, toolsReach)
            val configDeps = ConfigDeps(configService, guard, clock, reach)
            val toolsDeps = ConfigToolsDeps(ConfigTools(db, configService, configResolver, clock, toolsReach), guard, com.aktcl.aron.backend.config.ConfigGeoReports(db, configService, configResolver, clock))
            val permissions = ConfigPermissions(db, configService, clock)
            // One cipher for the bind OTP: login creates it sealed with a keyed verifier, the TSO panel opens it (s8.1).
            val otpCipher = OtpCipher(keys.derivedSecret("aron-device-otp-v1"))
            val otpSealer = object : com.aktcl.aron.backend.auth.OtpSealer {
                override fun seal(otp: String, userId: Long) = otpCipher.seal(otp, userId)
                override fun mac(otp: String, userId: Long) = otpCipher.mac(otp, userId)
                override fun digits(length: Int) = otpCipher.digits(length)
            }
            // cfg.auth.password_min_len is role-scoped (12 for web roles, s9.5): resolved by the role's ordinal.
            val minPasswordLen: (com.aktcl.aron.contract.Role) -> Int = { role ->
                val ordinal = db.jdbi.withHandle<Long?, Exception> { h -> h.createQuery("SELECT ordinal FROM app.role_def WHERE role = :r").bind("r", role.wire).mapTo(Long::class.java).findOne().orElse(null) }
                val chain = listOfNotNull(ordinal?.let { com.aktcl.aron.backend.config.ScopeNode("role", it) }, com.aktcl.aron.backend.config.ScopeNode("global", 0))
                (configResolver.resolve("cfg.auth.password_min_len", chain, clock.now()).value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 12
            }
            val login = LoginService(
                users, devices, PasswordHasher(), HashLimiter(s.hashConcurrency, s.hashQueueMax), JdbiLockoutStore(db), issuer, refresh, reach, config, clock,
                passwords = com.aktcl.aron.backend.auth.JdbiPasswordStore(db), minPasswordLen = minPasswordLen,
                binds = com.aktcl.aron.backend.auth.JdbiBindStore(db), otpSealer = otpSealer, securityEvents = securityEvents,
                mfa = com.aktcl.aron.backend.auth.JdbiMfaStore(db), mfaCipher = com.aktcl.aron.backend.auth.MfaCipher(mfaKeyRing(s, keys)),
                piiReveals = piiReveals,
            )
            val permDeps = ConfigPermissionsDeps(permissions, guard)
            val auth = AuthDeps(
                login, refresh, issuer, users, devices, keys, reach, config, guard, clock, trustedFrontDoorId = s.frontDoorId,
                menusForRole = { role -> permissions.menusForRole(role).map { kotlinx.serialization.json.Json.encodeToJsonElement(com.aktcl.aron.backend.config.MenuPermissionDto.serializer(), it) } },
            )
            val publicDeps = ConfigPublicDeps(ConfigPublic(db, configResolver, clock), guard)
            // Azure user-delegation SAS via the managed identity when ARON_BLOB_ACCOUNT is set (Azure); 503 elsewhere
            // (docs/requests/backend-admin-blob-sas.md).
            val blobs = blobPorts ?: BlobPorts.fromEnvironment()
            val blob: BlobSasIssuer = blobs.sas
            val otpDeps = DeviceOtpDeps(db, reach, otpCipher, config, guard, clock)
            // F-SYS-053: the delta re-resolves outlet radius with the bundle's own resolution.
            val radiusBundle = BundleService(db, config, SqlRoutePlanner(db, geo, config), clock)
            val deltaDeps = ConfigDeltaDeps(
                ConfigDelta(db, configResolver, clock) { user, since ->
                    radiusBundle.outletRadiusChanges(user, since)?.map { com.aktcl.aron.backend.config.OutletRadiusChangeDto(it.outletId, it.radiusM, it.maxAccuracyM, it.forceSaleMaxM) }
                },
                configService, guard,
            )
            val generation = ServerGeneration(db)
            // Warm both caches off the request path, so the first requests of a new replica do not wait (AUD-REL-01).
            Thread({ runCatching { config.configVersion() }; runCatching { generation.current() } }, "aron-warm").apply { isDaemon = true }.start()
            // N-037: FCM nudges; off without the service account (dev, tests), and switched by cfg.ops/cfg.notify.
            val push = com.aktcl.aron.backend.notify.PushNotifier(db, config, pushSender ?: s.fcmServiceAccountJson?.let { com.aktcl.aron.backend.notify.FcmPushSender(it) }, clock) { userId, key ->
                // The switch as it applies to the user: zone, territory, division, wing, then global (s9.5 scopes G W D T Z).
                runCatching {
                    val chain = db.jdbi.withHandle<List<com.aktcl.aron.backend.config.ScopeNode>, Exception> { h ->
                        h.createQuery(
                            """
                            SELECT z.id, t.id, dv.id, dv.wing_id FROM app.app_user u
                            JOIN app.zone z ON z.id = COALESCE(u.home_zone_id, (SELECT r.zone_id FROM app.route_assignment a JOIN app.route r ON r.id = a.route_id
                                WHERE a.user_id = u.id AND a.kind = 'primary' AND a.valid_from <= current_date AND (a.valid_to IS NULL OR a.valid_to > current_date) ORDER BY a.valid_from DESC LIMIT 1))
                            JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id
                            WHERE u.id = :u
                            """.trimIndent(),
                        ).bind("u", userId).map { rs, _ ->
                            listOf(com.aktcl.aron.backend.config.ScopeNode("zone", rs.getLong(1)), com.aktcl.aron.backend.config.ScopeNode("territory", rs.getLong(2)),
                                com.aktcl.aron.backend.config.ScopeNode("division", rs.getLong(3)), com.aktcl.aron.backend.config.ScopeNode("wing", rs.getLong(4)))
                        }.findOne().orElse(emptyList())
                    } + com.aktcl.aron.backend.config.ScopeNode("global", 0)
                    (configResolver.resolve(key, chain, clock.now()).value as kotlinx.serialization.json.JsonPrimitive).content == "true"
                }.getOrDefault(false)
            }
            // D-TSO-MAN-62 (one mechanism): after a committed change of the late-sale policy, ONE config_pull (CONFIG only, spread by
            // cfg.ops.config_pull_spread_s) goes to the SR and AMO phones of the closed zone-days (LatePolicyPush), so a phone
            // locked under quarantine unlocks with the change, and a quarantine set after the close locks it.
            val latePolicyPush = com.aktcl.aron.backend.sync.LatePolicyPush(db, com.aktcl.aron.backend.notify.ConfigPullPush(db, config, push), clock)
            configService.committed = com.aktcl.aron.backend.config.ConfigCommitListener { _, keys -> latePolicyPush.onConfigCommitted(keys) }
            val sync = SyncDeps(BundleService(db, config, SqlRoutePlanner(db, geo, config), clock, reach = reach, tutorialLink = { path, date -> tutorialReadLink(blob, path, date) }), guard, ingestService(db, config, reach, clock, generation::current, push, extraRecordHandlers), db, config, clock)
            ingestForReview = sync.ingest
            val hikari = db.write as? com.zaxxer.hikari.HikariDataSource
            val admission = com.aktcl.aron.backend.analytics.AdmissionControl(
                ingestCapacity = runCatching { config.int("cfg.api.inflight_batches_per_replica") }.getOrDefault(64),
                dbWaiting = { hikari?.hikariPoolMXBean?.threadsAwaitingConnection ?: 0 }, readQueueWaitMs = 4_000,
            )
            // D-MDM-01: the MDM section and the phone's command channel. It follows the one device-management switch (its own ARON_MDM_ENABLED is retired:
            // the device_command migration landed as V0102); while parked its routes answer 404 like the rest (DeviceManagement.PARKED_PREFIXES).
            val mdm = MdmDeps(
                MdmService(db, keys, deviceEnrolment.service, clock, MdmPush { deviceId ->
                    val tokens = db.jdbi.withHandle<List<Pair<Long, String>>, Exception> { h ->
                        h.createQuery("SELECT id, token FROM app.push_token WHERE device_id = :d AND revoked_at IS NULL ORDER BY id").bind("d", deviceId).map { rs, _ -> rs.getLong(1) to rs.getString(2) }.list()
                    }
                    push.broadcast(tokens) { mapOf("kind" to "mdm_nudge") }   // no business data; the phone pulls the command itself
                }),
                deviceEnrolment, guard, grants = com.aktcl.aron.backend.analytics.mdm.ModuleGrants, enabled = config.deviceManagement,
            )
            return Wiring(clock, config, db, generation::current, s.build, mount = {
                authRoutes(auth)
                outletRoutes(outlets)
                dashboardRoutes(dashboards)
                nationalDashboardRoutes(national)
                appTeamRoutes(team)
                amoTeamRoutes(team, AmoTeamReads(db, clock) { config.bool("cfg.sale.journey_repeat_sale_enabled") })
                dailyTrackingRoutes(tracking)
                opsRoutes(ops)
                deviceRoutes(deviceEnrolment)
                mdmRoutes(mdm)
                reportRoutes(reports)
                configAdminRoutes(configDeps)
                configDeltaRoutes(deltaDeps)
                deviceOtpRoutes(otpDeps)
                auditReadRoutes(AuditReadDeps(db, guard, clock))
                deviceReplaceRoutes(otpDeps)
                visitPlanRoutes(VisitPlanDeps(db, reach, config, guard, clock))
                callTargetsRoutes(CallTargetsDeps(db, reach, config, configResolver, guard, clock))
                callPhotoReviewRoutes(CallPhotoReviewDeps(db, reach, guard, clock))
                callDetailRoutes(com.aktcl.aron.backend.sync.CallDetailDeps(db, reach, guard, clock))
                routeAssignmentRoutes(RouteAssignmentsDeps(db, reach, guard, clock))
                leaveRoutes(LeaveDeps(db, reach, config, guard, clock, nudger = push)) // tso-manual B3: push after a leave decision (D-TSO-MAN-26)
                tutorialRoutes(TutorialsDeps(db, blob, guard))
                supportUploadRoutes(SupportUploadDeps(db, blob, config, guard, clock))
                feedbackRoutes(FeedbackDeps(db, reach, config, guard, clock))
                dataVoidRoutes(DataVoidDeps(db, reach, guard, clock, com.aktcl.aron.backend.platform.DayInputsChanged { h, routes, date -> com.aktcl.aron.backend.sync.DayStates.recountLateAfterSubmit(h, routes, date) }))
                entryUnlockRoutes(EntryUnlockDeps(db, reach, config, guard, clock))
                duesAdjustmentRoutes(DuesAdjustmentDeps(db, reach, guard, clock))
                // D-APPROVAL-CORE-01: ONE maker-checker engine. A module plugs in by registering its ApprovalSubject here (the registry is closed once the routes are built).
                val approvals = ApprovalEngine(db, ApprovalRegistry().register(RouteTargetCommitSubject(clock, config, reach)).register(TerritoryTargetSetSubject(clock, config, reach)).register(TerritoryTargetReviseSubject(clock, config, reach)).register(RouteKpiTargetCommitSubject(clock, config, reach))
                    .register(SupervisorTargetCommitSubject(clock, config, reach)).register(TargetRevisionSubject(clock, config, reach)).register(SalesPlanChangeSubject(clock, config, reach)).register(AsthaTargetUploadSubject(clock, config, reach)).register(CampaignPublishSubject(clock)).register(AudiencePublishSubject(clock)).register(KpiDefCommitSubject(clock)).register(ProgrammeActivationSubject(clock)).register(GiftChangeSubject(blob)), reach, clock)
                approvalRoutes(ApprovalDeps(approvals, guard))
                routeTargetRoutes(RouteTargetDeps(db, guard, clock, approvals, config, reach))
                routeKpiTargetRoutes(RouteTargetDeps(db, guard, clock, approvals, config, reach))
                supervisorTargetRoutes(RouteTargetDeps(db, guard, clock, approvals, config, reach))
                territoryTargetSetRoutes(RouteTargetDeps(db, guard, clock, approvals, config, reach))   // lane targets-parity (owner ruling 2): the territory target set, its workbook and the Target Allocation Report
                levelTargetRoutes(RouteTargetDeps(db, guard, clock, approvals, config, reach))   // lane target-portal-2 (D-TARGET-PORTAL-10): wing, division, territory and zone targets, their revisions and the decision
                kpiRegistryRoutes(KpiRegistryDeps(db, guard, clock, approvals))   // lane kpi-registry (D-KPI-REG-01): the KPI registry admin, versioned and approved through the engine
                backfillMatchRoutes(BackfillMatchDeps(db, reach, guard, sync.ingest?.let { svc ->
                    BackfillMatcher { qid, resolver, why ->
                        val m = svc.matchBackfill(qid, resolver, why)
                        BackfillMatchOut(m.paperMemoId, m.paperMemoUuid, m.released, m.keptOpen, m.voidedPaperVisitUuid, m.phoneVisitUuid)
                    }
                }, clock))
                paperBackfillRoutes(PaperBackfillDeps(db, guard, sync.ingest?.let { svc ->
                    PaperIngest { actor, forUser, entry, recs ->
                        val r = svc.ingestManual(actor, forUser, entry, recs)
                        PaperIngestResult(r.acks.map { PaperAck(it.client_uuid, it.type, it.status, it.code, it.server_id) }, r.duplicateMemoNo, r.stored)
                    }
                }, clock))
                webEntryRoutes(WebEntryDeps(db, reach, config, guard, clock))
                adminContentRoutes(AdminContentDeps(db, blob, config, guard, clock))
                adminMasterRoutes(AdminMasterDeps(db, geo, reach, guard, PasswordHasher()::hash, clock, config = config, approvals = approvals))
                adminProductsRoutes(AdminProductsDeps(db, guard, clock, blob))
                adminPricesRoutes(AdminPricesDeps(db, config, guard, clock))
                adminOffersRoutes(AdminOffersDeps(db, reach, guard, clock))
                adminCampaignsRoutes(AdminCampaignsDeps(db, reach, guard, clock, approvals))   // promo-portal: campaigns, published through the approval engine (V0305, contract 1.53.0)
                adminAudiencesRoutes(AdminAudiencesDeps(db, reach, guard, clock, approvals))   // lane audience-rules: audience definitions, versions and frozen membership (V0337, contract 1.57.0)
                adminLoyaltyRoutes(AdminLoyaltyDeps(db, reach, guard, blob, clock, approvals = approvals))
                asthaTargetUploadRoutes(AsthaTargetUploadDeps(db, reach, config, guard, clock, approvals))   // loyalty train 3: putAsthaTargets
                programmeReadRoutes(ProgrammeReadDeps(db, config, reach, guard, clock))   // loyalty train 3: the three online reads
                configToolRoutes(toolsDeps)
                configPermissionRoutes(permDeps)
                configPublicRoutes(publicDeps)
                releaseAdminRoutes(ReleaseAdminDeps(ReleaseAdmin(db, configResolver, clock), guard))
                syncRoutes(sync)
                taskRoutes(com.aktcl.aron.backend.sync.TaskDeps(com.aktcl.aron.backend.sync.TaskService(db, reach, clock, push), guard))
                dayRoutes(com.aktcl.aron.backend.sync.DayDeps(guard, com.aktcl.aron.backend.sync.DayService(db, config, reach, sync.ingest!!, clock, nudger = push))) // tso-manual B3: push day_final_submitted
                memoRoutes(com.aktcl.aron.backend.sync.MemoDeps(db, reach, guard, clock))
                nearbyRoutes(com.aktcl.aron.backend.sync.NearbyDeps(db, config, reach, guard, clock))
                riskSignalRoutes(com.aktcl.aron.backend.sync.RiskSignalDeps(db, config, reach, guard, clock))
                mediaRoutes(MediaDeps(db, { path, max, until -> blob.writeSas(path, max, until) }, guard, clock, blobs.photoWriter, reach, blobs.photoRead, blobs.imageRead))
                pushRoutes(com.aktcl.aron.backend.notify.PushDeps(db, config, guard, clock))
                notificationRoutes(com.aktcl.aron.backend.notify.NotificationDeps(db, config, reach, push, guard, clock))
                inboxRoutes(com.aktcl.aron.backend.notify.InboxDeps(db, guard, clock)) // tso-manual B1
                supportTicketRoutes(com.aktcl.aron.backend.masterdata.SupportTicketDeps(db, config, push, guard, clock)) // tso-manual B1
                com.aktcl.aron.backend.analytics.TargetAchievementDeps(com.aktcl.aron.backend.analytics.TargetAchievementService(db, config, clock), reach, guard, clock).install(this)   // tso-manual B2
                com.aktcl.aron.backend.analytics.DashboardKpiDeps(com.aktcl.aron.backend.analytics.DashboardKpiService(db, clock), reach, guard, clock,
                    com.aktcl.aron.backend.analytics.NationalCardCache(if (cardCacheSeconds > 0) KPI_CACHE_MS else 0)).install(this)   // portal-target-kpi (contract 1.29.0)
                com.aktcl.aron.backend.analytics.KpiPayoutDeps(com.aktcl.aron.backend.analytics.KpiPayoutService(db, clock), reach, guard, clock).install(this)   // lane kpi-payout (contract 1.65.0)
                com.aktcl.aron.backend.analytics.PromotionReportDeps(com.aktcl.aron.backend.analytics.PromotionReportService(db, clock), reach, guard, clock).install(this)   // S-PROMO1 (contract 1.30.0)
            }, frontDoorId = s.frontDoorId, admission = admission, cachedGeneration = generation::cached,
                isolation = com.aktcl.aron.backend.platform.RequestIsolation.forPools(s.dbPoolMax, s.dbReadUrl?.let { s.dbReadPoolMax }),
                securityEvents = securityEvents, securityStore = securityStore, waitingSweep = com.aktcl.aron.backend.sync.WaitingChildSweepJob(sync.ingest!!, config))
        }
    }
}

/**
 * The MFA key ring, current first (F-WEB-043): Key Vault `aron-mfa-key` and its previous value (base64, at least 32
 * bytes each), then the key derived from the token signing key, so enrolments made before a dedicated key existed stay
 * readable. A malformed key stops the start-up rather than sealing secrets nobody can open later.
 */
internal fun mfaKeyRing(s: Settings, keys: com.aktcl.aron.backend.platform.JwtKeys): List<ByteArray> {
    fun decode(name: String, v: com.aktcl.aron.backend.platform.Secret?): ByteArray? = v?.let {
        val b = runCatching { java.util.Base64.getDecoder().decode(it.reveal().trim()) }.getOrNull()
        if (b == null || b.size < 32) throw com.aktcl.aron.backend.platform.SettingsException("$name must be base64 of at least 32 random bytes")
        b
    }
    return listOfNotNull(decode("ARON_MFA_KEY", s.mfaKey), decode("ARON_MFA_KEY_PREVIOUS", s.mfaKeyPrevious), keys.derivedSecret("aron-mfa-totp-v1"))
}

/**
 * Row 3 brand scope (D-ROLES-02, docs/34 s1): the brand node ids of a BRAND caller from `app.user_brand_scope`, read live
 * so a revoked brand stops at the next request; null (the dashboard answers 403) for a BRAND user with no brand or before
 * the table is deployed, and null for every other level (no product restriction).
 */
internal fun brandScope(grants: com.aktcl.aron.backend.platform.PortalGrants): BrandScopeResolver = BrandScopeResolver { userId, role ->
    if (role != com.aktcl.aron.contract.Role.BRAND || !grants.live()) null else grants.brands(userId).toSet().ifEmpty { null }
}

/**
 * The link of a tutorial blob in the bundle of [date]: a read URL whose window is fixed by the date (the day before to three days after, UTC), so the same
 * date always gives the same text and equal bundle content keeps one version. Where storage is not configured the issuer throws and the section skips the row.
 */
internal fun tutorialReadLink(blob: BlobSasIssuer, blobPath: String, date: java.time.LocalDate): String? =
    blob.readUrlBetween(blobPath, date.minusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), date.plusDays(3).atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
