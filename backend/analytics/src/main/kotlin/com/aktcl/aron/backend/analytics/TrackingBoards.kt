package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.WorkingCalendarRepo
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.rules.NodePath
import com.aktcl.aron.rules.WorkingDays
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.Serializable
import org.dhatim.fastexcel.Workbook
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.statement.Query
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * Lane national-tracking (D-NATTRACK-01..): the two head-office dashboards of the current portal, as the portal capture of 2026-12-05 shows them.
 *
 * Daily Tracking: the route-by-brand grid (Sales and Memo, Target, Achievement, Ach. %), the band cards over the routes, the pinned TOTAL row, the Excel file.
 * Leaderboard: Wing, Division, Territory and Zone achievement for one product, MTD / full-month / volume figures, the "View" modal numbers, the by-product table.
 *
 * One rule for every target: the PACE target of a window is the monthly target times the working days of the window over the working days of the month, per
 * month of the window (the capture: "pace target = monthly target x 2/26" for two working days). It is carried in thousandths (rounded half up once per route,
 * brand and month) and every percentage is made from those integers by [ratioBp] (basis points, half up, BigDecimal so a national sum never overflows).
 * The month projection is the owner's ruling (2026-12-04): actual x calendar days of the month / elapsed calendar days, today not counted.
 * Reads are over `dw.agg_daily_route_brand`, `dw.agg_daily_route_sku` and the route targets with a date or month predicate, grouped by zone or route; the
 * national scope is the caller's reach through [NationalSql], and the route set is the vendor's normal SR routes ([VENDOR_CPR_ROUTE]).
 */

@Serializable
data class TrackingGridRequest(val from: String, val to: String, val filter: NationalDashboardFilter = NationalDashboardFilter(), val brand_ids: List<Long> = emptyList())

@Serializable
data class TrackingBrandHead(val id: Long, val name: String)

/** [v] holds six numbers per brand, in the brand order of [TrackingGrid.brands]: Sales target, achievement, ach. % (basis points), Memo target, achievement, ach. %; -1 = no percentage (target 0). */
@Serializable
data class TrackingGridRow(val route_id: Long, val territory: String, val route_name: String, val route_code: String, val v: List<Long>)

/** [counts] and [shares] (basis points) in the order >=100, 90 to <100, 80 to <90, below 80. */
@Serializable
data class TrackingBands(val counts: List<Int>, val shares: List<Long?>)

@Serializable
data class TrackingGrid(
    val from: String, val to: String, val as_of: String, val working_days: Int, val month_working_days: Int, val routes: Int,
    val brands: List<TrackingBrandHead>, val rows: List<TrackingGridRow>, val total: List<Long>, val sales_bands: TrackingBands, val memo_bands: TrackingBands,
)

@Serializable
data class LeaderboardRequest(
    val from: String, val to: String, val product_level: String = "category", val product_code: String? = null, val level: String = "national", val node_id: Long? = null,
)

/** One node of the leaderboard. Percentages are basis points; null when the denominator is 0. */
@Serializable
data class LbNode(
    val id: Long, val name: String, val parent: String?, val wing: String?, val division: String?, val territory: String?,
    val monthly_target: Long, val pace_target: Long, val actual: Long, val projection: Long?, val mtd_bp: Long?, val full_bp: Long?, val share_bp: Long?,
)

@Serializable
data class LbLevel(val level: String, val items: List<LbNode>)

@Serializable
data class LbOption(val code: String, val name: String)

@Serializable
data class LeaderboardView(
    val from: String, val to: String, val product_level: String, val product_code: String, val level: String, val node: LbNode, val levels: List<LbLevel>,
    val options: List<LbOption>, val elapsed_days: Int, val days_in_month: Int, val working_days: Int, val month_working_days: Int,
    /** Percent cut-offs of the bar colours: below [amber_from] red, below [blue_from] amber, below 100 blue, 100 and over green (cfg.leaderboard.bar_*). */
    val amber_from: Int, val blue_from: Int, val as_of: String,
)

@Serializable
data class LbByProductRequest(val from: String, val to: String, val level: String = "division", val filter: NationalDashboardFilter = NationalDashboardFilter())

@Serializable
data class LbCell(val actual: Long, val pace_target: Long, val mtd_bp: Long?)

