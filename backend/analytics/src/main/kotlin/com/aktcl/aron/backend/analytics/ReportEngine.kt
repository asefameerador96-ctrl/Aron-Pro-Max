package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.statement.Query
import org.jdbi.v3.core.transaction.TransactionIsolationLevel
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth

/** Roles that run business reports: the web dashboard roles less SUPPORT, which sees sync health only (docs/24 s8.5, AZ-2; sync health is `/v1/dashboards/sync-health`). */
val REPORT_ROLES: Set<com.aktcl.aron.contract.Role> = com.aktcl.aron.contract.Role.entries.toSet() - com.aktcl.aron.contract.Role.SR - com.aktcl.aron.contract.Role.AMO - com.aktcl.aron.contract.Role.SUPPORT
/** The old name, kept so handlers written against it still compile and still leave SUPPORT out. */
@Deprecated("use REPORT_ROLES", ReplaceWith("REPORT_ROLES"))
val WEB_ROLES: Set<com.aktcl.aron.contract.Role> get() = REPORT_ROLES

/** One SELECT per report: the engine adds scope, ordering, paging, totals, masking and the output format. */
class SqlSpec(val sql: String, val binds: Map<String, Any?> = emptyMap(), val totalColumns: List<String> = emptyList())

interface ReportHandler {
    val definition: ReportDefinition
    /** Roles that may run it (the server decides; the client never does). Default: the web dashboard roles. */
    val roles: Set<com.aktcl.aron.contract.Role> get() = REPORT_ROLES
    /** The rows as one SELECT whose output columns are exactly the [columns] keys. Use [ReportContext] clauses for scope and dates. */
    fun spec(ctx: ReportContext): SqlSpec

    /**
     * The columns of one run, in order. A report with a fixed layout leaves the default (the definition's columns). A wide report (one block of columns per day of the
     * period, geo and call reports 01 and 12; one column pair per product, sales) builds them from the context ([prepare] has run first); its definition then lists the
     * fixed columns only (pii columns must be among them). The SELECT of [spec] must return exactly these keys, in this order.
     */
    fun columns(ctx: ReportContext): List<ReportColumn> = definition.columns

    /** True when [columns] depends on the query: the early sort check (before the period is resolved) is then done on the resolved columns instead. */
    val dynamicColumns: Boolean get() = false

    /** True when this run has personal columns (the export log and the daily personal-data budget go by it). A report whose layout depends on the query overrides it. */
    fun personal(ctx: ReportContext): Boolean = definition.columns.any { it.pii }

    /** Report-specific checks of the resolved context (a location the report does not offer, a period too long for its layout): throw an [ApiProblem]. Runs after scope. */
    fun check(ctx: ReportContext) {}

    /** Resolves what the run needs beyond the query (for a wide report the product list) once, before count, rows and export. Default: nothing. */
    fun prepare(h: Handle, ctx: ReportContext): ReportContext = ctx

    /** The fixed sheet layout and download name of an xlsx of this run, when the report has one (the vendor's Promotion Report); null = the plain sheet. */
    fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? = null

    /** Order used when the request names no sort (column key, asc|desc); the engine still appends every column by position, so the order stays total. Default: none. */
    val defaultSort: List<Pair<String, String>> get() = emptyList()

    /** Subtotal rows an xlsx export of this run carries (STD Memo Report: zone, territory, division, wing and grand totals); null = none. JSON never carries them. */
    fun xlsxSubtotals(ctx: ReportContext): ReportOutputs.SubtotalSpec? = null

    /**
     * True when the SQL of this report cuts every row to the brands of a BRAND caller (`app.user_brand_scope`, read live). A BRAND user may run and export only such a
     * report (owner ruling 2026-12-04 s3: a brand team's reports and downloads carry its brands only); every other report is refused for that role by the engine.
     */
    val brandCut: Boolean get() = false

    /**
     * True when a personal (`pii`) column keeps its place in the result for a caller who has not revealed personal data: the column is listed and its cells are null
     * (nothing is read for it). Default false: the column is left out, as every report written before contract 1.68.0 does. Browse Retailer keeps the vendor's 25 column
     * positions with it (lane national-reports).
     */
    val maskedColumnsStay: Boolean get() = false

    /**
     * For a report with one row per outlet whose sales are far heavier than its rows: how a page reads the sales of its own rows only ([ReportContext.pageKeys]). Null = every
     * page reads the whole report. The key column must be unique per row, never personal, and come before every [PageSales.columns] column, so the order of the rows
     * does not depend on the sales.
     */
    val pageSales: PageSales? get() = null

    /**
     * True for a report that joins several large intermediate results of its own (CTEs) to each other. The planner has no statistics for those, expects a handful of rows and
     * joins them row by row: 55,000 shops against 55,000 shops ran for minutes on pre-prod. The statement then runs without nested loop joins (D-REPORTS-SPEED-02). Only for a
     * report measured both ways: one that looks up single rows by index is slower with it.
     */
    val setJoins: Boolean get() = false
}

/** [key]: the column that names a row. [columns]: every column that needs the sales; a sort or a header search on one of them reads the whole report. */
class PageSales(val key: String, val columns: Set<String>)

/**
 * What one report run is allowed to read, derived on the server: the caller's reach narrowed by the optional geo selectors
 * (a selector outside the reach is 403, never silently dropped). Handlers put [zoneClause] and [routeClause] in their WHERE.
 */
