package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.DayPlan
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ResponseJson
import com.aktcl.aron.backend.platform.RouteDayPlan
import com.aktcl.aron.backend.platform.RoutePlanner
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.CodeListKey
import com.aktcl.aron.contract.ConfigScopeType
import com.aktcl.aron.contract.ContractInfo
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.ForceSaleLimit
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64

/**
 * Builds the day bundle of a user for a business date (F-API-005, docs/24 s4.10) and records the two facts the first
 * bundle of a day carries: the route-day rows of the user's routes exist with `target_outlets` frozen (s12.4), and the
 * route-days move to `logged_in` (s4.9; a pre-fetch for a later date never does).
 *
 * `bundle_version` is `<date>:<seq>` where `seq` is a 9-digit digest of the bundle content without its meta, so equal
 * content always has the same version on every replica and any change of content changes it (ETag, 304). The
 * pre-generated Blob snapshots of s4.10 are the worker's (F-SYS-067); this builds on request.
 *
 * Deferred programmes (docs/27): `offers` and `programme_flags` stay empty (`targets`, `achievement_mtd` and `calendar` are filled per route by [SrTargets], N-2), `programmes`
 * is null.
 */
class BundleService(
    private val db: Database,
    private val config: ServerConfig,
    private val planner: RoutePlanner,
    private val clock: AronClock = AronClock.SYSTEM,
    private val fingerprints: FingerprintCache = FingerprintCache(),
    /** F-AMO-044: resolves the AMO and TSO reach for the zone-wide outlets and the `supervisor` section; null leaves both off. */
    private val reach: ReachResolver? = null,
    /**
     * The link text of a tutorial blob for a bundle of [LocalDate] (the `tutorials` section): the wiring passes a read URL with a window fixed by the date, so the
     * same bundle date gives the same links and equal content keeps one version. The default (no storage: tests, local runs) leaves the stored path unusable, so
     * the section is empty until a real issuer is wired.
     */
    private val tutorialLink: (blobPath: String, date: LocalDate) -> String? = { _, _ -> null },
) {
    /** F-AMO-044: pages of a bundle version stay servable for a few minutes (a syncing sale moves the seq; a page is not a rebuild). */
    private val pageCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Result, Instant>>()

    /** [bundle] is what the wire carries (paged sections emptied); [full] holds every row (pages, delta). */
    data class Result(
        val bundle: Bundle, val version: String, val full: Bundle = bundle, val seq: Long = 0,
        /** The route-days the bundle carries (F-SYS-025 download log); none for a pre-fetch. */
        val routeIds: List<Long> = emptyList(), val date: LocalDate? = null,
    )

    private data class UserRow(
        val id: Long, val username: String, val fullName: String, val role: String, val designation: String?, val locale: String,
        val homeZoneId: Long?,
    )

    private data class GeoChain(val zoneId: Long, val territoryId: Long, val divisionId: Long, val wingId: Long) {
        fun dayPlan() = DayPlan.ZoneChain(zoneId, territoryId, divisionId, wingId)
    }

    /**
     * What the worker builds for [userId] at 22:00 on [today]: the phone binding whose bundle it pre-builds (the user's lowest active
     * `bind_ordinal`, so `user.bind_ordinal` and device-scoped config match that phone's digest) and the dates a phone will ask for
     * (tomorrow, and the next working day when that is later: Thursday night also covers Saturday).
     */
    fun prebuildPlan(userId: Long, today: LocalDate): Pair<Long?, List<LocalDate>> {
        val now = clock.now()
        val user = db.jdbi.withHandle<UserRow, Exception> { h -> loadUser(h, userId) }
        val home = user.homeZoneId?.let { z -> db.jdbi.withHandle<Map<Long, GeoChain>, Exception> { h -> chains(h, listOf(z)) }[z] }
        val cfg = db.jdbi.withHandle<ScopedConfig, Exception> { h -> ScopedConfig.load(h, now, now) }
        val roleOrdinal = db.jdbi.withHandle<Long?, Exception> { h ->
            h.createQuery("SELECT ordinal FROM app.role_def WHERE role = :r").bind("r", user.role).mapTo(Long::class.java).findOne().orElse(null)
        }
        val chain = ScopedConfig.Chain.of(
            ConfigScopeType.ROLE to roleOrdinal, ConfigScopeType.WING to home?.wingId, ConfigScopeType.DIVISION to home?.divisionId,
            ConfigScopeType.TERRITORY to home?.territoryId, ConfigScopeType.ZONE to home?.zoneId, ConfigScopeType.USER to user.id,
        )
        val weekend = weekendOf(cfg, chain)
        val device = db.jdbi.withHandle<Long?, Exception> { h ->
            h.createQuery("SELECT device_id FROM app.device_binding WHERE user_id = :u AND status = 'active' ORDER BY bind_ordinal, bound_at DESC LIMIT 1")
                .bind("u", userId).mapTo(Long::class.java).findOne().orElse(null)
        }
        val tomorrow = today.plusDays(1)
        return device to listOf(tomorrow, nextWorkingDay(today, home, weekend)).distinct()
    }

    /** [prebuild] (the worker's pre-generation) never records a download: it only creates the day's rows and the snapshot, like a pre-fetch. */
    fun bundle(p: AronPrincipal, forDate: LocalDate?, appVersion: String?, prebuild: Boolean = false): Result {
        val now = clock.now()
        val today = BusinessDate.of(now.toEpochMilli()).toJavaLocalDate()
        val user = db.jdbi.withHandle<UserRow, Exception> { h -> loadUser(h, p.userId) }
        val home = user.homeZoneId?.let { z -> db.jdbi.withHandle<Map<Long, GeoChain>, Exception> { h -> chains(h, listOf(z)) }[z] }
        val horizonDays = config.int("cfg.sys.schedule_horizon_days").coerceIn(0, 31)
        val until = now.plusSeconds(horizonDays * 86_400L)
        val cfg = db.jdbi.withHandle<ScopedConfig, Exception> { h -> ScopedConfig.load(h, now, until) }
        val roleOrdinal = db.jdbi.withHandle<Long?, Exception> { h ->
            h.createQuery("SELECT ordinal FROM app.role_def WHERE role = :r").bind("r", user.role).mapTo(Long::class.java).findOne().orElse(null)
        }
        val userChain = ScopedConfig.Chain.of(
            ConfigScopeType.ROLE to roleOrdinal, ConfigScopeType.WING to home?.wingId, ConfigScopeType.DIVISION to home?.divisionId,
            ConfigScopeType.TERRITORY to home?.territoryId, ConfigScopeType.ZONE to home?.zoneId, ConfigScopeType.USER to user.id,
            ConfigScopeType.DEVICE to p.deviceId,
        )
        val weekend = cfg.value("cfg.calendar.weekend_days", userChain)?.let { v -> runCatching { v.jsonArray.mapNotNull { it.jsonPrimitive.intOrNull }.filter { it in 1..7 } }.getOrNull() }
            ?.toSet() ?: DayPlan.DEFAULT_WEEKEND

        val date = forDate ?: today
        if (date.isBefore(today)) throw badFor("for must not be before today ($today)")
        if (date.isAfter(today)) {
            val next = nextWorkingDay(today, home, weekend)
            if (date.isAfter(next)) throw badFor("for must be at most the next working day ($next)")
        }
        val prefetch = date.isAfter(today) || prebuild
        val plans = db.jdbi.withHandle<List<RouteDayPlan>, Exception> { h -> withScopedWeekend(h, planner.routesFor(user.id, date), date, cfg, roleOrdinal, user.id) }

        val dayStates = db.jdbi.inTransaction<Map<Long, DayRow>, Exception> { h ->
            versionGate(h, p, plans, date, appVersion)
            recordFirstBundle(h, user.id, plans, date, prefetch, now)
            loadDayStates(h, plans.map { it.routeId }, date)
        }

        val configVersion = config.configVersion() // one read: config.version and device_policy_version agree
        val bidiKpiAllowed = bidiKpiAllowed(appVersion)
        // B2 of the T1 review: ONE read-only REPEATABLE READ transaction around EVERY memo-derived read of the bundle (route figures, outlet stats, the programmes section, the open memos...), so a memo
        // that commits while the bundle is built is in all of them or in none. The inner transactions of routeSnapshots and of the programmes section join this one (same isolation level). The Astha
        // section keeps its landed rule (a live snapshot through today), now taken inside this same snapshot.
        // C3 of the confirming check: everything that goes through a PROCESS-WIDE CACHE (the reach resolver, the server config) is resolved BEFORE the snapshot opens, on its own handle, and passed in
        // as values: a loader that ran inside the snapshot could publish data as old as the snapshot to a shared cache after a newer admin change was committed and loaded (stale scope or config for others).
        val supReach = if (reach != null && SupervisorBundle.isSupervisor(p.role)) reach.reach(user.id, p.role, p.scopeVersion, date) else null
        val progReach = supReach ?: reach?.reach(user.id, p.role, p.scopeVersion, date)   // the caller's reach for the programme scope (an SR's is ownRecordsOnly: no zone reach)
        val memoSeqBlock = config.int("cfg.memo.seq_block_size").coerceIn(100, 999)
        val bundle = db.jdbi.withHandle<Bundle, Exception> { h0 -> h0.inTransaction<Bundle, Exception>(org.jdbi.v3.core.transaction.TransactionIsolationLevel.REPEATABLE_READ) { h ->
            inSnapshot.set(true)
            try {
            h.execute("SET TRANSACTION READ ONLY")
            val own = routeSnapshots(h, user.id, plans, date, dayStates, cfg, roleOrdinal, now = now)
            betweenReads?.invoke(h)
            // F-AMO-044: the AMO (and the TSO) also carries every route of the zone (outlets for a Control Call anywhere in airplane mode).
            val zonePlans = if (supReach != null) SupervisorBundle.zoneRoutePlans(h, supReach, plans.map { it.routeId }.toSet()) else emptyList()
            // The AMO and the TSO carry the outlets of every route of their zones (the TSO's login snapshot, F-TSO-027, lead
            // ruling 2026-10-18): same builder, scope from the token, paged above cfg.bundle.page_threshold_rows like any section.
            val zoneRoutes = if (supReach != null && (p.role == Role.AMO || p.role == Role.TSO)) routeSnapshots(h, user.id, zonePlans, date, emptyMap(), cfg, roleOrdinal, zoneIds = supReach.zoneIds.toList(), now = now) else emptyList()
            val routes = (own + zoneRoutes).let { all -> if (bidiKpiAllowed) all else all.map { r -> r.kpi?.let { k -> r.copy(kpi = withoutBidiRow(k)) } ?: r } }
            // The routes whose Astha target rows the programmes section carries. An SR's and a TSO's are their own routes (unchanged). The AMO has no route of his own to sell on: his are every route of his
            // zone(s), derived above from the token's reach (D-OWNER-FOLLOW-APSIS-01, item 38: the read-only Astha tile). Never a list from the phone. The same cap (MAX_ASTHA_ROWS) and truncated flags apply.
            val programmeRouteIds = (own.map { it.route_id } + if (p.role == Role.AMO) zoneRoutes.map { it.route_id } else emptyList()).distinct()
            // Contract 1.16.0 caps (600 clusters, 400 outlets of stats): beyond them the rows are cut in a fixed order and the section says so (`*_truncated`), never an over-long section.
            val clustersCapped = if (p.role == Role.SR) clusters(h, own).capped(MAX_CLUSTERS) else Capped(emptyList(), false)
            val statsCapped = if (p.role == Role.SR) outletSkuStats(h, own.flatMap { r -> r.outlets.map { it.outlet_id } }, date, SrMemoFigures.through(date, now)).capped(MAX_STATS_OUTLETS) else Capped(emptyList(), false)
            val zones = (plans.map { it.zoneId } + listOfNotNull(user.homeZoneId)).distinct()
            // D-OWNER-PROMO-01 (S-PROMO1): the live offers of the caller's geography, for the phone to compute the memo offer line offline (SR only; the others never sell).
            val servedOffers = if (p.role != Role.SR) emptyList() else PromoOffers.activeFor(h, date, date.plusDays(horizonDays.toLong()), plans.map { it.routeId })
            Bundle(
                meta = PLACEHOLDER_META,
                user = BundleUser(
                    user_id = user.id, username = user.username, full_name = user.fullName, role = user.role, designation = user.designation,
                    locale = if (user.locale == "en") "en" else "bn", bind_ordinal = bindOrdinal(h, p),
                    memo_seq_block_size = memoSeqBlock,
                    zone_id = user.homeZoneId, territory_id = home?.territoryId,
                    geography = (user.homeZoneId ?: plans.firstOrNull()?.zoneId)?.let { geographyOf(h, it) },
                    consents = ConsentRecords.accepted(h, user.id),
                ),
                config = ResolvedConfig(configVersion, cfg.deviceValues(userChain) + labGrant(h, p.deviceId, now), cfg.deviceScheduled(userChain, until)),
                code_lists = codeLists(h, date, user.role), // tso-manual B3: a code limited by attrs.roles reaches those roles only
                products = products(h),
                prices = prices(h, date, date.plusDays(horizonDays.toLong())),
                offers = servedOffers.map { PromoOffers.json(it) },
                calendar = CalendarSection(weekend.sorted(), holidays(h, date, date.plusDays(horizonDays.toLong()), zones)),
                templates = emptyList(),
                routes = routes,
                tasks = tasks(h, user.id),
                surveys = BundleContent.surveys(h, user.role, date),
                rubrics = newestRubricPerKind(BundleContent.rubrics(h, user.role)), // tso-manual B3: one active rubric per kind (F2's note, D-B3-24)
                supervisor = supReach?.let { SupervisorBundle.section(h, user.id, p.role, it, date, (plans.map { r -> r.routeId } + zonePlans.map { r -> r.routeId }).distinct()) },
                reason_texts = ReasonTexts.ALL,
                device_policy_version = configVersion,
                programmes = h.inTransaction<kotlinx.serialization.json.JsonObject?, Exception>(org.jdbi.v3.core.transaction.TransactionIsolationLevel.REPEATABLE_READ) { th ->   // on the handle already held (the PRIMARY), never Jdbi's thread-scoped reuse
                    // ONE read-only snapshot on the PRIMARY for every figure of the section (never a replica): the figures include every memo of this user whose sync acknowledgement was sent
                    // before this request was received (the request file, the single phone rule). B1/B2 of the Opus pass.
                    th.execute("SET TRANSACTION READ ONLY")
                    BundleProgrammes.section(
                    th, progReach, programmeRouteIds, routes.flatMap { r -> r.outlets.map { it.outlet_id } }.toSet(), date,
                    BundleProgrammes.Flags(
                        loyalty = cfg.value("cfg.flag.loyalty_ui", userChain)?.jsonPrimitive?.booleanOrNull ?: true,
                        astha = cfg.value("cfg.flag.astha_ui", userChain)?.jsonPrimitive?.booleanOrNull ?: true,
                        superstar = cfg.value("cfg.flag.superstar_ui", userChain)?.jsonPrimitive?.booleanOrNull ?: true,
                    ),
                    cfg.value("cfg.astha.quarter_start_month", userChain)?.jsonPrimitive?.intOrNull ?: 1,
                    { SrStar.Limits.read(th, now) },
                )
                },
                content = BundleContent.content(h, date, date.plusDays(horizonDays.toLong()), routes.flatMap { r -> r.outlets.map { it.outlet_id } }.toSet()),
                tutorials = BundleTutorials.forRole(h, user.role) { path -> tutorialLink(path, date).orEmpty() }, // F-SR-048: the active tutorials of the caller's role (the same rows as GET /v1/tutorials)
                clusters = clustersCapped.rows,
                clusters_truncated = clustersCapped.truncated,
                outlet_sku_stats = statsCapped.rows,
                outlet_sku_stats_truncated = statsCapped.truncated,
                // Contract 1.57.0 (lane audience-rules): the frozen membership of every audience a served offer names, cut to the outlets of this bundle's routes; null (key absent) when there is none.
                audiences = PromoOffers.audienceSections(h, servedOffers, routes.flatMap { r -> r.outlets.map { it.outlet_id } }),
            )
            } finally { inSnapshot.set(false) }
        } }
        val seq = snapshotSeq(user.id, date, bundle)
        val version = "$date:$seq"
        fingerprints.putIfAbsent(user.id, date, seq) { BundleFingerprint.of(bundle) }
        val paged = BundlePaging.paged(bundle, pageThreshold(), pageRows())
        val meta = BundleMeta(
            bundle_version = version, valid_for_business_date = date.toString(), generated_at = now.wire(), server_time = clock.now().wire(),
            user_id = user.id, role = user.role, config_version = bundle.config.config_version, schema_version = ContractInfo.SCHEMA_VERSION,
            cursor = cursor(date, seq, now), is_prefetch = prefetch, paged_sections = paged,
        )
        val result = Result(BundlePaging.strip(bundle, paged).copy(meta = meta), version, bundle.copy(meta = meta), seq,
            if (prefetch) emptyList() else plans.map { it.routeId }.distinct(), date)
        if (paged.isNotEmpty()) cachePages(p, result, now)
        return result
    }

    /**
     * The lab exemption of THIS phone (D-OWNER-MDM-02 iii): the server-signed grant stored with the unexpired row, as the device-scoped value
     * [LAB_GRANT_KEY]. Absent when there is none, which is how the phone learns the grant was withdrawn. The token is stored (signed once when
     * granted), so equal content gives an equal bundle (ETag, snapshot, delta); it is not a secret, it only verifies on the phone it names.
     * It rides in `config.values` but is not a registry key: the config delta never carries it, only a full bundle does.
     */
    private fun labGrant(h: org.jdbi.v3.core.Handle, deviceId: Long?, now: Instant): List<ResolvedConfigValue> {
        if (deviceId == null) return emptyList()
        val token = h.createQuery("SELECT grant_token FROM app.device_lab_exemption WHERE device_id = :d AND expires_at > :n AND grant_token IS NOT NULL").bind("d", deviceId).bind("n", java.sql.Timestamp.from(now)).mapTo(String::class.java).findOne().orElse(null) ?: return emptyList()
        return listOf(ResolvedConfigValue(LAB_GRANT_KEY, kotlinx.serialization.json.JsonPrimitive(token), "device", deviceId, null, null, null, false, null))
    }

    private fun pageKey(p: AronPrincipal, version: String) = "${p.userId}|${p.scopeVersion}|$version"

    /**
     * Keeps the full bundle of a paged version for [PAGE_CACHE_TTL_S] seconds: at most two versions per user and about
     * [PAGE_CACHE_BUDGET_ROWS] paged rows in all (an 11,000-outlet AMO bundle is MBs as objects); the oldest entries go first.
     */
    private fun cachePages(p: AronPrincipal, r: Result, now: Instant) = synchronized(pageCache) {
        fun rows(e: Result) = e.bundle.meta.paged_sections.sumOf { it.rows }
        pageCache.entries.removeIf { it.value.second.isBefore(now.minusSeconds(PAGE_CACHE_TTL_S)) }
        val mine = pageCache.entries.filter { it.key.startsWith("${p.userId}|") }.sortedBy { it.value.second }
        mine.dropLast(1).forEach { pageCache.remove(it.key) } // the newest earlier version stays: a download in progress finishes
        while (pageCache.isNotEmpty() && pageCache.values.sumOf { rows(it.first) } + rows(r) > PAGE_CACHE_BUDGET_ROWS) {
            pageCache.entries.minByOrNull { it.value.second }?.let { pageCache.remove(it.key) }
        }
        pageCache[pageKey(p, r.version)] = r to now
    }

    private fun pageThreshold(): Int = runCatching { config.int("cfg.bundle.page_threshold_rows") }.getOrDefault(2000).coerceIn(500, 10_000)

    /** `cfg.bundle.page_rows` (200..5000), at most the 2000 rows a `BundlePage` may carry. */
    private fun pageRows(): Int = runCatching { config.int("cfg.bundle.page_rows") }.getOrDefault(1000).coerceIn(200, 2000)

    /**
     * GET /v1/sync/delta (F-API-005, F-SYS-007): the change from the snapshot the cursor names to the bundle of now, for
     * the cursor's business date. A delta is a bundle request of that date (s4.9: it marks `logged_in` like 200 and 304).
     * Null means 304 (same snapshot, no new resolutions). 409 for a cursor of another date than `for` (default today),
     * 410 for one older than `cfg.bundle.delta_max_age_h` or whose snapshot this replica cannot diff against.
     */
    fun delta(p: AronPrincipal, sinceRaw: String?, forDate: LocalDate?, appVersion: String? = null): BundleDeltaDto? {
        val since = DeltaCursor.parse(sinceRaw)
        val now = clock.now()
        val today = BusinessDate.of(now.toEpochMilli()).toJavaLocalDate()
        val date = forDate ?: today
        if (since.date != date || since.date.isBefore(today)) {
            throw ApiProblem(ProblemCode.ERR_BUNDLE_NEW_BUSINESS_DATE, "the cursor is for ${since.date}; fetch the bundle for $date")
        }
        val maxAgeH = runCatching { config.int("cfg.bundle.delta_max_age_h") }.getOrDefault(72).coerceIn(24, 168).toLong()
        if (since.at.isBefore(now.minusSeconds(maxAgeH * 3600))) throw expired("the cursor is older than $maxAgeH h")
        val r = bundle(p, date, appVersion) // the version gate of a new date applies as to the bundle
        val resolutions = db.jdbi.withHandle<List<Resolution>, Exception> { h -> resolutionsAfter(h, p.userId, since.at, now) }
        if (r.seq == since.seq && resolutions.isEmpty()) return null
        val body = if (r.seq == since.seq) DeltaDiff.Body(emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        else fingerprints.get(p.userId, date, since.seq)?.let { DeltaDiff.diff(it, r.full) } ?: throw expired("fetch the full bundle")
        return BundleDeltaDto(
            meta = DeltaMeta(r.version, sinceRaw!!, r.bundle.meta.cursor, date.toString(), r.bundle.meta.config_version, clock.now().wire()),
            sections = body.sections, code_lists = body.codeLists, templates = body.templates,
            routes_added = body.routesAdded, routes_removed = body.routesRemoved, day_states = body.dayStates, resolutions = resolutions,
            clusters = body.clusters, clusters_truncated = body.clustersTruncated, outlet_sku_stats = body.skuStats, outlet_sku_stats_truncated = body.skuStatsTruncated,
        )
    }

    /**
     * GET /v1/sync/bundle/page: one page of a section the bundle listed in `meta.paged_sections`. The snapshot is rebuilt;
     * when its content moved on (another `bundle_version`) the page is 410 and the phone restarts with the bundle.
     */
    fun page(p: AronPrincipal, versionRaw: String?, section: String?, pageRaw: String?): BundlePageDto {
        val (date, _) = BundlePaging.parseVersion(versionRaw)
            ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bundle_version must be <date>:<seq>", errors = listOf(FieldError("query.bundle_version", if (versionRaw == null) "required" else "invalid_value")))
        if (section == null || section !in SECTION_NAMES) {
            throw ApiProblem(ProblemCode.ERR_VALIDATION, "unknown section", errors = listOf(FieldError("query.section", if (section == null) "required" else "invalid_value")))
        }
        val page = pageRaw?.toIntOrNull()?.takeIf { it in 1..1000 }
            ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "page must be 1..1000", errors = listOf(FieldError("query.page", if (pageRaw == null) "required" else "out_of_range")))
        val today = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
        if (date.isBefore(today)) throw expired("the snapshot of $date is gone")
        val cached = pageCache[pageKey(p, versionRaw!!)]?.takeIf { !it.second.isBefore(clock.now().minusSeconds(PAGE_CACHE_TTL_S)) }?.first
        val r = cached ?: bundle(p, date, null)
        if (r.version != versionRaw) throw expired("the bundle changed; fetch it again")
        val paged = r.bundle.meta.paged_sections.firstOrNull { it.section == section }
            ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "section $section is not paged in this bundle")
        if (page > paged.pages) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "section $section has ${paged.pages} pages")
        return BundlePageDto(r.version, section, page, paged.pages, BundlePaging.page(BundlePaging.rows(r.full, section), page, pageRows()))
    }

    private fun expired(why: String) = ApiProblem(ProblemCode.ERR_BUNDLE_CURSOR_EXPIRED, why)

    /** Decisions on the user's quarantined records since the cursor (the same rows the batch response carries). */
    private fun resolutionsAfter(h: Handle, userId: Long, after: Instant, now: Instant): List<Resolution> = h.createQuery(
        """
        SELECT client_uuid, record_type, status, resolved_at FROM app.sync_quarantine
        WHERE user_id = :u AND status <> 'open' AND resolved_at > :since AND code <> 'payload_conflict' ORDER BY resolved_at DESC LIMIT 200
        """.trimIndent(),
    ).bind("u", userId).bind("since", OffsetDateTime.ofInstant(maxOf(after, now.minusSeconds(7 * 86_400)), ZoneOffset.UTC)).map { rs, _ ->
        Resolution(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime::class.java).toInstant().wire())
    }.list()

    /**
     * `cfg.calendar.weekend_days` is scoped (global, wing, division): `planned_today` and the target follow the weekend
     * resolved for each route's zone, the same value the bundle's calendar carries.
     */
    private fun withScopedWeekend(h: Handle, plans: List<RouteDayPlan>, date: LocalDate, cfg: ScopedConfig, roleOrdinal: Long?, userId: Long): List<RouteDayPlan> {
        if (plans.isEmpty()) return plans
        val chains = chains(h, plans.map { it.zoneId }.distinct())
        val calendar = h.createQuery("SELECT date, scope_type, scope_id, kind, selling_day FROM app.calendar_holiday WHERE date = :d AND revoked_at IS NULL")
            .bind("d", date).map { rs, _ ->
                DayPlan.CalendarEntry(rs.getObject(1, LocalDate::class.java), DayPlan.CalendarScope.valueOf(rs.getString(2).uppercase()), rs.getLong(3), rs.getString(4), rs.getBoolean(5))
            }.list()
        val active = h.createQuery("SELECT id FROM app.route WHERE id = ANY(:r) AND status = 'active'").bindArray("r", Long::class.javaObjectType, plans.map { it.routeId })
            .mapTo(Long::class.java).set()
        return plans.map { r ->
            val g = chains[r.zoneId] ?: return@map r
            val chain = ScopedConfig.Chain.of(ConfigScopeType.ROLE to roleOrdinal, ConfigScopeType.WING to g.wingId, ConfigScopeType.DIVISION to g.divisionId,
                ConfigScopeType.TERRITORY to g.territoryId, ConfigScopeType.ZONE to g.zoneId, ConfigScopeType.USER to userId)
            val weekend = weekendOf(cfg, chain)
            val planned = DayPlan.isPlanned(DayPlan.PlanRoute(r.routeId, r.visitDaysMask, g.dayPlan(), r.routeId in active), date, calendar, weekend)
            r.copy(plannedToday = planned, targetOutlets = if (planned) r.activeOutlets else 0)
        }
    }

    private fun weekendOf(cfg: ScopedConfig, chain: ScopedConfig.Chain): Set<Int> =
        cfg.value("cfg.calendar.weekend_days", chain)?.let { v -> runCatching { v.jsonArray.mapNotNull { it.jsonPrimitive.intOrNull }.filter { it in 1..7 } }.getOrNull() }
            ?.toSet() ?: DayPlan.DEFAULT_WEEKEND

    /**
     * `snapshot_seq`: with `app.bundle_snapshot` (docs/requests/backend-bundle-snapshot-table.md) a number that grows with
     * every new content of the user's date (equal content keeps its number); until the table exists, the content
     * digest. Either way equal content gives an equal version (ETag) on every replica.
     */
    private fun snapshotSeq(userId: Long, date: LocalDate, b: Bundle): Long {
        // The paging settings are server keys outside the content: a change must move the seq, so staged pages of the
        // old size are never mixed with pages of the new size under one bundle_version (BC-71 checker M1).
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(contentDigest(b)); update("|${pageThreshold()}|${pageRows()}".toByteArray())
        }.digest()
        return db.jdbi.inTransaction<Long, Exception> { h ->
            val hasTable = h.createQuery("SELECT to_regclass('app.bundle_snapshot') IS NOT NULL").mapTo(Boolean::class.java).one()
            if (!hasTable) return@inTransaction contentSeq(b)
            h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))", "bundle:$userId:$date")
            val latest = h.createQuery("SELECT snapshot_seq, content_sha256 FROM app.bundle_snapshot WHERE user_id = :u AND business_date = :d ORDER BY snapshot_seq DESC LIMIT 1")
                .bind("u", userId).bind("d", date).map { rs, _ -> rs.getLong(1) to rs.getBytes(2) }.findOne().orElse(null)
            if (latest != null && latest.second.contentEquals(digest)) return@inTransaction latest.first
            val next = (latest?.first ?: 0L) + 1
            h.createUpdate("INSERT INTO app.bundle_snapshot (user_id, business_date, snapshot_seq, content_sha256) VALUES (:u, :d, :s, :h)")
                .bind("u", userId).bind("d", date).bind("s", next).bind("h", digest).execute()
            next
        }
    }

    private fun badFor(why: String) = ApiProblem(ProblemCode.ERR_VALIDATION, why, errors = listOf(FieldError("query.for", "out_of_range")))

    private fun loadUser(h: Handle, id: Long): UserRow = h.createQuery(
        "SELECT id, username, full_name, role, designation, locale, home_zone_id FROM app.app_user WHERE id = :id",
    ).bind("id", id).map { rs, _ ->
        UserRow(rs.getLong("id"), rs.getString("username"), rs.getString("full_name"), rs.getString("role"), rs.getString("designation"),
            rs.getString("locale") ?: "bn", rs.getObject("home_zone_id") as Long?)
    }.findOne().orElseThrow { ApiProblem(ProblemCode.ERR_UNAUTHENTICATED, "unknown user") }

    private fun chains(h: Handle, zoneIds: Collection<Long>): Map<Long, GeoChain> = if (zoneIds.isEmpty()) emptyMap() else h.createQuery(
        """
        SELECT z.id, z.territory_id, t.division_id, d.wing_id FROM app.zone z
        JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE z.id = ANY(:z)
        """.trimIndent(),
    ).bindArray("z", Long::class.javaObjectType, zoneIds.toList()).map { rs, _ -> GeoChain(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)) }
        .list().associateBy { it.zoneId }

    /** The next selling day after [today] for the user's home zone (global calendar when the user has none), within 14 days. */
    private fun nextWorkingDay(today: LocalDate, home: GeoChain?, weekend: Set<Int>): LocalDate {
        val chain = home?.dayPlan() ?: DayPlan.ZoneChain(-1, -1, -1, -1)
        val calendar = db.jdbi.withHandle<List<DayPlan.CalendarEntry>, Exception> { h ->
            h.createQuery("SELECT date, scope_type, scope_id, kind, selling_day FROM app.calendar_holiday WHERE date > :a AND date <= :b AND revoked_at IS NULL")
                .bind("a", today).bind("b", today.plusDays(14)).map { rs, _ ->
                    DayPlan.CalendarEntry(rs.getObject(1, LocalDate::class.java), DayPlan.CalendarScope.valueOf(rs.getString(2).uppercase()), rs.getLong(3), rs.getString(4), rs.getBoolean(5))
                }.list()
        }
        return (1L..14L).map { today.plusDays(it) }.firstOrNull { DayPlan.isSellingDay(it, chain, calendar, weekend) } ?: today.plusDays(1)
    }

    /**
     * D-VENDOR-KPI-FOLLOW-19: does this build understand a `bidi` row of the KPI `categories`? An older SR build reads every category that is not `match` as a lighter row, so a bidi target
     * in sticks would show as lighter pieces. Only a build whose version code is at least `cfg.release.kpi_bidi_version_code` (0 = no such release yet) gets the row; an unknown or
     * unparseable version gets none. Same shape as `cfg.release.short_rep_id_version_code`.
     */
    private fun bidiKpiAllowed(appVersion: String?): Boolean {
        val release = runCatching { config.int("cfg.release.kpi_bidi_version_code") }.getOrDefault(0)
        if (release <= 0) return false
        val code = appVersion?.substringAfterLast('+', "")?.toIntOrNull() ?: return false
        return code >= release
    }

    private fun withoutBidiRow(kpi: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
        val cats = kpi["categories"] as? kotlinx.serialization.json.JsonArray ?: return kpi
        val kept = cats.filter { (it as? kotlinx.serialization.json.JsonObject)?.get("category_code")?.jsonPrimitive?.contentOrNull != "bidi" }
        return if (kept.size == cats.size) kpi else kotlinx.serialization.json.JsonObject(kpi + ("categories" to kotlinx.serialization.json.JsonArray(kept)))
    }

    /**
     * s3.7: a build below `cfg.release.min_version_code` gets 426 on a bundle for a NEW business date only; a phone
     * that already logged in on this date keeps its day (an open offline day finishes).
     */
    private fun versionGate(h: Handle, p: AronPrincipal, plans: List<RouteDayPlan>, date: LocalDate, appVersion: String?) {
        if (!p.isPhone) return
        val min = runCatching { config.value("cfg.release.min_version_code").jsonObject[p.flavour]?.jsonPrimitive?.intOrNull }.getOrNull() ?: return
        val code = appVersion?.substringAfterLast('+', "")?.toIntOrNull() ?: return
        if (code >= min) return
        val alreadyIn = plans.isNotEmpty() && h.createQuery(
            "SELECT count(*) FROM app.route_day WHERE route_id = ANY(:r) AND business_date = :d AND logged_in_at IS NOT NULL AND (assigned_user_id = :u OR acting_user_id = :u)",
        ).bindArray("r", Long::class.javaObjectType, plans.map { it.routeId }).bind("d", date).bind("u", p.userId).mapTo(Long::class.java).one() > 0
        if (!alreadyIn) throw ApiProblem(ProblemCode.ERR_APP_VERSION_UNSUPPORTED, "update the app", context = mapOf("min_version_code" to JsonPrimitive(min)))
    }

    /**
     * Creates the route-day of every route the user holds on [date] if the planning job has not (F-SYS-056), freezes
     * `target_outlets` once at the first bundle of the day (a pre-fetch shows the computed value but never freezes it)
     * and, unless this is a pre-fetch, stamps `logged_in_at` and moves `not_started` to `logged_in` (states never move
     * backwards, s4.9). The primary or cover holder is recorded whichever fetched first.
     */
    /**
     * F-SYS-025 (V0065): a full bundle download that was served (not a 304, not a delta or page, not a pre-fetch:
     * the first download is `target_frozen_at`, which a pre-fetch never sets) counts on each route-day it carries:
     * `bundle_count + 1`, `last_bundle_at` = the later of the two. Telemetry: a failure is logged, never fails the
     * download, and one short UPDATE per download.
     */
    fun recordDownload(r: Result) {
        if (r.routeIds.isEmpty() || r.date == null) return
        val at = OffsetDateTime.ofInstant(clock.now(), ZoneOffset.UTC)
        try {
            db.jdbi.useHandle<Exception> { h ->
                h.createUpdate(
                    """
                    UPDATE app.route_day SET bundle_count = bundle_count + 1, last_bundle_at = greatest(last_bundle_at, :at)
                     WHERE route_id = ANY(:r) AND business_date = :d
                    """.trimIndent(),
                ).bindArray("r", Long::class.javaObjectType, r.routeIds).bind("d", r.date).bind("at", at).execute()
            }
        } catch (e: Exception) {
            org.slf4j.LoggerFactory.getLogger("aron.sync.bundle").warn("bundle download not counted routes=${r.routeIds.size} business_date=${r.date} cause=${e.javaClass.simpleName}")
        }
    }

    private fun recordFirstBundle(h: Handle, userId: Long, plans: List<RouteDayPlan>, date: LocalDate, prefetch: Boolean, now: Instant) {
        val at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC)
        for (r in plans) {
            val cover = r.assignmentKind == "cover"
            h.createUpdate(
                """
                INSERT INTO app.route_day (route_id, business_date, planned, planned_source, assigned_user_id, acting_user_id)
                VALUES (:r, :d, :planned, :src, :assigned, :acting)
                ON CONFLICT (route_id, business_date) DO NOTHING
                """.trimIndent(),
            ).bind("r", r.routeId).bind("d", date).bind("planned", r.plannedToday).bind("src", if (cover) "cover" else "schedule")
                .bind("assigned", if (cover) null else userId).bind("acting", if (cover) userId else null).execute()
            // Who holds the route-day is recorded whoever fetched first (primary or cover).
            h.createUpdate(
                if (cover) "UPDATE app.route_day SET acting_user_id = :u WHERE route_id = :r AND business_date = :d AND acting_user_id IS NULL"
                else "UPDATE app.route_day SET assigned_user_id = :u WHERE route_id = :r AND business_date = :d AND assigned_user_id IS NULL",
            ).bind("u", userId).bind("r", r.routeId).bind("d", date).execute()
            // s12.4: the target is frozen by the first bundle OF THE DAY; a pre-fetch never counts (s4.9).
            if (!prefetch) {
                h.createUpdate("UPDATE app.route_day SET target_outlets = :t, target_frozen_at = :at, planned = :planned WHERE route_id = :r AND business_date = :d AND target_outlets IS NULL")
                    .bind("t", r.targetOutlets).bind("at", at).bind("planned", r.plannedToday).bind("r", r.routeId).bind("d", date).execute()
            }
        }
        if (!prefetch && plans.isNotEmpty()) {
            h.createQuery(
                """
                UPDATE app.route_day SET logged_in_at = :at, state = CASE WHEN state = 'not_started' THEN 'logged_in' ELSE state END
                WHERE route_id = ANY(:r) AND business_date = :d AND logged_in_at IS NULL
                RETURNING route_id
                """.trimIndent(),
            ).bindArray("r", Long::class.javaObjectType, plans.map { it.routeId }).bind("d", date).bind("at", at)
                .mapTo(Long::class.java).list()
                // F-SYS-086: the first login of the day moves the tile's state; once per route-day (logged_in_at was null).
                .forEach { h.execute("SELECT app.mark_dirty('route_day_agg', ?, ?, 'route_day_state')", it, date) }
        }
    }

    private data class DayRow(val state: RouteDayStateDto, val target: Int?, val snapshotVersion: Int)

    private fun loadDayStates(h: Handle, routeIds: List<Long>, date: LocalDate): Map<Long, DayRow> = if (routeIds.isEmpty()) emptyMap() else h.createQuery(
        """
        SELECT route_id, business_date, state, planned, submit_cycle, submit_voided, submit_count_mismatch, logged_in_at, sales_submitted_at,
               final_submitted_at, target_outlets, route_snapshot_version
        FROM app.route_day WHERE route_id = ANY(:r) AND business_date = :d
        """.trimIndent(),
    ).bindArray("r", Long::class.javaObjectType, routeIds).bind("d", date).map { rs, _ ->
        rs.getLong("route_id") to DayRow(RouteDayStateDto(
            route_id = rs.getLong("route_id"), business_date = rs.getObject("business_date", LocalDate::class.java).toString(),
            state = rs.getString("state"), planned = rs.getBoolean("planned"), submit_cycle = rs.getInt("submit_cycle"),
            submit_voided = rs.getBoolean("submit_voided"), submit_count_mismatch = rs.getObject("submit_count_mismatch") as Boolean?,
            logged_in_at = rs.ts("logged_in_at"), sales_submitted_at = rs.ts("sales_submitted_at"), final_submitted_at = rs.ts("final_submitted_at"),
        ), rs.getObject("target_outlets") as Int?, rs.getInt("route_snapshot_version"))
    }.list().toMap()

    private fun bindOrdinal(h: Handle, p: AronPrincipal): Int = p.deviceId?.let { d ->
        h.createQuery("SELECT bind_ordinal FROM app.device_binding WHERE device_id = :d AND user_id = :u AND status = 'active' ORDER BY bound_at DESC LIMIT 1")
            .bind("d", d).bind("u", p.userId).mapTo(Int::class.java).findOne().orElse(0)
    }?.coerceIn(0, 3) ?: 0

    /**
     * ONE read-only REPEATABLE READ snapshot on the primary around the whole route-snapshot read (rule A of the no-clock design, D-TKPI-12): every SR figure (achievement,
     * KPI, Star, campaigns) and the rest of the route sections see the same committed state, so an upload or a rebuild that commits meanwhile is in all of them or none.
     * (The identity probe built on this snapshot is PARKED, D-LEAD-FIGURES-SIMPLE-01: docs/requests/sr-programmes-phone-rule-b.md.)
     */
    private fun routeSnapshots(
        h: Handle, userId: Long, plans: List<RouteDayPlan>, date: LocalDate, states: Map<Long, DayRow>, cfg: ScopedConfig, roleOrdinal: Long?,
        /** F-AMO-044: non-null builds the AMO's and TSO's zone-wide routes: only outlets of these zones, no open memos, no target, no rep state. */
        zoneIds: List<Long>? = null,
        /** The request's `now`, read BEFORE the snapshot opened: `through_date` and the calendar are computed from it, never from a second clock read inside the transaction (midnight race). */
        now: Instant,
    ): List<RouteSnapshot> {
        if (plans.isEmpty()) return emptyList()
        return h.inTransaction<List<RouteSnapshot>, Exception>(org.jdbi.v3.core.transaction.TransactionIsolationLevel.REPEATABLE_READ) { th ->
            th.execute("SET TRANSACTION READ ONLY")
            val snaps = routeSnapshotsIn(th, userId, plans, date, states, cfg, roleOrdinal, zoneIds, now)
            snaps
        }
    }

    /** The SR programme figures of the routes of one build, from the memo tables in the caller's snapshot (rule A). */
    class FigureSet(
        val sr: Map<Long, SrTargets.Snapshot>, val kpi: Map<Long, kotlinx.serialization.json.JsonObject>, val campaigns: Map<Long, SrCampaigns.Result>,
        val star: Map<Long, kotlinx.serialization.json.JsonObject>, val starDropped: HashSet<Long>,
    )

    private fun loadFigureSet(h: Handle, plans: List<RouteDayPlan>, date: LocalDate, outletIdsByRoute: Map<Long, List<Long>>, routeNames: Map<Long, String>, srs: Map<Long, Pair<Long, String>>, now: Instant): FigureSet {
        val srRoutes = plans.map { it.routeId }
        val through = SrMemoFigures.through(date, now)
        val figures = if (srRoutes.isEmpty()) emptyMap() else SrMemoFigures.forRoutes(h, srRoutes, YearMonth.from(date).atDay(1), through)
        val dim = if (srRoutes.isEmpty()) null else SrMemoFigures.dim(h)
        val sr = SrTargets.load(h, plans.associate { it.routeId to it.zoneId }, date, now, null, through, figures)   // config = null: the global weekend is read from the database INSIDE the snapshot, never through the process-wide config cache (C3)
        val kpi = SrKpiAbsence.addTo(h, SrKpi.load(h, srRoutes, date, through, figures, dim!!), plans.associate { it.routeId to it.zoneId }, srs.mapValues { it.value.first }, date, through, now).let { SrKpiStored.addTo(h, it, srs.mapValues { s -> s.value.first }, date) }   // contract 1.33.0: absent_days, absent_limit_days; then the KPI engine's stored money
        val campaigns = SrCampaigns.load(h, outletIdsByRoute, date, through)
        val starDropped = HashSet<Long>()
        val star = SrStar.load(h, plans.mapNotNull { r -> sr[r.routeId]?.let { snap -> r.routeId to SrStar.RouteInfo(routeNames.getValue(r.routeId), srs[r.routeId]?.second, srs[r.routeId]?.first, snap.calendar) } }.toMap(), date, through, figures, dim, starDropped) { SrStar.Limits.read(h, now) }
        return FigureSet(sr, kpi, campaigns, star, starDropped)
    }

    private fun routeSnapshotsIn(
        h: Handle, userId: Long, plans: List<RouteDayPlan>, date: LocalDate, states: Map<Long, DayRow>, cfg: ScopedConfig, roleOrdinal: Long?, zoneIds: List<Long>?, now: Instant,
    ): List<RouteSnapshot> {
        val ids = plans.map { it.routeId }
        val routes = h.createQuery("SELECT * FROM app.route WHERE id = ANY(:r)").bindArray("r", Long::class.javaObjectType, ids).map { rs, _ ->
            RouteDto(
                id = rs.getLong("id"), code = rs.getString("code"), name = rs.getString("name"), display_label = rs.getString("display_label"),
                zone_id = rs.getLong("zone_id"), kind = rs.getString("kind"), visit_kind = rs.getString("visit_kind"),
                visit_days_mask = rs.getInt("visit_days_mask"), sequence_no = rs.getObject("sequence_no") as Int?, status = rs.getString("status"),
                created_at = rs.ts("created_at")!!, updated_at = rs.ts("updated_at")!!, version = rs.getInt("version"),
            )
        }.list().associateBy { it.id }
        // The primary holder of a covered route on the date (acting_for_user_id).
        val primaries = h.createQuery(
            "SELECT route_id, user_id FROM app.route_assignment WHERE route_id = ANY(:r) AND kind = 'primary' AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)",
        ).bindArray("r", Long::class.javaObjectType, ids).bind("d", date).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().toMap()
        val srs = routeSrs(h, ids, date)
        val outlets = outlets(h, ids, cfg, roleOrdinal, zoneIds)
        val openMemoRows = if (zoneIds == null) openMemos(h, outlets.values.flatten().map { it.outlet_id }) else emptyList()
        val plan = h.createQuery("SELECT zone_id, sku_id FROM app.sales_plan WHERE zone_id = ANY(:z) AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d) ORDER BY sku_id")
            .bindArray("z", Long::class.javaObjectType, plans.map { it.zoneId }.distinct()).bind("d", date).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list()
            .groupBy({ it.first }, { it.second })
        // Own-route figures straight from the accepted memo tables: the loader of the bundle's figure sections (loadFigureSet).
        val figs = if (zoneIds == null) loadFigureSet(h, plans, date, outlets.mapValues { e -> e.value.map { it.outlet_id } }, routes.mapValues { it.value.name }, srs, now) else null
        val sr = figs?.sr ?: emptyMap(); val kpi = figs?.kpi ?: emptyMap(); val campaigns = figs?.campaigns ?: emptyMap(); val star = figs?.star ?: emptyMap(); val starDropped = figs?.starDropped ?: HashSet()
        return plans.sortedBy { it.routeId }.map { r ->
            val day = if (zoneIds == null) states[r.routeId] else null
            val target = if (zoneIds != null) 0 else day?.target ?: r.targetOutlets
            val routeOutlets = outlets[r.routeId].orEmpty()
            val outletIds = routeOutlets.map { it.outlet_id }.toSet()
            RouteSnapshot(
                route_id = r.routeId, route_snapshot_version = day?.snapshotVersion ?: 1, route = routes.getValue(r.routeId),
                assignment_kind = r.assignmentKind, acting_for_user_id = if (zoneIds == null && r.assignmentKind == "cover") primaries[r.routeId]?.takeIf { it != userId } else null,
                planned_today = r.plannedToday, target_outlets = target, outlets = routeOutlets,
                open_memos = openMemoRows.filter { it.outlet_id in outletIds }, sales_plan_sku_ids = plan[r.zoneId].orEmpty(),
                targets = sr[r.routeId]?.targets.orEmpty(), achievement_mtd = sr[r.routeId]?.achievement.orEmpty(), calendar = sr[r.routeId]?.calendar?.takeIf { sr[r.routeId]!!.hasFigures || kpi[r.routeId] != null || star[r.routeId] != null || campaigns[r.routeId]?.rows.orEmpty().isNotEmpty() }, kpi = kpi[r.routeId], star = star[r.routeId], campaigns = campaigns[r.routeId]?.rows?.takeIf { it.isNotEmpty() }, campaigns_truncated = campaigns[r.routeId]?.truncated?.takeIf { it }, campaigns_outlets_truncated = campaigns[r.routeId]?.outletsTruncated?.takeIf { it }, targets_truncated = sr[r.routeId]?.truncated?.takeIf { it }, star_truncated = (r.routeId in starDropped).takeIf { it },
                day_state = day?.state ?: RouteDayStateDto(r.routeId, date.toString(), "not_started", r.plannedToday, 1, false, null, null, null, null),
                sr_user_id = srs[r.routeId]?.first, sr_name = srs[r.routeId]?.second,
            )
        }
    }

    /**
     * Lane X2 (lead ruling R-W-06 (4), D-X1-05): each route's SR on [date], exactly as `GET /v1/routes` lists its assignees
     * (assignments not ended and valid that date, ordered by kind, so a cover comes before the primary, then by user id),
     * the first one whose role is SR; a route without one is absent (vacant: null on the wire).
     */
    private fun routeSrs(h: Handle, routeIds: List<Long>, date: LocalDate): Map<Long, Pair<Long, String>> = if (routeIds.isEmpty()) emptyMap() else h.createQuery(
        """
        SELECT DISTINCT ON (a.route_id) a.route_id, u.id, u.full_name
          FROM app.route_assignment a JOIN app.app_user u ON u.id = a.user_id
         WHERE a.route_id = ANY(:r) AND a.ended_at IS NULL AND a.valid_from <= :d AND (a.valid_to IS NULL OR a.valid_to > :d) AND u.role = 'SR'
         ORDER BY a.route_id, a.kind, u.id
        """.trimIndent(),
    ).bindArray("r", Long::class.javaObjectType, routeIds).bind("d", date).map { rs, _ -> rs.getLong(1) to (rs.getLong(2) to rs.getString(3).take(120)) }.list().toMap()

    /**
     * `outlet_radius_changes` of `GET /v1/config/delta` (android-core-backend-config-delta-radius.md, F-SYS-053): null
     * when no radius or accuracy row (any scope, outlet and route included) was written or superseded after [since];
     * otherwise every active outlet of the caller's routes today with its radius and accuracy resolved exactly as the
     * bundle resolves them (the same function). Unchanged outlets ride along: applying a value twice is harmless, and
     * "as of [since]" per outlet is not worth a second resolver. At most 5000 (contract maxItems).
     */
    fun outletRadiusChanges(userId: Long, since: Long): List<OutletRadiusRow>? {
        val now = clock.now()
        val touched = db.jdbi.withHandle<Boolean, Exception> { h ->
            h.createQuery(
                "SELECT EXISTS (SELECT 1 FROM app.cfg_value WHERE key = ANY(:k) AND (config_version > :s OR superseded_in_version > :s))",
            ).bindArray("k", String::class.java, RADIUS_KEYS).bind("s", since).mapTo(Boolean::class.java).one()
        }
        if (!touched) return null
        val today = BusinessDate.of(now.toEpochMilli()).toJavaLocalDate()
        val routeIds = planner.routesFor(userId, today).map { it.routeId }.distinct()
        if (routeIds.isEmpty()) return emptyList()
        return db.jdbi.withHandle<List<OutletRadiusRow>, Exception> { h ->
            val cfg = ScopedConfig.load(h, now, now, RADIUS_KEYS.toSet())
            val role = h.createQuery("SELECT r.ordinal FROM app.app_user u JOIN app.role_def r ON r.role = u.role WHERE u.id = :u").bind("u", userId)
                .mapTo(Long::class.java).findOne().orElse(null)
            outlets(h, routeIds, cfg, role).values.flatten().map { OutletRadiusRow(it.outlet_id, it.radius_m, it.max_accuracy_m, it.force_sale_max_m ?: ForceSaleLimit.DEFAULT_M) }.take(5000)
        }
    }

    /** Active outlets of the routes with radius and accuracy resolved per outlet (outlet > route > zone > geo_class > territory > division > wing > role > global). */
    private fun outlets(h: Handle, routeIds: List<Long>, cfg: ScopedConfig, roleOrdinal: Long?, zoneIds: List<Long>? = null): Map<Long, List<BundleOutlet>> {
        val zoneOnly = if (zoneIds == null) "" else "AND o.zone_id = ANY(:z)"
        val global = ScopedConfig.Chain.of()
        val minR = cfg.int("cfg.geo.radius_min_m", global, 20).coerceIn(10, 5000)
        val maxR = cfg.int("cfg.geo.radius_max_m", global, 2000).coerceIn(minR, 5000)
        val dues = HashMap<Long, Pair<Long, String?>>()
        h.createQuery(
            """
            SELECT l.outlet_id, sum(l.amount_mtk) AS due, max(l.created_at) AS as_of FROM app.due_ledger l
            JOIN app.outlet o ON o.id = l.outlet_id WHERE o.route_id = ANY(:r) $zoneOnly GROUP BY l.outlet_id
            """.trimIndent(),
        ).bindArray("r", Long::class.javaObjectType, routeIds).also { q -> zoneIds?.let { q.bindArray("z", Long::class.javaObjectType, it) } }.map { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.ts("as_of")) }.list()
            .forEach { (o, due, at) -> dues[o] = due to at }
        return h.createQuery(
            """
            SELECT o.*, c.name AS cluster_name, z.territory_id, t.division_id, d.wing_id, g.ordinal AS geo_ord,
                   EXISTS (SELECT 1 FROM app.outlet_change_request q WHERE q.outlet_id = o.id AND q.status IN ('pending','verified') AND q.voided_at IS NULL) AS pending
            FROM app.outlet o
            JOIN app.cluster c ON c.id = o.cluster_id
            JOIN app.zone z ON z.id = o.zone_id JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id
            LEFT JOIN app.geo_class_def g ON g.geo_class = o.geo_class
            WHERE o.route_id = ANY(:r) AND o.status = 'active' $zoneOnly
            ORDER BY o.route_id, o.visit_sequence NULLS LAST, o.name, o.id
            """.trimIndent(),
        ).bindArray("r", Long::class.javaObjectType, routeIds).also { q -> zoneIds?.let { q.bindArray("z", Long::class.javaObjectType, it) } }.map { rs, _ ->
            val id = rs.getLong("id")
            val chain = ScopedConfig.Chain.of(
                ConfigScopeType.ROLE to roleOrdinal, ConfigScopeType.WING to rs.getLong("wing_id"), ConfigScopeType.DIVISION to rs.getLong("division_id"),
                ConfigScopeType.TERRITORY to rs.getLong("territory_id"), ConfigScopeType.GEO_CLASS to (rs.getObject("geo_ord") as Number?)?.toLong(),
                ConfigScopeType.ZONE to rs.getLong("zone_id"), ConfigScopeType.ROUTE to rs.getLong("route_id"), ConfigScopeType.OUTLET to id,
            )
            val due = dues[id]
            val name = rs.getString("name")
            BundleOutlet(
                outlet_id = id, route_id = rs.getLong("route_id"), code = rs.getString("code"), name = name, name_bn = rs.getString("name_bn"),
                name_sort_key = sortKey(name), owner_name = rs.getString("owner_name"),
                contact_number = rs.getString("contact_number")?.takeIf { PHONE_BD.matches(it) },
                lat = rs.getObject("lat") as Double?, lng = rs.getObject("lng") as Double?, location_confirmed = rs.getBoolean("location_confirmed"),
                provisional_lat = rs.getObject("provisional_lat") as Double?, provisional_lng = rs.getObject("provisional_lng") as Double?,
                cluster_id = rs.getLong("cluster_id"), cluster_name = rs.getString("cluster_name"), channel = rs.getString("channel"),
                sub_channel_id = rs.getObject("sub_channel_id") as Long?, geo_class = rs.getString("geo_class"), status = rs.getString("status"),
                price_type = rs.getString("price_type"), outlet_kind = rs.getString("outlet_kind"),
                radius_m = cfg.int("cfg.geo.radius_m", chain, 100).coerceIn(minR, maxR).coerceIn(10, 5000),
                max_accuracy_m = cfg.int("cfg.geo.max_accuracy_m", chain, 100).coerceIn(10, 1000),
                force_sale_max_m = ForceSaleLimit.resolve(cfg.int(FORCE_SALE_MAX_KEY, chain, ForceSaleLimit.MAX_M)),   // contract 1.37.0: the outlet's outer limit of a force sale (D-GEOCALL-01)
                visit_sequence = rs.getObject("visit_sequence") as Int?,
                open_due_mtk = (due?.first ?: 0L).coerceAtLeast(0L), open_due_as_of = due?.second,
                programme_flags = emptyList(), pending_request = rs.getBoolean("pending"), suggested_qty = emptyList(),
            )
        }.list().groupBy { it.route_id }
    }

    /** One outlet's re-resolved geofence numbers for `outlet_radius_changes` (contract 1.37.0 adds [forceSaleMaxM]). */
    data class OutletRadiusRow(val outletId: Long, val radiusM: Int, val maxAccuracyM: Int, val forceSaleMaxM: Int)

    private class Capped<T>(val rows: List<T>, val truncated: Boolean)
    private fun <T> List<T>.capped(max: Int) = capRows(this, max).let { Capped(it.first, it.second) }

    /** The clusters of the SR's own routes (contract 1.16.0): every cluster that has an active outlet on the route, plus the live clusters approved `cluster_create` requests made for it, by name. */
    private fun clusters(h: Handle, own: List<RouteSnapshot>): List<BundleCluster> {
        val names = own.associate { it.route_id to it.route.name }
        if (names.isEmpty()) return emptyList()
        return h.createQuery(
            """
            SELECT cluster_id, name, route_id FROM (
              SELECT c.id AS cluster_id, c.name, o.route_id FROM app.outlet o JOIN app.cluster c ON c.id = o.cluster_id
               WHERE o.route_id = ANY(:r) AND o.status = 'active' AND c.status = 'active'
              UNION
              SELECT c.id, c.name, q.route_id FROM app.outlet_change_request q JOIN app.cluster c ON c.id = q.created_cluster_id
               WHERE q.request_type = 'cluster_create' AND q.status = 'approved' AND q.voided_at IS NULL AND q.route_id = ANY(:r) AND c.status = 'active') x
             ORDER BY route_id, name, cluster_id
            """.trimIndent(),
        ).bindArray("r", Long::class.javaObjectType, names.keys.toList()).map { rs, _ ->
            BundleCluster(rs.getLong("cluster_id"), rs.getString("name"), rs.getLong("route_id"), names.getValue(rs.getLong("route_id")))
        }.list()
    }

    /**
     * Previous sale day, ADS and SDLW per outlet x SKU (contract 1.16.0, part A Q4 defaults), from the live memos of the 30 business days before [date]:
     * sale lines only, memos active, with lines, not voided (the rule of the Sales Submit digest). Base units; ADS in integer hundredths, rounded half up, = quantity sold in the 30 calendar days before [date] divided by the ELAPSED calendar days of that window (30, or the days since the outlet's first selling memo when younger).
     */
    private fun outletSkuStats(h: Handle, outletIds: List<Long>, date: LocalDate, through: LocalDate): List<OutletSkuStat> = if (outletIds.isEmpty()) emptyList() else h.createQuery(
        """
        WITH ls AS (
          SELECT m.outlet_id, ml.sku_id, m.business_date, sum(ml.qty_base)::bigint AS q
            FROM app.memo_line ml JOIN app.memo m ON m.client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
           WHERE m.outlet_id = ANY(:o) AND m.business_date >= :from AND m.business_date <= :t   -- cut at the last CLOSED day, like the figures (a bundle built ahead never reads the open day)
             AND m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL AND ml.voided_at IS NULL AND ml.line_kind = 'sale'
           GROUP BY m.outlet_id, ml.sku_id, m.business_date),
        od AS (SELECT outlet_id, max(business_date) AS prev,
                       -- ELAPSED calendar days of the window (D-SV2-05): 30, or the days since the outlet's first selling memo when it is younger
                       LEAST(30, :d - (SELECT min(m2.business_date) FROM app.memo m2 WHERE m2.outlet_id = ls.outlet_id AND m2.business_date <= :t AND m2.business_date >= :d - 366
                                         AND m2.status = 'active' AND m2.line_count > 0 AND m2.voided_at IS NULL)) AS days
                  FROM ls GROUP BY outlet_id)
        SELECT s.outlet_id, s.sku_id, od.prev,
               coalesce(sum(s.q) FILTER (WHERE s.business_date = od.prev), 0)::bigint AS prev_q,
               floor(sum(s.q) * 100.0 / od.days + 0.5)::bigint AS ads,
               coalesce(sum(s.q) FILTER (WHERE s.business_date = :sdlw), 0)::bigint AS sdlw
          FROM ls s JOIN od ON od.outlet_id = s.outlet_id
         GROUP BY s.outlet_id, s.sku_id, od.prev, od.days ORDER BY s.outlet_id, s.sku_id
        """.trimIndent(),
    ).bindArray("o", Long::class.javaObjectType, outletIds).bind("from", date.minusDays(30)).bind("d", date).bind("t", through).bind("sdlw", date.minusDays(7)).map { rs, _ ->
        Triple(rs.getLong("outlet_id"), rs.getObject("prev", LocalDate::class.java).toString(), listOf(rs.getLong("sku_id"), rs.getLong("prev_q"), rs.getLong("ads"), rs.getLong("sdlw")))
    }.list().filter { it.third[1] != 0L || it.third[2] != 0L || it.third[3] != 0L }   // a pair with all three figures zero carries nothing
        .groupBy({ it.first to it.second }, { it.third }).map { (k, v) ->
            // items ascend by SKU id; the first carries the id, each later one the DIFFERENCE from the previous item's id (small numbers: the section stays inside its budget)
            val sorted = v.sortedBy { it[0] }
            OutletSkuStat(k.first, k.second, sorted.mapIndexed { i, q -> if (i == 0) q else listOf(q[0] - sorted[i - 1][0]) + q.drop(1) })
        }

    /** Credit memos with an open balance in the due ledger (`memo_due` plus collections, voids and supersessions). */
    private fun openMemos(h: Handle, outletIds: List<Long>): List<OpenMemo> = if (outletIds.isEmpty()) emptyList() else h.createQuery(
        """
        SELECT l.memo_client_uuid, sum(l.amount_mtk) AS due, m.memo_no, m.business_date, m.outlet_id, m.net_mtk
        FROM app.due_ledger l JOIN app.memo m ON m.client_uuid = l.memo_client_uuid
        WHERE l.outlet_id = ANY(:o) AND l.memo_client_uuid IS NOT NULL
        GROUP BY l.memo_client_uuid, m.memo_no, m.business_date, m.outlet_id, m.net_mtk
        HAVING sum(l.amount_mtk) > 0
        ORDER BY m.business_date, m.memo_no, l.memo_client_uuid
        """.trimIndent(),
    ).bindArray("o", Long::class.javaObjectType, outletIds).map { rs, _ ->
        OpenMemo(rs.getString("memo_client_uuid"), rs.getString("memo_no"), rs.getObject("business_date", LocalDate::class.java).toString(),
            rs.getLong("outlet_id"), rs.getLong("net_mtk"), rs.getLong("due"))
    }.list()

    /**
     * Every contract code list valid on [date] (1.10.0 adds `ticket_issue_type` and `ticket_resolution_code`, which the
     * TSO's Quick Ticket and ticket screens read, with the leave types, feedback categories and task types). tso-manual
     * B3: an item whose `attrs.roles` names roles reaches only those roles (V0027's rule; "active task_type items for
     * TSO", D-TSO-MAN-35); an item without it reaches every role.
     */
    private fun codeLists(h: Handle, date: LocalDate, role: String): List<CodeList> {
        val known = CodeListKey.entries.map { it.wire }.toSet()
        return h.createQuery(
            "SELECT i.list_key, i.code, i.label_en, i.label_bn, i.sort, i.attrs::text AS attrs, i.valid_from, i.valid_to, sc.id AS sub_channel_id " +
                "FROM app.code_list_item i LEFT JOIN app.sub_channel sc ON i.list_key = 'sub_channel' AND sc.code = i.attrs ->> 'value' AND sc.status = 'active' " +
                "WHERE i.valid_from <= :d AND (i.valid_to IS NULL OR i.valid_to > :d) ORDER BY i.list_key, i.sort, i.code",
        ).bind("d", date).map { rs, _ ->
            rs.getString("list_key") to CodeItem(
                id = rs.getObject("sub_channel_id") as Long?,
                code = rs.getString("code"), label_bn = rs.getString("label_bn"), label_en = rs.getString("label_en"), sort = rs.getInt("sort"),
                attrs = rs.getString("attrs")?.let { Json.parseToJsonElement(it) as? JsonObject } ?: JsonObject(emptyMap()),
                valid_from = rs.getObject("valid_from", LocalDate::class.java).toString(), valid_to = rs.getObject("valid_to", LocalDate::class.java)?.toString(),
            )
        }.list().filter { it.first in known && forRole(it.second, role) }.groupBy({ it.first }, { it.second }).map { (k, v) -> CodeList(k, v) }
    }

    /** False only when the item lists its roles (`attrs.roles`, an array of role codes) and [role] is not one of them. */
    private fun forRole(item: CodeItem, role: String): Boolean {
        val roles = item.attrs["roles"] as? kotlinx.serialization.json.JsonArray ?: return true
        return roles.any { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == role }
    }

    /** The names of one zone's own chain (zone, territory, division, wing), Bangla and English (contract 1.22.0, N-9); only the caller's own home zone is ever asked for. */
    private fun geographyOf(h: Handle, zoneId: Long): BundleGeography? = h.createQuery(
        """
        SELECT z.id zi, z.code zc, z.name zn, z.name_bn zb, t.id ti, t.code tc, t.name tn, t.name_bn tb, d.id di, d.code dc, d.name dn, d.name_bn db, w.id wi, w.code wc, w.name wn, w.name_bn wb
        FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id WHERE z.id = :z
        """.trimIndent(),
    ).bind("z", zoneId).map { rs, _ ->
        fun g(i: String, c: String, n: String, b: String) = BundleGeoName(rs.getLong(i), rs.getString(c), rs.getString(n), rs.getString(b))
        BundleGeography(g("wi", "wc", "wn", "wb"), g("di", "dc", "dn", "db"), g("ti", "tc", "tn", "tb"), g("zi", "zc", "zn", "zb"))
    }.findOne().orElse(null)


    private fun products(h: Handle): BundleProducts {
        val nodes = h.createQuery("SELECT id, level, parent_id, code, name, name_bn, sort FROM app.product_node WHERE status = 'active' ORDER BY sort, id").map { rs, _ ->
            BundleProductNode(rs.getLong("id"), rs.getString("level"), rs.getObject("parent_id") as Long?, rs.getString("code"), rs.getString("name"), rs.getString("name_bn"), rs.getInt("sort"))
        }.list()
        // the pack picture only while its asset is a stored sku_image (an unbound or other-purpose id is never sent)
        val skus = h.createQuery(
            "SELECT s.*, (SELECT a.asset_id::text FROM app.admin_asset a WHERE a.asset_id = s.image_asset_id AND a.purpose = 'sku_image') AS image_asset " +
                "FROM app.sku s ORDER BY s.sort, s.id",
        ).map { rs, _ ->
            SkuDto(
                id = rs.getLong("id"), code = rs.getString("code"), variant_id = rs.getLong("variant_id"), category_code = rs.getString("category_code"),
                name = rs.getString("name"), short_name = rs.getString("short_name"), name_bn = rs.getString("name_bn"), base_unit = rs.getString("base_unit"),
                base_per_pack = rs.getInt("base_per_pack"), entry_unit_default = rs.getString("entry_unit_default"), report_unit = rs.getString("report_unit"),
                report_factor = rs.getBigDecimal("report_factor").setScale(3).toPlainString(), sort = rs.getInt("sort"), status = rs.getString("status"),
                thumbnail_media_uuid = rs.getString("thumbnail_media_uuid"), updated_at = rs.ts("updated_at")!!, version = rs.getInt("version"),
                image_asset_id = rs.getString("image_asset"),
            )
        }.list()
        return BundleProducts(nodes, skus)
    }

    /** Selling prices (outlet, cc, distributor) valid on [date] or starting up to [horizon] (docs/24 s4.10). */
    private fun prices(h: Handle, date: LocalDate, horizon: LocalDate): List<SkuPrice> = h.createQuery(
        """
        SELECT id, sku_id, price_type, amount_mtk, per_base_qty, valid_from, valid_to FROM app.sku_price
        WHERE price_type IN ('outlet','cc','distributor') AND valid_from <= :h AND (valid_to IS NULL OR valid_to > :d)
        ORDER BY sku_id, price_type, valid_from
        """.trimIndent(),
    ).bind("d", date).bind("h", horizon).map { rs, _ ->
        SkuPrice(rs.getLong("id"), rs.getLong("sku_id"), rs.getString("price_type"), rs.getLong("amount_mtk"), rs.getInt("per_base_qty"),
            rs.getObject("valid_from", LocalDate::class.java).toString(), rs.getObject("valid_to", LocalDate::class.java)?.toString())
    }.list()

    /** Calendar entries from [from] to [to] that apply to the user's zones (global and the ancestors of each zone). */
    private fun holidays(h: Handle, from: LocalDate, to: LocalDate, zoneIds: List<Long>): List<Holiday> {
        val chains = chains(h, zoneIds).values.map { it.dayPlan() }
        return h.createQuery(
            "SELECT id, date, scope_type, scope_id, kind, selling_day, name_en, name_bn FROM app.calendar_holiday WHERE date >= :a AND date <= :b AND revoked_at IS NULL ORDER BY date, id",
        ).bind("a", from).bind("b", to).map { rs, _ ->
            Holiday(rs.getLong("id"), rs.getObject("date", LocalDate::class.java).toString(), rs.getString("scope_type"), rs.getLong("scope_id"),
                rs.getString("kind"), rs.getBoolean("selling_day"), rs.getString("name_en"), rs.getString("name_bn"))
        }.list().filter { e ->
            val scope = DayPlan.CalendarScope.entries.firstOrNull { it.wire == e.scope_type } ?: return@filter false
            scope == DayPlan.CalendarScope.GLOBAL || chains.any { it.matches(scope, e.scope_id) }
        }.take(60)
    }

    /**
     * Open tasks assigned to the user (the task itself always travels in the bundle; a push only nudges, N-037), with the
     * task's route (the TSO's Assign Task sends the plan's route) or, without one, its outlet's route (as GET /v1/tasks).
     */
    private fun tasks(h: Handle, userId: Long): List<TaskDto> = h.createQuery(
        """
        SELECT t.client_uuid, t.task_type_code, t.title, t.description, t.assignee_user_id, t.user_id, t.outlet_id, t.due_date, t.status, t.created_at, t.status_changed_at, t.source,
               COALESCE(t.route_id, (SELECT o.route_id FROM app.outlet o WHERE o.id = t.outlet_id)) AS route_id
        FROM app.task t WHERE t.assignee_user_id = :u AND t.status = 'ongoing' AND t.voided_at IS NULL ORDER BY t.created_at, t.client_uuid LIMIT 1000
        """.trimIndent(),
    ).bind("u", userId).map { rs, _ ->
        TaskDto(
            task_uuid = rs.getString("client_uuid"), task_type_code = rs.getString("task_type_code"), title = rs.getString("title"),
            description = rs.getString("description"), assignee_user_id = rs.getLong("assignee_user_id"), assigned_by_user_id = rs.getLong("user_id"),
            // tso-manual B3 (XA-01): the task's route, else its outlet's
            route_id = rs.getObject("route_id") as Long?, outlet_id = rs.getObject("outlet_id") as Long?, due_date = rs.getObject("due_date", LocalDate::class.java)?.toString(),
            status = rs.getString("status"), created_at = rs.ts("created_at")!!, resolved_at = null, resolution_note = null,
            source = if (rs.getString("source") == "online") "web" else "app",
        )
    }.list()

    companion object {
        /** Test hook (like [BundleProgrammes.probe]): runs inside the bundle's single snapshot right after the route figures were read, so a test can commit a memo from ANOTHER connection between two reads. Null in production. */
        @Volatile var betweenReads: ((Handle) -> Unit)? = null

        /** True on the thread that is inside a bundle's snapshot; a test guard (a cache loader must never run while it is set, C3). */
        val inSnapshot: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }

        /** The device-scoped config value that carries the phone's lab grant (contract 1.21.0); see [labGrant]. */
        const val LAB_GRANT_KEY = "cfg.integrity.lab_exemption"

        /** `cfg.geo.force_sale_max_distance_m` (V0226): the outer limit of a force sale; the same key is read by the ingest check ([GeoRecheckHandler]). */
        const val FORCE_SALE_MAX_KEY = "cfg.geo.force_sale_max_distance_m"

        private val RADIUS_KEYS = arrayOf("cfg.geo.radius_m", "cfg.geo.max_accuracy_m", "cfg.geo.radius_min_m", "cfg.geo.radius_max_m", FORCE_SALE_MAX_KEY)

        private const val PAGE_CACHE_TTL_S = 300L
        /** The contract caps of `Bundle.clusters` (600) and `Bundle.outlet_sku_stats` (400 outlets). */
        fun <T> capRows(rows: List<T>, max: Int): Pair<List<T>, Boolean> = rows.take(max) to (rows.size > max)
        const val MAX_CLUSTERS = 600
        const val MAX_STATS_OUTLETS = 400
        private const val PAGE_CACHE_BUDGET_ROWS = 150_000
        private val SECTION_NAMES = setOf("outlets", "open_memos", "prices", "offers", "tasks", "team", "pending_outlet_requests", "programmes", "content")

        private val PHONE_BD = Regex("^01[3-9]\\d{8}$")

        private val PLACEHOLDER_META = BundleMeta("", "", "", "", 0, "", 0, 1, "", false, emptyList())

        /** Case-folded name for sorting on the phone (Bangla text sorts by code point). */
        fun sortKey(name: String): String = name.trim().lowercase().replace(Regex("\\s+"), " ").take(200)

        /** SHA-256 of the bundle without its meta. */
        fun contentDigest(b: Bundle): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(ResponseJson.encodeToString(Bundle.serializer(), b.copy(meta = PLACEHOLDER_META)).toByteArray(Charsets.UTF_8))

        /** The digest as 9 decimal digits, equal for equal content (the fallback snapshot_seq). */
        fun contentSeq(b: Bundle): Long = (ByteBuffer.wrap(contentDigest(b)).long and Long.MAX_VALUE) % 1_000_000_000L

        /** Opaque delta cursor: version, business date, snapshot digest and the generation instant (DeltaCursor pattern). */
        fun cursor(date: LocalDate, seq: Long, at: Instant): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString("c1|$date|$seq|${at.toEpochMilli()}".toByteArray())

        private fun ResultSet.ts(col: String): String? = getObject(col, OffsetDateTime::class.java)?.toInstant()?.wire()

        // tso-manual B3
        /**
         * One active rubric per kind reaches a phone: the newest (highest rubric id), so an admin's own Visit Query beside
         * the V0139 seed replaces it instead of giving the phone two (F2's note to B3, D-B3-24). The order stays by id.
         */
        fun newestRubricPerKind(rubrics: List<JsonObject>): List<JsonObject> {
            fun id(r: JsonObject) = (r["rubric_id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: Long.MIN_VALUE
            val keep = rubrics.groupBy { (it["kind"] as? JsonPrimitive)?.content }.values.map { same -> same.maxBy { id(it) } }.toSet()
            return rubrics.filter { it in keep }
        }
    }
}