@Serializable
data class LbProductRow(val id: Long, val name: String, val parent: String?, val cells: List<LbCell>)

@Serializable
data class LbByProduct(val from: String, val to: String, val level: String, val total: Int, val selected: Int, val categories: List<String>, val items: List<LbProductRow>, val as_of: String)

/** The working days of a window, per month it touches. */
class Pace(val months: List<MonthPace>) {
    class MonthPace(val first: LocalDate, val inRange: Int, val inMonth: Int)

    val rangeDays: Int get() = months.sumOf { it.inRange }
    val monthDays: Int get() = months.last().inMonth

    /** round_half_up(1000 x qty x inRange / inMonth): the pace target of [qty] (a monthly target of the month starting [month]) in thousandths. */
    fun milli(month: LocalDate, qty: Long): Long {
        val m = months.firstOrNull { it.first == month } ?: return 0L
        if (m.inMonth <= 0 || qty <= 0L) return 0L
        return (2L * qty * 1000L * m.inRange + m.inMonth) / (2L * m.inMonth)
    }
}

/** The working days of [from]..[to] per month they touch, on the national calendar: the pace of every board and report that sets sales against a monthly target. */
internal fun paceOf(h: Handle, from: LocalDate, to: LocalDate, now: java.time.Instant, config: com.aktcl.aron.backend.platform.ServerConfig?): Pace {
    val out = ArrayList<Pace.MonthPace>()
    var m = YearMonth.from(from)
    val last = YearMonth.from(to)
    while (!m.isAfter(last)) {
        val cal = WorkingCalendarRepo.load(h, m, now, config).at(NodePath.GLOBAL)
        val lo = maxOf(from, m.atDay(1)); val hi = minOf(to, m.atEndOfMonth())
        var n = 0; var d = lo
        while (!d.isAfter(hi)) { if (cal.isWorking(d.toKotlinLocalDate())) n++; d = d.plusDays(1) }
        out += Pace.MonthPace(m.atDay(1), n, WorkingDays.month(kotlinx.datetime.YearMonth(m.year, m.monthValue), cal))
        m = m.plusMonths(1)
    }
    return Pace(out)
}

/** Basis points of [n] over [d], half up; null when [d] is 0 or less. */
internal fun ratioBpOrNull(n: Long, d: Long): Long? = if (d <= 0L) null else ratioBp(BigDecimal.valueOf(n.coerceAtLeast(0L)), BigDecimal.valueOf(d))

/** 0 = >=100 %, 1 = 90 to <100, 2 = 80 to <90, 3 = below 80 (also "no target"): the four bands of the portal. */
internal fun pctBand(bp: Long?): Int = when {
    bp == null -> 3
    bp >= 10_000L -> 0
    bp >= 9_000L -> 1
    bp >= 8_000L -> 2
    else -> 3
}

internal const val TRACKING_MAX_DAYS = 93
internal const val NO_PCT = -1L
internal val LB_LEVELS = listOf("wing", "division", "territory", "zone")
internal const val LB_AMBER_KEY = "cfg.leaderboard.bar_amber_from"
internal const val LB_BLUE_KEY = "cfg.leaderboard.bar_blue_from"

private class LbGeo(val zone: Long, val zoneName: String, val terr: Long, val terrName: String, val div: Long, val divName: String, val wing: Long, val wingName: String) {
    fun idOf(level: String): Long = when (level) { "wing" -> wing; "division" -> div; "territory" -> terr; else -> zone }
    fun nameOf(level: String): String = when (level) { "wing" -> wingName; "division" -> divName; "territory" -> terrName; else -> zoneName }
    fun parentOf(level: String): String? = when (level) { "wing" -> null; "division" -> wingName; "territory" -> divName; else -> terrName }
}

private class Fig(var actual: Long = 0L, var pace: Long = 0L, var monthly: Long = 0L)

private class Facts(val actual: Map<Pair<Long, String>, Long>, val pace: Map<Pair<Long, String>, Long>, val monthly: Map<Pair<Long, String>, Long>)

class TrackingBoards(private val svc: NationalDashboardService) {

    private fun bad(field: String) = ApiProblem(ProblemCode.ERR_VALIDATION, "bad $field", errors = listOf(FieldError(field, "invalid_value")))