class ReportContext(
    val query: ReportQuery, val from: LocalDate, val to: LocalDate, val principal: AronPrincipal,
    /** null = every zone. */ val zoneIds: List<Long>?, /** null = no route restriction. */ val routeIds: List<Long>?, val pii: Boolean,
    /** cfg.geo.suspicious_score_threshold: the user-day score that makes a day suspicious (docs/24 s11.4). */ val suspiciousThreshold: Int = Aggregator.DEFAULT_SUSPICIOUS_THRESHOLD,
    /** Successful Login (login AND download AND check-in) over `dw.agg_daily_route` columns of alias `a`; see [DashboardSummaries.successfulLoginSql]. */ val successfulLogin: String = "a.day_state <> 'not_started'",
    /** The probe's verdict for the product tree over the period (D-REPORTS-ASWAS-05): true when no product-history period closed after the period's first day (the probe has no upper bound), so today's `dw.dim_product` answers a qualification exactly. Default false = as was. */ val plainProduct: Boolean = false,
    /** cfg.sale.journey_repeat_sale_enabled: when off, a `repeat_sale` of `dw.v_sr_call` is reported as `new_sale` (the phone's Sales Journey rule, D-GEOREP-04). */ val repeatSaleEnabled: Boolean = false,
    /** cfg.astha.quarter_start_month (default 1): the quarters a period touches (the Astha gift choice report, D-MONEY-06). */ val asthaStartMonth: Int = 1,
    /** The product columns of a wide report, set by the handler's `prepare`; null for every other report. */ val wide: WideSet? = null,
    /** The `cfg.report.*` settings of this run (V0403). */ val settings: ReportSettings = ReportSettings(),
    /** Reads the working days of the period, for a report that sets sales against a monthly target; the handler's `prepare` calls it and keeps the answer in [pace]. */
    val readPace: ((Handle) -> Pace)? = null, val pace: Pace? = null,
    /** The row keys whose sales are read ([ReportHandler.pageSales]); null = every row, as in an export. The other rows are still listed and counted. */ val pageKeys: List<String>? = null,
) {
    /** A copy carrying [w]; every other field is carried over (a dropped field would be a silent bug). */
    fun withWide(w: WideSet) = ReportContext(query, from, to, principal, zoneIds, routeIds, pii, suspiciousThreshold, successfulLogin, plainProduct, repeatSaleEnabled, asthaStartMonth, w, settings, readPace, pace, pageKeys)
    internal fun withPace(p: Pace) = ReportContext(query, from, to, principal, zoneIds, routeIds, pii, suspiciousThreshold, successfulLogin, plainProduct, repeatSaleEnabled, asthaStartMonth, wide, settings, readPace, p, pageKeys)
    internal fun withPageKeys(k: List<String>) = ReportContext(query, from, to, principal, zoneIds, routeIds, pii, suspiciousThreshold, successfulLogin, plainProduct, repeatSaleEnabled, asthaStartMonth, wide, settings, readPace, pace, k)
    fun pageClause(col: String) = if (pageKeys == null) "true" else "$col = ANY(:page_keys)"
    fun zoneClause(col: String) = if (zoneIds == null) "true" else "$col = ANY(:zones)"
    fun routeClause(col: String) = if (routeIds == null) "true" else "$col = ANY(:routes)"

    /**
     * [routeClause], and the routes that are or ever were in the caller's zones: the most a place filter on the as-was geography can keep. For the fact and aggregate rows a report
     * adds up BEFORE it joins the geography; without it one wing adds up the whole country.
     */
    fun placeClause(col: String) = routeClause(col) + if (zoneIds == null) "" else
        " AND $col IN (SELECT pc.route_id FROM dw.dim_geo pc WHERE pc.zone_id = ANY(:zones) UNION SELECT ph.route_id FROM dw.v_dim_geo_history ph WHERE ph.zone_id = ANY(:zones))"
    fun dateClause(col: String) = "$col BETWEEN :from AND :to"

    internal fun bind(q: Query): Query {
        q.bind("from", from).bind("to", to)
        zoneIds?.let { q.bindArray("zones", Long::class.javaObjectType, it) }
        routeIds?.let { q.bindArray("routes", Long::class.javaObjectType, it) }
        pageKeys?.let { q.bindArray("page_keys", String::class.java, it) }
        return q
    }
}