    private fun range(fromRaw: String, toRaw: String): Pair<LocalDate, LocalDate> {
        val from = runCatching { LocalDate.parse(fromRaw) }.getOrNull() ?: throw bad("body.from")
        val to = runCatching { LocalDate.parse(toRaw) }.getOrNull() ?: throw bad("body.to")
        if (to.isBefore(from) || to.toEpochDay() - from.toEpochDay() >= TRACKING_MAX_DAYS) throw ApiProblem(ProblemCode.ERR_VALIDATION, "the window is 1 to $TRACKING_MAX_DAYS days", errors = listOf(FieldError("body.to", "out_of_range")))
        return from to to
    }

    private fun cfgInt(key: String, default: Int): Int = runCatching { svc.config?.int(key) }.getOrNull() ?: default

    internal fun pace(h: Handle, from: LocalDate, to: LocalDate): Pace = paceOf(h, from, to, svc.clock.now(), svc.config)

    // ------------------------------------------------------------------ Daily Tracking

    fun grid(caller: NationalCaller, req: TrackingGridRequest): TrackingGrid {
        val (from, to) = range(req.from, req.to)
        val sql = NationalSql(caller, req.filter)
        return svc.read { h ->
            val pace = pace(h, from, to)
            val m1 = YearMonth.from(from).atDay(1); val m2 = YearMonth.from(to).atDay(1)
            val allBrands = h.createQuery(
                """
                SELECT b.id, b.name FROM app.product_node b JOIN app.product_node s ON s.id = b.parent_id JOIN app.product_node c ON c.id = s.parent_id
                 WHERE b.level = 'brand' AND b.status = 'active' ORDER BY c.sort, s.sort, b.sort, b.id
                """,
            ).map { rs, _ -> TrackingBrandHead(rs.getLong(1), rs.getString(2)) }.list()
            val brands = allBrands.filter { (caller.brandIds == null || it.id in caller.brandIds) && (req.brand_ids.isEmpty() || it.id in req.brand_ids) }
            val routes = sql.bind(
                // Only the routes planned on a day of the window, as on the current portal (seen 2026-12-27: its bands add up to the dashboard's Target Route,
                // and one territory reads 26 routes for one day and 27 for two), in the order territory, zone, code.
                h.createQuery(
                    """
                    SELECT g.route_id, g.route_code, g.route_name, g.territory_name FROM dw.dim_geo g
                      JOIN (SELECT DISTINCT a.route_id FROM dw.agg_daily_route a WHERE a.business_date BETWEEN :f AND :t AND a.planned AND NOT a.exception_approved) pl ON pl.route_id = g.route_id
                     WHERE $VENDOR_CPR_ROUTE ${sql.geo} ORDER BY g.territory_id, g.zone_id, g.route_code, g.route_id
                    """,
                ).bind("f", from).bind("t", to),
            ).map { rs, _ -> TrackingGridRow(rs.getLong(1), rs.getString(4), rs.getString(3), rs.getString(2), emptyList()) }.list()

            // route -> brand -> [sold, memos]
            val actual = HashMap<Long, HashMap<Long, LongArray>>()
            sql.bind(
                h.createQuery(
                    """
                    SELECT b.route_id, b.brand_id, sum(b.sold_qty_base), sum(b.memo_count) FROM dw.agg_daily_route_brand b JOIN dw.dim_geo g ON g.route_id = b.route_id
                     WHERE b.business_date BETWEEN :f AND :t AND $VENDOR_CPR_ROUTE ${sql.geo} GROUP BY 1, 2
                    """,
                ).bind("f", from).bind("t", to),
            ).map { rs, _ -> actual.getOrPut(rs.getLong(1)) { HashMap() }[rs.getLong(2)] = longArrayOf(rs.getLong(3), rs.getLong(4)) }.list()
            // route -> brand -> [sales pace milli, memo pace milli]
            val target = HashMap<Long, HashMap<Long, LongArray>>()
            fun addTarget(sqlText: String, slot: Int) {
                sql.bind(h.createQuery(sqlText).bind("m1", m1).bind("m2", m2)).map { rs, _ ->
                    val cell = target.getOrPut(rs.getLong(1)) { HashMap() }.getOrPut(rs.getLong(2)) { LongArray(2) }
                    cell[slot] += pace.milli(rs.getObject(3, LocalDate::class.java), rs.getLong(4))
                }.list()
            }
            addTarget(
                """
                SELECT t.route_id, b.id, t.month, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id JOIN app.product_node v ON v.id = s.variant_id
                  JOIN app.product_node b ON b.id = v.parent_id JOIN dw.dim_geo g ON g.route_id = t.route_id
                 WHERE t.month BETWEEN :m1 AND :m2 AND $VENDOR_CPR_ROUTE ${sql.geo} GROUP BY 1, 2, 3
                """,
                0,
            )
            addTarget(
                """
                SELECT k.route_id, k.brand_id, k.month, sum(k.memo_target) FROM app.route_brand_kpi_target k JOIN dw.dim_geo g ON g.route_id = k.route_id
                 WHERE k.month BETWEEN :m1 AND :m2 AND $VENDOR_CPR_ROUTE ${sql.geo} GROUP BY 1, 2, 3
                """,
                1,
            )

            val width = brands.size * 6
            val total = LongArray(width)           // per brand: sales target milli, sales actual, memo target milli, memo actual (4 slots of the 6; the percentages come last)
            val sums = Array(brands.size) { LongArray(4) }
            val salesBand = IntArray(4); val memoBand = IntArray(4)
            val rows = routes.map { r ->
                val v = LongArray(width)
                var rSt = 0L; var rSa = 0L; var rMt = 0L; var rMa = 0L
                brands.forEachIndexed { i, b ->
                    val a = actual[r.route_id]?.get(b.id); val t = target[r.route_id]?.get(b.id)
                    val st = t?.get(0) ?: 0L; val mt = t?.get(1) ?: 0L; val sa = (a?.get(0) ?: 0L).coerceAtLeast(0L); val ma = (a?.get(1) ?: 0L).coerceAtLeast(0L)
                    fillCell(v, i * 6, st, sa, mt, ma)
                    sums[i][0] += st; sums[i][1] += sa; sums[i][2] += mt; sums[i][3] += ma
                    rSt += st; rSa += sa; rMt += mt; rMa += ma
                }
                salesBand[pctBand(ratioBpOrNull(rSa * 1000L, rSt))]++
                memoBand[pctBand(ratioBpOrNull(rMa * 1000L, rMt))]++
                r.copy(v = v.toList())
            }
            brands.forEachIndexed { i, _ -> fillCell(total, i * 6, sums[i][0], sums[i][1], sums[i][2], sums[i][3]) }
            TrackingGrid(
                from.toString(), to.toString(), svc.clock.now().toString(), pace.rangeDays, pace.monthDays, rows.size, brands, rows, total.toList(),
                bands(salesBand, rows.size), bands(memoBand, rows.size),
            )
        }
    }

    private fun bands(counts: IntArray, routes: Int) = TrackingBands(counts.toList(), counts.map { ratioBpOrNull(it.toLong(), routes.toLong()) })

    /** One brand's six cells from the thousandths target and the achievement. */
    private fun fillCell(v: LongArray, at: Int, stMilli: Long, sa: Long, mtMilli: Long, ma: Long) {
        v[at] = (stMilli + 500L) / 1000L; v[at + 1] = sa; v[at + 2] = ratioBpOrNull(sa * 1000L, stMilli) ?: NO_PCT
        v[at + 3] = (mtMilli + 500L) / 1000L; v[at + 4] = ma; v[at + 5] = ratioBpOrNull(ma * 1000L, mtMilli) ?: NO_PCT
    }

    /** The grid as the portal's Excel file: the three header rows of the page, one row per route, the TOTAL row; percentages as the page prints them (one decimal, "-" without a target). */
    fun gridXlsx(g: TrackingGrid): ByteArray {
        val out = ByteArrayOutputStream()
        val wb = Workbook(out, "Aron", "1.0")
        val ws = wb.newWorksheet("Sales & Memo Performance")
        listOf("Territory", "Route Name", "Route Code").forEachIndexed { i, t -> ws.value(0, i, t); ws.range(0, i, 2, i).merge() }
        g.brands.forEachIndexed { i, b ->
            val c = 3 + i * 6
            ws.value(0, c, ReportOutputs.sanitize(b.name)); ws.range(0, c, 0, c + 5).merge()
            ws.value(1, c, "Sales"); ws.range(1, c, 1, c + 2).merge()
            ws.value(1, c + 3, "Memo"); ws.range(1, c + 3, 1, c + 5).merge()
            for (k in 0..1) listOf("Target", "Achievement", "Ach. %").forEachIndexed { j, t -> ws.value(2, c + k * 3 + j, t) }
        }
        ws.range(0, 0, 2, 3 + g.brands.size * 6 - 1).style().bold().fontSize(10).horizontalAlignment("center").verticalAlignment("center").fillColor("01529C").fontColor("FFFFFF").set()
        fun cells(r: Int, v: List<Long>) {
            v.forEachIndexed { i, x -> if (i % 3 == 2) ws.value(r, 3 + i, pctText(x)) else ws.value(r, 3 + i, x) }
        }
        g.rows.forEachIndexed { n, row ->
            val r = 3 + n
            ws.value(r, 0, ReportOutputs.sanitize(row.territory)); ws.value(r, 1, ReportOutputs.sanitize(row.route_name)); ws.value(r, 2, ReportOutputs.sanitize(row.route_code))
            cells(r, row.v)
            if ((n + 1) % 500 == 0) ws.flush()
        }
        val tr = 3 + g.rows.size
        ws.value(tr, 0, "TOTAL"); cells(tr, g.total)
        ws.range(tr, 0, tr, 3 + g.brands.size * 6 - 1).style().bold().fillColor("F2F2F2").set()
        wb.close()
        return out.toByteArray()
    }