class ReportEngine(
    private val db: Database, private val config: ServerConfig, private val clock: AronClock = AronClock.SYSTEM,
    handlers: List<ReportHandler>,
) {
    private val byKey = handlers.associateBy { it.definition.report_key }
    init { require(byKey.size == handlers.size) { "duplicate report key" } }

    fun definitions(): List<ReportDefinition> = byKey.values.sortedBy { it.definition.report_key }.map { it.definition }
    fun handler(key: String): ReportHandler = byKey[key] ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "unknown report")

    /** The role may run the report: it is among the handler's roles, and a BRAND user only when the report cuts its rows to the caller's brands ([ReportHandler.brandCut]). */
    fun mayRun(role: com.aktcl.aron.contract.Role, key: String): Boolean =
        handler(key).let { role in it.roles && (role != com.aktcl.aron.contract.Role.BRAND || it.brandCut) }

    // ---------------- query validation and scope ----------------

    fun context(h: Handle, key: String, q: ReportQuery, reach: Reach, p: AronPrincipal, today: LocalDate): ReportContext {
        val def = handler(key).definition
        // Second lock behind the route (the export job re-derives its context here): a role outside the report's roles, or a BRAND user on a report with no brand cut, reads nothing.
        if (!mayRun(p.role, key)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "this report is not available to your role")
        fun bad(field: String, why: String = "invalid_value"): Nothing =
            throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "invalid $field", errors = listOf(FieldError("body.$field", why)))
        // A workbook key (xlsx only) refuses another format only after the scope checks below, so a selector outside the reach is 403 whatever the format (authz audit).
        val formatRefused = q.output.format !in def.formats
        if (formatRefused && handler(key) !is WorkbookHandler) bad("output.format", "not_supported")
        if (q.output.page_size !in setOf(10, 20, 25, 50, 100, 500)) bad("output.page_size")
        if (q.output.page < 1) bad("output.page")
        // `year` and `std_memo_type` (contract 1.72.0) are choices of the STD Memo Report only
        if (q.date_grouping !in setOf("total", "day", "week", "month") && !(key == "std-memo-by-route" && q.date_grouping == "year")) bad("date_grouping")
        if (q.std_memo_type !in setOf("std_memo", "std", "memo")) bad("std_memo_type")
        if (q.classification !in setOf("total", "channel", "sub_channel") || (q.classification != "total" && key != "std-memo-by-route")) bad("classification")
        if (q.active_status !in setOf("all", "active", "inactive")) bad("active_status")
        if (q.field_force_type !in setOf("sr", "amo", "all")) bad("field_force_type")
        if (q.submit_status !in setOf("all", "done", "not_done")) bad("submit_status")
        if (q.report_type !in setOf("detail", "summary")) bad("report_type")
        if (q.report_by !in setOf("date", "month")) bad("report_by")
        q.user_id?.let { if (it < 1) bad("user_id") }
        if (q.request_type !in setOf("all", "new", "close", "info")) bad("request_type")
        if (q.request_status !in setOf("all", "pending", "verified", "approved", "rejected", "lapsed", "discarded")) bad("request_status")
        if (q.qc_source !in setOf("all", "market", "warehouse")) bad("qc_source")
        if (q.gift_status !in setOf("all", "yes", "no")) bad("gift_status")
        // `house` (contract 1.59.0) is a location of the Promotion Report only (the vendor's Location Type list)
        q.location?.let { if (it !in setOf("wing", "division", "territory", "zone", "route", "outlet", "user") && !(it == "house" && key in setOf("promotion", "std-memo-by-route"))) bad("location") }
        q.promotion?.let { if (it < 1) bad("promotion") }
        // Contract 1.68.0 (lane national-reports): one programme, the pick-list the pick-list report serves, and a header search per column.
        q.programme?.let { if (it < 1) bad("programme") }
        q.pick_list?.let { if (it !in PICK_LISTS) bad("pick_list") }
        if (q.column_filters.size > 30) bad("column_filters", "out_of_range")
        for ((k, v) in q.column_filters) if (!COLUMN_KEY.matches(k) || v.isBlank() || v.length > 80) bad("column_filters.$k")
        q.product_type?.let { if (it !in setOf("category", "segment", "brand", "variant", "sku")) bad("product_type") }
        for ((n, c) in listOf("std_criteria" to q.std_criteria, "memo_criteria" to q.memo_criteria)) if (c != null && c.op !in setOf(">", ">=", "=", "<=", "<")) bad("$n.op")
        q.outlet_code?.let { if (it.length > 32) bad("outlet_code") }
        for (s in q.output.sort) {
            // A masked (personal) column is not sortable: the order would reveal what the mask hides. A wide report (dynamic columns) is checked on its resolved columns below.
            if (!handler(key).dynamicColumns && def.columns.none { it.key == s.col && (p.pii || !it.pii) }) bad("output.sort.col", "unknown_column")
            if (s.dir != "asc" && s.dir != "desc") bad("output.sort.dir")
        }
        val (from, to) = period(q.period, today) { f, w -> bad(f, w) }
        if (to.isBefore(from) || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 366) bad("period", "out_of_range")

        // Scope: the reach, narrowed by selectors. A selector the caller cannot reach is 403 (unknown ids too: no existence leak).
        val geo = q.geo
        var zones: List<Long>? = if (reach.national) null else reach.zoneIds.toList()
        var routes: List<Long>? = if (reach.ownRecordsOnly) reach.routeIds.toList() else null
        if (geo != null) {
            val selectors = listOf("wing_id" to geo.wing, "division_id" to geo.division, "territory_id" to geo.territory, "zone_id" to geo.zone)
            for ((col, ids) in selectors) {
                if (ids.isEmpty()) continue
                // As was: the zones the selected nodes had on the dates of the period (D-REPORTS-NODEASWAS-01), then narrowed by the reach below.
                val members = memberZones(h, col, ids.distinct(), from, to)
                // Every selected node, each by itself: a node that exists and lies inside today's reach (D-LEAD-REPORT-SELECTOR-01: scope only; one with no member in the period reads no rows).
                if (!members.allowed(reach, ids.distinct())) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a selected geography is outside your reach")
                val sel = members.zones
                zones = if (zones == null) sel else zones.intersect(sel.toSet()).toList()
            }
            if (geo.house.isNotEmpty()) {
                // The House level of the portal filter (contract 1.67.0, D-PORTAL-FAM-06): the zones a house serves in the current structure (a zone carries no
                // house history), by the canonical house id the national filter lists. An unknown id and a house with no zone in the caller reach answer the same 403.
                val ids = geo.house.distinct()
                val served = h.createQuery("SELECT ${NationalSql.CANON_HOUSE} AS house_id, z.id FROM ${NationalSql.ZONE_TABLE_FROM} WHERE z.house_id IS NOT NULL AND ${NationalSql.CANON_HOUSE} = ANY(:ids)")
                    .bindArray("ids", Long::class.javaObjectType, ids).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().groupBy({ it.first }, { it.second })
                val knownHouses = h.createQuery("SELECT id FROM app.house WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, ids).mapTo(Long::class.javaObjectType).set()
                val reachZones = if (reach.national) null else reach.zoneIds
                if (ids.any { id -> id !in knownHouses || (reachZones != null && served[id].orEmpty().none { it in reachZones }) }) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a selected geography is outside your reach")
                val sel = ids.flatMap { served[it].orEmpty() }
                zones = if (zones == null) sel else zones.intersect(sel.toSet()).toList()
            }
            if (geo.route.isNotEmpty()) {
                // D-REPORTS-NODEASWAS-05/-06, ruling D-LEAD-REPORT-SELECTOR-01. A refusal is for SCOPE only: an unknown id or a route outside the caller's reach
                // (today's reach: one of the zones it has or had in the period, or the zone it has today, is in the reach; an assignment in reach.routeIds does not widen the zones) is 403, the same answer for both.
                // A route inside the reach that was not in the selected zones during the period is a 200 with no rows.
                val ids = geo.route.distinct()
                val known = h.createQuery("SELECT id FROM app.route WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, ids).mapTo(Long::class.javaObjectType).set()
                // The zones a route had on the dates of the period (app.route_zone_history). A route with no history row at all (rows loaded with triggers off,
                // a bulk import) is placed by the zone it has now (dw.dim_geo), as AsWasSql.geo does for the Ops lists.
                val rows = h.createQuery(
                    "SELECT route_id, zone_id FROM app.route_zone_history WHERE route_id = ANY(:ids) AND daterange(valid_from, valid_to, '[)') && daterange(:f, :t, '[]') " +
                        "UNION SELECT g.route_id, g.zone_id FROM dw.dim_geo g WHERE g.route_id = ANY(:ids) AND NOT EXISTS (SELECT 1 FROM app.route_zone_history z WHERE z.route_id = g.route_id)",
                )
                    .bindArray("ids", Long::class.javaObjectType, ids).bind("f", from).bind("t", to)
                    .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().groupBy({ it.first }, { it.second })
                // The zone a route has today, for the reach test (a route in the caller's zone today is theirs; one that left it stays readable only for the dates it was there).
                val nowZone = h.createQuery("SELECT id, zone_id FROM app.route WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, ids)
                    .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().toMap()
                val reachZones = if (reach.national) null else reach.zoneIds
                fun inReach(r: Long) = (routes == null || r in routes!!) &&
                    (reachZones == null || rows[r].orEmpty().any { it in reachZones } || nowZone[r]?.let { it in reachZones } == true)
                if (ids.any { it !in known || !inReach(it) }) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a selected route is outside your reach")
                val sel = ids.filter { r -> rows[r].orEmpty().any { zones == null || it in zones!! } }
                routes = sel.ifEmpty { NO_ROUTE }   // in reach but not in the selected zones during the period: no rows, never "everything"
            }
        }
        if (zones != null && zones.isEmpty()) zones = listOf(-1L)   // an empty reach reads nothing, never "everything"
        // The AMO picker (contract 1.48.0, honoured by the reports that list `user_id` among their filters): the user must be an AMO whose own scope covers a zone the caller can read
        // (a national caller: any AMO). Unknown, not an AMO and out of reach all answer the same 403, so the picker leaks no existence; the rows are zone-clamped on top of this.
        if (q.user_id != null && "user_id" in def.filters && !amoInReach(h, q.user_id, zones, from, to)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a selected AMO is outside your reach")
        if (formatRefused) bad("output.format", "not_supported")
        if (routes != null && routes.isEmpty()) routes = NO_ROUTE
        val base = ReportContext(q, from, to, p, zones, routes, p.pii, runCatching { config.int("cfg.geo.suspicious_score_threshold") }.getOrNull() ?: Aggregator.DEFAULT_SUSPICIOUS_THRESHOLD, DashboardSummaries.successfulLoginSql(h, "a"), plainProduct = AsWasSql.probe(h, from).product,
            repeatSaleEnabled = runCatching { config.bool("cfg.sale.journey_repeat_sale_enabled") }.getOrDefault(false),
            asthaStartMonth = runCatching { config.int("cfg.astha.quarter_start_month") }.getOrNull()?.takeIf { it in 1..12 } ?: 1,
            settings = ReportSettings.read(config), readPace = { paceOf(it, from, to, clock.now(), config) })
        val handler = handler(key)
        handler.check(base)
        val ctx = handler.prepare(h, base)
        // A header search names a column this run has, and never a personal one the caller has not revealed (the match would reveal what the mask hides).
        if (q.column_filters.isNotEmpty()) {
            val cols = handler.columns(ctx)
            for (k in q.column_filters.keys) if (cols.none { it.key == k && (p.pii || !it.pii) }) bad("column_filters.$k", "unknown_column")
        }
        if (handler.dynamicColumns) {
            val cols = handler.columns(ctx)
            for (s in q.output.sort) if (cols.none { it.key == s.col && (p.pii || !it.pii) }) bad("output.sort.col", "unknown_column")
        }
        return ctx
    }

    /** True when [userId] is an AMO whose `user_scope` (any day of the period) covers a zone of [zones] by that zone's own place, house, territory, division, wing or national; [zones] null = every zone. */
    private fun amoInReach(h: Handle, userId: Long, zones: List<Long>?, from: LocalDate, to: LocalDate): Boolean {
        val isAmo = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.app_user WHERE id = :u AND role = 'AMO')").bind("u", userId).mapTo(Boolean::class.java).one()
        if (!isAmo) return false
        if (zones == null) return true
        return h.createQuery(
            """
            SELECT EXISTS (
              SELECT 1 FROM app.user_scope s JOIN app.zone z ON z.id = ANY(:zones) JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id
               WHERE s.user_id = :u AND s.valid_from <= :to AND (s.valid_to IS NULL OR s.valid_to > :from)
                 AND (s.node_type = 'national' OR (s.node_type = 'zone' AND s.node_id = z.id) OR (s.node_type = 'house' AND s.node_id = z.house_id)
                      OR (s.node_type = 'territory' AND s.node_id = t.id) OR (s.node_type = 'division' AND s.node_id = dv.id) OR (s.node_type = 'wing' AND s.node_id = dv.wing_id)))
            """,
        ).bind("u", userId).bind("from", from).bind("to", to).bindArray("zones", Long::class.javaObjectType, zones).mapTo(Boolean::class.java).one()
    }

    private fun period(p: PeriodDto, today: LocalDate, bad: (String, String) -> Nothing): Pair<LocalDate, LocalDate> {
        fun d(s: String, f: String) = runCatching { LocalDate.parse(s) }.getOrNull() ?: bad("period.$f", "invalid_value")
        return when {
            p.date != null -> d(p.date, "date").let { it to it }
            p.month != null -> (runCatching { YearMonth.parse(p.month) }.getOrNull() ?: bad("period.month", "invalid_value")).let { it.atDay(1) to it.atEndOfMonth() }
            p.from != null || p.to != null -> {
                val f = p.from?.let { d(it, "from") } ?: p.to?.let { d(it, "to") }!!
                f to (p.to?.let { d(it, "to") } ?: f)
            }
            else -> today to today
        }
    }

    // ---------------- running ----------------

    private fun orderBy(handler: ReportHandler, columns: List<ReportColumn>, q: ReportQuery): String =
        // Requested sort first (else the report's own default, e.g. the AIR ranking), then every column by position: a total order, so paging never repeats or skips a row.
        ((if (q.output.sort.isNotEmpty()) q.output.sort.map { it.col to it.dir } else handler.defaultSort).map { "\"${it.first}\" ${it.second}" } + (1..columns.size).map { it.toString() }).joinToString(", ")

    /** [only]: a fixed condition of our own code on the output columns (a rule sheet of a workbook), never text from a request. */
    private fun wrapped(handler: ReportHandler, ctx: ReportContext, only: String? = null): Pair<String, SqlSpec> {
        val spec = handler.spec(ctx)
        val searches = ctx.query.column_filters.entries.toList()
        if (searches.isEmpty()) return (if (only == null) "(${spec.sql}) r" else "(${spec.sql}) r WHERE $only") to spec
        // Header search (contract 1.68.0): a case-insensitive "contains" on the output column, as text. The key is checked against COLUMN_KEY and against the run's columns in
        // [context]; the value is a bind, with the LIKE wildcards escaped, so it is never part of the SQL text.
        val cols = handler.columns(ctx).map { it.key }.toSet()
        val where = searches.mapIndexed { i, e ->
            require(COLUMN_KEY.matches(e.key) && e.key in cols) { "bad column filter" }
            "r.\"${e.key}\"::text ILIKE :cf$i"
        }.joinToString(" AND ")
        val binds = spec.binds + searches.mapIndexed { i, e -> "cf$i" to "%" + e.value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" }
        return "(${spec.sql}) r WHERE $where${if (only == null) "" else " AND $only"}" to SqlSpec(spec.sql, binds, spec.totalColumns)
    }

    private fun query(h: Handle, sql: String, ctx: ReportContext, spec: SqlSpec): Query {
        val q = h.createQuery(sql)
        q.configure(org.jdbi.v3.core.statement.SqlStatements::class.java) { it.isUnusedBindingAllowed = true }   // a report need not use every scope binding
        ctx.bind(q)
        spec.binds.forEach { (k, v) -> if (v is Array<*>) q.bindArray(k, Long::class.javaObjectType, v.map { it as Long }) else q.bind(k, v) }
        return q
    }

    /** A report sorts and groups whole wings: with the server's 4 MB per sort it spills to disk. The setting ends with the transaction.
     * Without nested loops the planner adds a huge artificial cost, which would make the server compile (JIT) every such query: off with it. */
    private fun <T> roomy(h: Handle, handler: ReportHandler, block: (Handle) -> T): T {
        fun settings(hh: Handle) { hh.execute("SET LOCAL work_mem = '$REPORT_WORK_MEM'"); if (handler.setJoins) hh.execute("SET LOCAL enable_nestloop = off; SET LOCAL jit = off") }
        return if (h.isInTransaction) { settings(h); block(h) } else h.inTransaction<T, Exception> { settings(it); block(it) }
    }

    /** Row count without fetching rows (used to choose inline or job and to refuse oversized exports). */
    fun count(h: Handle, key: String, ctx: ReportContext, only: String? = null): Int = roomy(h, handler(key)) { hh ->
        val (from, spec) = wrapped(handler(key), ctx, only)
        query(hh, "SELECT count(*) FROM $from", ctx, spec).mapTo(Int::class.java).one()
    }

    /** [count] with at most [QUICK_COUNT] of database time; null when that is not enough, and the export then becomes a job, which counts again without the hurry. */
    fun quickCount(h: Handle, key: String, ctx: ReportContext): Int? =
        try { h.inTransaction<Int, Exception> { it.execute("SET LOCAL statement_timeout = '$QUICK_COUNT'"); count(it, key, ctx) } } catch (e: Exception) { if (timedOut(e)) null else throw e }

    fun json(h: Handle, key: String, ctx: ReportContext): ReportResult = oneView(h, key) { jsonUncharged(it, key, paged(it, key, ctx)) }.also { if (readsPii(key, ctx)) chargeListRead(ctx, it.rows.size) }

    /** The two statements of a paged report see the same data: a shop enrolled between them would be on the page without its sales. */
    private fun <T> oneView(h: Handle, key: String, block: (Handle) -> T): T =
        if (handler(key).pageSales == null || h.isInTransaction) block(h) else h.inTransaction<T, Exception>(TransactionIsolationLevel.REPEATABLE_READ) { block(it) }

    /**
     * [ctx] narrowed to the sales of the page's own rows, when the handler allows it and neither the order nor a header search needs the sales: the same SQL is first run
     * with no sales at all, which gives the same rows in the same order, and its keys are the page.
     */
    private fun paged(h: Handle, key: String, ctx: ReportContext): ReportContext {
        val handler = handler(key); val ps = handler.pageSales ?: return ctx
        val used = (if (ctx.query.output.sort.isNotEmpty()) ctx.query.output.sort.map { it.col } else handler.defaultSort.map { it.first }) + ctx.query.column_filters.keys
        if (ctx.pageKeys != null || used.any { it in ps.columns } || handler.spec(ctx).totalColumns.isNotEmpty()) return ctx
        val page = jsonUncharged(h, key, ctx.withPageKeys(emptyList()))
        return ctx.withPageKeys(page.rows.mapNotNull { (it[ps.key] as? JsonPrimitive)?.contentOrNull })
    }

    private fun jsonUncharged(h: Handle, key: String, ctx: ReportContext): ReportResult {
        val handler = handler(key); val cols = handler.columns(ctx); val q = ctx.query
        val (from, spec) = wrapped(handler, ctx)
        val totalCols = spec.totalColumns.filter { k -> cols.any { it.key == k && (ctx.pii || !it.pii) } }
        // The report runs once: its rows are kept for the statement, and the count, the totals and the page are read from them. A page past the end has the count and no row.
        val sums = totalCols.mapIndexed { i, k -> ", coalesce(sum(\"$k\"), 0) AS \"__t$i\"" }.joinToString("")
        val sql = """
            WITH "__rep" AS MATERIALIZED (SELECT * FROM $from), "__agg" AS (SELECT count(*) AS "__n"$sums FROM "__rep"),
            "__page" AS (SELECT p.*, row_number() OVER () AS "__rn" FROM (SELECT * FROM "__rep" ORDER BY ${orderBy(handler, cols, q)} LIMIT :lim OFFSET :off) p)
            SELECT * FROM "__agg" LEFT JOIN "__page" ON true ORDER BY "__rn"
        """.trimIndent()
        var total = 0
        var totals: Map<String, JsonElement>? = null
        val rows = roomy(h, handler) { hh ->
            query(hh, sql, ctx, spec).bind("lim", q.output.page_size).bind("off", (q.output.page - 1).toLong() * q.output.page_size).map { rs, _ ->
                total = rs.getInt("__n")
                if (totalCols.isNotEmpty() && totals == null) totals = totalCols.withIndex().associate { (i, k) -> k to scalar(rs.getObject("__t$i")) }
                if (rs.getObject("__rn") == null) emptyList() else listOf(rowOf(rs, cols, ctx.pii, handler.maskedColumnsStay))
            }.list().flatten()
        }
        return ReportResult(key, clock.now().wire(), visibleColumns(key, ctx), rows, totals, q.output.page, q.output.page_size, total)
    }

    /** Streams every row (all pages) to [sink]; the caller has already checked the size against cfg.ops.report_export_max_rows. */
    fun stream(h: Handle, key: String, ctx: ReportContext, only: String? = null, sink: (Map<String, JsonElement>) -> Unit): Int {
        val handler = handler(key); val cols = handler.columns(ctx)
        val (from, spec) = wrapped(handler, ctx, only)
        var n = 0
        // Inside a transaction: in autocommit the PostgreSQL driver ignores the fetch size and loads the whole result into the heap. With a transaction the rows come
        // through a server cursor, 1,000 at a time, so a national monthly file costs the file and not the heap (D-REPORTS-PARITY-02).
        fun read(hh: Handle) {
            query(hh, "SELECT * FROM $from ORDER BY ${orderBy(handler, cols, ctx.query)}", ctx, spec).setFetchSize(1000)
                .map { rs, _ -> rowOf(rs, cols, ctx.pii, handler.maskedColumnsStay) }.useStream<Exception> { s -> s.forEach { sink(it); n++ } }
        }
        roomy(h, handler) { read(it) }
        return n
    }

    fun visibleColumns(def: ReportDefinition, pii: Boolean) = if (pii) def.columns else def.columns.filter { !it.pii }
    /** The columns this run returns: the handler's [ReportHandler.columns] for the prepared context, personal ones only with the pii claim. */
    fun visibleColumns(key: String, ctx: ReportContext): List<ReportColumn> = handler(key).let { hd -> hd.columns(ctx).let { cs -> if (ctx.pii || hd.maskedColumnsStay) cs else cs.filter { !it.pii } } }

    /** Registry defaults of docs/24 s9.5 when the server config does not carry the key yet. */
    /** Both limits are read for the caller's role (a role value of `app.cfg_value` effective now, else the global value, else the registry default). */
    fun syncMaxRows(h: Handle, role: com.aktcl.aron.contract.Role): Int = ReportLimits.int(h, config, "cfg.ops.report_sync_max_rows", role, clock.now(), 10_000)
    fun exportMaxRows(h: Handle, role: com.aktcl.aron.contract.Role): Int = ReportLimits.int(h, config, "cfg.ops.report_export_max_rows", role, clock.now(), 200_000)

    private fun rowOf(rs: ResultSet, columns: List<ReportColumn>, pii: Boolean, maskedStay: Boolean = false): Map<String, JsonElement> =
        buildMap { for (c in columns) if (pii || !c.pii) put(c.key, scalar(rs.getObject(c.key))) else if (maskedStay) put(c.key, JsonNull) }

    /** Database value to JSON scalar: dates ISO, timestamps RFC 3339 UTC, numerics as numbers (money stays integer milli-taka). */
    private fun scalar(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(v)
        is Int -> JsonPrimitive(v); is Long -> JsonPrimitive(v); is Short -> JsonPrimitive(v.toInt())
        is BigDecimal -> if (v.scale() <= 0) JsonPrimitive(v.toBigInteger().toLong()) else JsonPrimitive(v)
        is Double -> JsonPrimitive(v); is Float -> JsonPrimitive(v.toDouble())
        is java.sql.Date -> JsonPrimitive(v.toLocalDate().toString())
        is java.sql.Timestamp -> JsonPrimitive(v.toInstant().wire())
        is OffsetDateTime -> JsonPrimitive(v.toInstant().wire())
        else -> JsonPrimitive(v.toString().take(2000))
    }

    // ---------------- export log (hash-chained audit_log, one row per print/xlsx/pdf export) ----------------

    fun logExport(h: Handle, exportId: String, key: String, format: String, ctx: ReportContext, rows: Int?, requestId: String?) {
        val after = buildJsonObject {
            put("report_key", key); put("format", format); put("rows", rows); put("pii", readsPii(key, ctx))
            put("from", ctx.from.toString()); put("to", ctx.to.toString())
            put("filters", buildJsonObject { put("query", filtersText(ctx.query)) })
            put("scope", auditScope(ctx.zoneIds == null, ctx.zoneIds, ctx.routeIds))
        }
        AuditLog.write(h, ctx.principal, "report_export", exportId, "export.$format", null, after, null, requestId, via = "api")
    }

    /** True when the result would carry unmasked personal columns to this caller. */
    fun readsPii(key: String, ctx: ReportContext): Boolean = ctx.pii && handler(key).let { hd ->
        if (hd is WorkbookHandler) hd.sheets.any { s -> handler(s.reportKey).definition.columns.any { it.pii } } else hd.personal(ctx)
    }

    private fun scopeHash(ctx: ReportContext): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest("${ctx.zoneIds?.sorted()}|${ctx.routeIds?.sorted()}".toByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * Opens an export in the log and, for a personal-column export, reserves its rows against the daily budget in the same transaction: a per-user advisory
     * lock serialises the check and the insert, so parallel exports cannot all pass the same remaining budget. [status] is `queued` (job) or `running` (sync).
     */
    fun beginExport(exportId: String, key: String, format: String, ctx: ReportContext, rows: Int, status: String) {
        db.jdbi.useTransaction<Exception> { h ->
            if (readsPii(key, ctx)) {
                h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "pii-export:" + ctx.principal.userId)
                checkExportBudget(h, ctx, rows)
            }
            recordExport(h, exportId, key, format, ctx, rows, status)
        }
    }

    /** A synchronous export that produced its file: `running` becomes `done` with its row count. */
    fun finishExport(exportId: String, rows: Int) {
        db.jdbi.useHandle<Exception> { h ->
            h.createUpdate("UPDATE app.report_export SET status = 'done', row_count = :n, finished_at = :f WHERE export_id = CAST(:id AS uuid) AND status = 'running'")
                .bind("n", rows).bind("f", OffsetDateTime.ofInstant(clock.now(), java.time.ZoneOffset.UTC)).bind("id", exportId).execute()
        }
    }

    fun failExport(exportId: String, why: String) {
        runCatching {
            db.jdbi.useHandle<Exception> { h ->
                h.createUpdate("UPDATE app.report_export SET status = 'failed', error = :e, finished_at = :f WHERE export_id = CAST(:id AS uuid) AND status = 'running'")
                    .bind("e", why.take(280)).bind("f", OffsetDateTime.ofInstant(clock.now(), java.time.ZoneOffset.UTC)).bind("id", exportId).execute()
            }
        }
    }

    /** One row of `app.report_export` (the export log, F-SYS-058 / AUD-DA-05): [status] `done` for a synchronous export, `queued` for a job. */
    fun recordExport(h: Handle, exportId: String, key: String, format: String, ctx: ReportContext, rows: Int?, status: String) {
        h.createUpdate(
            """
            INSERT INTO app.report_export (export_id, report_key, user_id, format, status, filters, scope_hash, row_count, pii_included, finished_at, created_at)
            VALUES (CAST(:id AS uuid), :key, :uid, :fmt, :st, CAST(:f AS jsonb), :sh, :rows, :pii, CASE WHEN :st = 'done' THEN :now END, :now)
            ON CONFLICT (export_id) DO NOTHING
            """,
        // The resolved period is stored (not the relative one): a job run later exports the days the screen showed.
        ).bind("id", exportId).bind("key", key).bind("uid", ctx.principal.userId).bind("fmt", format).bind("st", status)
            .bind("f", kotlinx.serialization.json.Json.encodeToString(ReportQuery.serializer(), ctx.query.copy(period = PeriodDto(from = ctx.from.toString(), to = ctx.to.toString())))).bind("sh", scopeHash(ctx))
            .bind("rows", rows).bind("pii", readsPii(key, ctx)).bind("now", OffsetDateTime.ofInstant(clock.now(), java.time.ZoneOffset.UTC)).execute()
    }

    // ---------------- PII read budgets (F-SYS-058, docs/21 s4.5) ----------------

    private fun tooMany(what: String, retryAfterS: Long): Nothing =
        throw ApiProblem(ProblemCode.ERR_RATE_LIMITED, what, retryAfterS = retryAfterS.coerceIn(1, 86_400).toInt(), headers = mapOf("Retry-After" to retryAfterS.coerceIn(1, 86_400).toString()))

    /** The hourly budget lives in the platform ([com.aktcl.aron.backend.platform.PiiReadBudget]) so every list endpoint shares it. */
    fun chargeListRead(ctx: ReportContext, rows: Int) =
        com.aktcl.aron.backend.platform.PiiReadBudget.charge(db, config, clock, ctx.principal.userId, ctx.principal.role, rows)

    /** `cfg.pii.export_rows_per_day`: rows exported with personal columns by this user since the Dhaka midnight, plus [rows], must stay within the limit. */
    private fun checkExportBudget(h: Handle, ctx: ReportContext, rows: Int) {
        val now = clock.now()
        val limit = ReportLimits.int(h, config, "cfg.pii.export_rows_per_day", ctx.principal.role, now, 5000)
        val dhakaDay = now.atZone(java.time.ZoneId.of("Asia/Dhaka")).toLocalDate()
        val startOfDay = dhakaDay.atStartOfDay(java.time.ZoneId.of("Asia/Dhaka")).toInstant()
        val used = h.createQuery("SELECT coalesce(sum(coalesce(row_count, 0)), 0)::bigint FROM app.report_export WHERE user_id = :u AND pii_included AND status <> 'failed' AND created_at >= :s")
            .bind("u", ctx.principal.userId).bind("s", OffsetDateTime.ofInstant(startOfDay, java.time.ZoneOffset.UTC)).mapTo(Long::class.java).one()
        if (used + rows > limit) tooMany("daily limit of exported personal-data rows reached", java.time.Duration.between(now, startOfDay.plusSeconds(86_400)).seconds)
    }

    private fun filtersText(q: ReportQuery): String = kotlinx.serialization.json.Json.encodeToString(ReportQuery.serializer(), q.copy(output = q.output.copy(sort = emptyList()))).take(1900)
}

/**
 * The route list that selects no row. Not -1: handlers filter a route-less row with `coalesce(route_id, -1)`, which -1 would match (every outlet,
 * task or QC line with no route in the caller's zones would come back).
 */
private val NO_ROUTE = listOf(-2L)

/** Memory of one sort or hash of a report statement, and the database time a download may spend on counting its rows before it becomes a background file. */
private const val REPORT_WORK_MEM = "48MB"
private const val QUICK_COUNT = "8s"

/** The database cancelled the statement at its time limit (SQLSTATE 57014). */
internal fun timedOut(e: Throwable): Boolean = generateSequence(e) { it.cause }.filterIsInstance<java.sql.SQLException>().any { it.sqlState == "57014" }

/** The key of an output column: what a header search may name. */
private val COLUMN_KEY = Regex("[a-z][a-z0-9_]{0,63}")

/** The lists the pick-list report serves (contract 1.68.0): product categories, promotions (offers) and the programme families of the national campaign reports. */
internal val PICK_LISTS = setOf("category", "promotion", "trend_setter", "maxim_trend_setter", "superstar", "tri_max", "match_box_lifting_star", "gift_redemption", "sub_channel")