    /** "21.7%" (tenths of a percent, half up from the basis points), "-" for no percentage. */
    internal fun pctText(bp: Long): String = if (bp < 0L) "-" else { val t = (bp + 5L) / 10L; "${t / 10}.${t % 10}%" }

    // ------------------------------------------------------------------ Leaderboard

    private fun productSel(level: String, code: String): String = when (level) {
        "category" -> " AND p.category_code = :pc"
        "brand" -> " AND p.brand_code = :pc"
        "variant" -> " AND p.variant_code = :pc"
        "sku" -> " AND p.sku_code = :pc"
        else -> throw bad("body.product_level")
    }.also { if (code.isBlank()) throw bad("body.product_code") }

    private fun options(h: Handle, sql: NationalSql, level: String): List<LbOption> {
        val q = when (level) {
            "sku" -> h.createQuery("SELECT p.sku_code, p.short_name FROM dw.dim_product p WHERE true ${sql.product} ORDER BY p.sku_id")
            "category", "brand", "variant" -> h.createQuery(
                "SELECT p.${level}_code, p.${level}_name FROM dw.dim_product p JOIN app.product_node n ON n.id = p.${level}_id WHERE p.${level}_code IS NOT NULL ${sql.product} GROUP BY p.${level}_code, p.${level}_name, n.sort, n.id ORDER BY n.sort, n.id",
            )
            else -> throw bad("body.product_level")
        }
        return sql.bind(q).map { rs, _ -> LbOption(rs.getString(1), rs.getString(2)) }.list().distinctBy { it.code }
    }

    private fun geos(h: Handle, sql: NationalSql, nodeLevel: String, nodeId: Long?): List<LbGeo> {
        val node = if (nodeLevel == "national") "" else " AND g.${nodeLevel}_id = :nodeId"
        val q = sql.bind(h.createQuery("SELECT DISTINCT g.zone_id, g.zone_name, g.territory_id, g.territory_name, g.division_id, g.division_name, g.wing_id, g.wing_name FROM dw.dim_geo g WHERE $VENDOR_CPR_ROUTE ${sql.geo}$node ORDER BY g.wing_id, g.division_id, g.territory_id, g.zone_id"))
        if (nodeLevel != "national") q.bind("nodeId", nodeId)
        return q.map { rs, _ -> LbGeo(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getLong(5), rs.getString(6), rs.getLong(7), rs.getString(8)) }.list().distinctBy { it.zone }
    }

    /** Actual and pace target per zone (and per category when [byCategory]) over the window, for the products of [prod], inside the node when one is named. */
    private fun facts(h: Handle, sql: NationalSql, from: LocalDate, to: LocalDate, pace: Pace, prod: String, bindProd: (Query) -> Unit, nodeLevel: String, nodeId: Long?, byCategory: Boolean): Facts {
        val cat = if (byCategory) "p.category_code" else "''::text"
        val node = if (nodeLevel == "national") "" else " AND g.${nodeLevel}_id = :nodeId"
        fun <T> run(q: Query, row: (java.sql.ResultSet) -> T): List<T> {
            sql.bind(q)
            if (nodeLevel != "national") q.bind("nodeId", nodeId)
            bindProd(q)
            return q.map { rs, _ -> row(rs) }.list()
        }
        val actual = HashMap<Pair<Long, String>, Long>()
        run(
            h.createQuery(
                """
                SELECT g.zone_id, $cat, sum(a.sold_qty_base) FROM dw.agg_daily_route_sku a JOIN dw.dim_geo g ON g.route_id = a.route_id JOIN dw.dim_product p ON p.sku_id = a.sku_id
                 WHERE a.business_date BETWEEN :f AND :t AND $VENDOR_CPR_ROUTE ${sql.geo}$node ${sql.product}$prod GROUP BY 1, 2
                """,
            ).bind("f", from).bind("t", to),
        ) { rs -> actual[rs.getLong(1) to rs.getString(2)] = rs.getLong(3) }
        val paceMap = HashMap<Pair<Long, String>, Long>(); val monthly = HashMap<Pair<Long, String>, Long>()
        run(
            h.createQuery(
                """
                SELECT g.zone_id, $cat, t.month, sum(t.qty_base) FROM app.route_monthly_target t JOIN dw.dim_geo g ON g.route_id = t.route_id JOIN dw.dim_product p ON p.sku_id = t.sku_id
                 WHERE t.month BETWEEN :m1 AND :m2 AND $VENDOR_CPR_ROUTE ${sql.geo}$node ${sql.product}$prod GROUP BY 1, 2, 3
                """,
            ).bind("m1", YearMonth.from(from).atDay(1)).bind("m2", YearMonth.from(to).atDay(1)),
        ) { rs ->
            val k = rs.getLong(1) to rs.getString(2); val qty = rs.getLong(4)
            paceMap.merge(k, pace.milli(rs.getObject(3, LocalDate::class.java), qty)) { a, b -> a + b }
            monthly.merge(k, qty) { a, b -> a + b }
        }
        return Facts(actual, paceMap, monthly)
    }

    private fun rollup(geos: List<LbGeo>, level: String, facts: Facts, cat: String): List<Pair<LbGeo, Fig>> {
        val byId = LinkedHashMap<Long, Pair<LbGeo, Fig>>()
        for (g in geos) {
            val e = byId.getOrPut(g.idOf(level)) { g to Fig() }
            val k = g.zone to cat
            e.second.actual += facts.actual[k] ?: 0L; e.second.pace += facts.pace[k] ?: 0L; e.second.monthly += facts.monthly[k] ?: 0L
        }
        return byId.values.toList()
    }

    private class Ctx(val elapsed: Int, val daysInMonth: Int)

    private fun projection(actual: Long, c: Ctx): Long? = if (c.elapsed <= 0) null else (2L * actual.coerceAtLeast(0L) * c.daysInMonth + c.elapsed) / (2L * c.elapsed)

    private fun node(level: String, g: LbGeo, f: Fig, c: Ctx, shareDen: Long): LbNode = LbNode(
        g.idOf(level), g.nameOf(level), g.parentOf(level),
        g.wingName, if (level == "wing") null else g.divName, if (level == "wing" || level == "division") null else g.terrName,
        f.monthly, (f.pace + 500L) / 1000L, f.actual, projection(f.actual, c), ratioBpOrNull(f.actual * 1000L, f.pace), ratioBpOrNull(f.actual, f.monthly),
        if (shareDen > 0L) ratioBpOrNull(f.actual, shareDen) else null,
    )

    fun performance(caller: NationalCaller, req: LeaderboardRequest): LeaderboardView {
        val (from, to) = range(req.from, req.to)
        val nodeLevel = req.level
        if (nodeLevel != "national" && nodeLevel !in listOf("wing", "division", "territory")) throw bad("body.level")
        if (nodeLevel != "national" && (req.node_id ?: 0L) <= 0L) throw ApiProblem(ProblemCode.ERR_VALIDATION, "node_id required", errors = listOf(FieldError("body.node_id", "required")))
        val sql = NationalSql(caller, NationalDashboardFilter())
        return svc.read { h ->
            val productLevel = req.product_level
            val opts = options(h, sql, productLevel)
            val code = req.product_code?.takeIf { it.isNotBlank() } ?: opts.firstOrNull()?.code ?: ""
            val prod = productSel(productLevel, code)
            val pace = pace(h, from, to)
            val geos = geos(h, sql, nodeLevel, req.node_id)
            // A node outside the reach reads no zone at all: refused like an unknown one (no existence leak).
            if (nodeLevel != "national" && geos.isEmpty()) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "node is outside your reach")
            val facts = facts(h, sql, from, to, pace, prod, { it.bind("pc", code) }, nodeLevel, req.node_id, false)
            val today = svc.today()
            val elapsedEnd = minOf(to, today.minusDays(1))
            val ctx = Ctx(if (elapsedEnd.isBefore(from)) 0 else (elapsedEnd.toEpochDay() - from.toEpochDay() + 1).toInt(), YearMonth.from(to).lengthOfMonth())
            val whole = Fig()
            for (g in geos) { val k = g.zone to ""; whole.actual += facts.actual[k] ?: 0L; whole.pace += facts.pace[k] ?: 0L; whole.monthly += facts.monthly[k] ?: 0L }
            val first = geos.firstOrNull()
            val self = if (nodeLevel == "national" || first == null) LbNode(0, "All Wings", null, null, null, null, whole.monthly, (whole.pace + 500L) / 1000L, whole.actual, projection(whole.actual, ctx), ratioBpOrNull(whole.actual * 1000L, whole.pace), ratioBpOrNull(whole.actual, whole.monthly), null)
            else node(nodeLevel, first, whole, ctx, 0L)
            val below = if (nodeLevel == "national") LB_LEVELS.take(3) else LB_LEVELS.drop(LB_LEVELS.indexOf(nodeLevel) + 1)
            val levels = below.map { lv ->
                val nodes = rollup(geos, lv, facts, "")
                val den = nodes.sumOf { it.second.actual }
                LbLevel(lv, nodes.map { (g, f) -> node(lv, g, f, ctx, den) })
            }
            LeaderboardView(
                from.toString(), to.toString(), productLevel, code, nodeLevel, self, levels, opts, ctx.elapsed, ctx.daysInMonth, pace.rangeDays, pace.monthDays,
                cfgInt(LB_AMBER_KEY, 60), cfgInt(LB_BLUE_KEY, 80), svc.clock.now().toString(),
            )
        }
    }

    fun byProduct(caller: NationalCaller, req: LbByProductRequest): LbByProduct {
        val (from, to) = range(req.from, req.to)
        val level = req.level
        if (level != "division" && level != "territory") throw bad("body.level")
        val sql = NationalSql(caller, req.filter)
        return svc.read { h ->
            val pace = pace(h, from, to)
            val geos = geos(h, sql, "national", null)
            val everyone = geos(h, NationalSql(caller, NationalDashboardFilter()), "national", null)
            val facts = facts(h, sql, from, to, pace, "", { }, "national", null, true)
            val cats = CATEGORY_ORDER
            val ids = LinkedHashMap<Long, LbGeo>()
            geos.forEach { ids.putIfAbsent(it.idOf(level), it) }
            val perCat = cats.associateWith { c -> rollup(geos, level, facts, c).associate { it.first.idOf(level) to it.second } }
            val items = ids.values.map { g ->
                LbProductRow(g.idOf(level), g.nameOf(level), g.parentOf(level), cats.map { c ->
                    val f = perCat.getValue(c)[g.idOf(level)] ?: Fig()
                    LbCell(f.actual, (f.pace + 500L) / 1000L, ratioBpOrNull(f.actual * 1000L, f.pace))
                })
            }
            val selected = if (level == "division") req.filter.division_ids.size else req.filter.territory_ids.size
            LbByProduct(from.toString(), to.toString(), level, everyone.map { it.idOf(level) }.distinct().size, selected, cats, items, svc.clock.now().toString())
        }
    }
}
