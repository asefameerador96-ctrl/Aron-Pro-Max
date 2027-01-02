package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Report handlers, batch E (lane reports-geo, D-GEOREP-01): the geo and call reports of docs/reports/01, 10 and 12, read through the stable views
 * `dw.v_visit`, `dw.v_sr_call`, `dw.v_outlet_route_period`, `dw.v_outlet_base_location` (V0236) and `dw.dim_geo`.
 *
 * Scope: the engine's reach and selectors (zones, routes; the client sends no scope ids). The reports carry outlet-level call facts that cannot be cut by brand, so
 * the BRAND level is refused (as the geo-validation dashboard and the Sales Journey do); every other portal level reads its own geography.
 * Friday is the weekly holiday: it has no day block and a call dated on a Friday is a data error that no report counts (public holidays: open question D-GEOREP-03).
 * Only calls entered on the phone count (`entry_source = 'device'`, visit kind `sr_call`): a backfilled paper entry has no geo-fence check and Web Entry has no outlet.
 */
internal val GEO_REPORT_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

/** Shared helpers of the wide layouts: one block of columns per non-Friday day of the period. */
internal object WideLayout {
    /** A wide layout is one month on a screen; a longer period would be hundreds of columns. */
    const val MAX_SPAN_DAYS = 62L
    private val KEY = DateTimeFormatter.BASIC_ISO_DATE
    private val LABEL = DateTimeFormatter.ofPattern("dd-MMM-yy", Locale.ENGLISH)

    fun days(ctx: ReportContext): List<LocalDate> =
        generateSequence(ctx.from) { it.plusDays(1) }.takeWhile { !it.isAfter(ctx.to) }.filter { it.dayOfWeek != DayOfWeek.FRIDAY }.toList()

    fun checkSpan(ctx: ReportContext) {
        if (ChronoUnit.DAYS.between(ctx.from, ctx.to) + 1 > MAX_SPAN_DAYS) {
            throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "this report is one month wide at most", errors = listOf(FieldError("body.period", "out_of_range")))
        }
    }

    fun key(day: LocalDate, member: String) = "d${day.format(KEY)}_$member"
    fun label(day: LocalDate, member: String) = "${day.format(LABEL)} $member"
    /** A DATE literal built from a [LocalDate] (ISO digits only: nothing a caller wrote reaches the SQL text). */
    fun lit(day: LocalDate) = "DATE '$day'"

    /** The non-Friday days as a relation `days(day)`; an empty list (a period of one Friday) yields no rows. */
    fun daysCte(days: List<LocalDate>) =
        if (days.isEmpty()) "days AS (SELECT CAST(NULL AS date) AS day WHERE false)" else "days AS (SELECT * FROM (VALUES ${days.joinToString(", ") { "(${lit(it)})" }}) v(day))"
}

/** The geography identifying columns of the route layout (report 01) and its territory prefix. */
private val PROGRESSION_ID_COLS = listOf(
    col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division_Code", "string"), col("division", "Division", "string"),
    col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("house_code", "House_Code", "string"), col("house", "House", "string"),
    col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
)
private val PROGRESSION_TOTAL_COLS = listOf(
    col("tot_total_outlets", "Total: Total Outlets", "integer"), col("tot_covered", "Total: Geo-Fencing Covered Outlets", "integer"),
    col("tot_cover_pct", "Total: Geo-Fencing Cover %", "pct", unit = "%"), col("tot_any_time", "Total: Geo-Fenced At Any Time In Period", "integer"),
)

/**
 * `geo-fencing-progression` (docs/reports/01): how many outlets the SRs called on while standing at the outlet, per route (default) or per territory (`location` = `territory`), one block of
 * Total Outlets, Scheduled Outlets, Geo-Fencing Covered Outlets and Cover % per non-Friday day, then the Total block of the period.
 *  - Total Outlets of a day: outlets assigned to the route on that date AND active that date (`dw.v_outlet_route_period`): historical, never today's list.
 *  - Scheduled Outlets: the same outlets when the route's visit days (`app.route_planned`, else the route's mask) include the weekday, else 0. Cover % = Covered / Scheduled (null when 0).
 *  - Which calls count as covered: `cfg.report.geo_count_rule` (V0435), `any_location` (default, as the previous system) or `in_radius`, the rule of the next line.
 *  - Covered: distinct outlets with at least one completed, non-voided call of that day inside the radius applied (`within_fence`: the server's verdict, else the phone's), counted under the route
 *    the outlet was assigned to on that date. A mocked fix is never in range.
 *  - Total block: outlets assigned to the route and active on the LAST day of the period; covered = those with a geo-fenced call at any time in the period (a distinct count, never the sum of the days);
 *    Cover % = covered / total; "At any time" counts closed outlets too and is shown apart. Territory = the sum of its routes' counts, percentages recomputed from the sums.
 *  - Routes: SR routes of the reach, normal and manual (dummy BR and Institutional routes never download and have no outlets of their own). Route view `flag`: `no_outlets`, `manual_route` (Web Entry),
 *    `never_geo_fenced` (outlets and no geo-fenced call all period: the TSO and DMO exception list).
 * Layout (lane reports-parity-2, G-38, D-REPORTS-PARITY-07), chosen by `cfg.report.geo_progression_layout`:
 *  - `vendor`: per day Total Outlets, Geo-Fencing Covered Outlets, Geo-Fencing Cover % (the OLD daily %: covered / Total Outlets, an unrounded fraction of 1), the Total block the same three
 *    (covered = distinct outlets geo-fenced at any time in the period), then the empty `AMO Visit` column of the source file (route view).
 *  - `both` (default): the vendor three, then Scheduled Outlets and Scheduled Cover % (covered / scheduled, in percent); the Total block adds Covered (Active On Last Day); AMO Visit and Flag.
 *  - `new`: the layout before this lane, unchanged (four columns per day, Cover % on the scheduled basis under the name Geo-Fencing Cover %).
 * Total Outlets stays historical in every layout (the count of each date, owner question 3 of the lane spec); the previous system prints today's count on every day.
 */
object GeoFencingProgressionReport : ReportHandler {
    override val roles: Set<Role> = GEO_REPORT_ROLES
    override val dynamicColumns: Boolean = true
    override val definition = definition(
        "geo-fencing-progression", "Geo Fencing Progression", "geo", "route or territory x day block",
        PROGRESSION_ID_COLS + PROGRESSION_TOTAL_COLS + col("flag", "Flag", "string"),
        listOf("period", "geo", "location"), bn = "জিও ফেন্সিং অগ্রগতি",
    )

    private fun territoryView(ctx: ReportContext) = ctx.query.location == "territory"

    override fun check(ctx: ReportContext) {
        if (ctx.query.location != null && ctx.query.location !in setOf("route", "territory")) {
            throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "location must be route or territory", errors = listOf(FieldError("body.location", "not_supported")))
        }
        WideLayout.checkSpan(ctx)
    }

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ids = if (territoryView(ctx)) PROGRESSION_ID_COLS.take(6) else PROGRESSION_ID_COLS
        val layout = ctx.settings.geoLayout
        val perDay = WideLayout.days(ctx).flatMap { d ->
            val total = col(WideLayout.key(d, "total_outlets"), WideLayout.label(d, "Total Outlets"), "integer")
            val sched = col(WideLayout.key(d, "scheduled_outlets"), WideLayout.label(d, "Scheduled Outlets"), "integer")
            val covered = col(WideLayout.key(d, "covered_outlets"), WideLayout.label(d, "Geo-Fencing Covered Outlets"), "integer")
            val old = col(WideLayout.key(d, "total_cover_pct"), WideLayout.label(d, "Geo-Fencing Cover %"), "decimal", unit = "fraction")
            when (layout) {
                "new" -> listOf(total, sched, covered, col(WideLayout.key(d, "cover_pct"), WideLayout.label(d, "Geo-Fencing Cover %"), "pct", unit = "%"))
                "vendor" -> listOf(total, covered, old)
                else -> listOf(total, covered, old, sched, col(WideLayout.key(d, "cover_pct"), WideLayout.label(d, "Scheduled Cover %"), "pct", unit = "%"))
            }
        }
        val vendorTotals = listOf(
            col("tot_total_outlets", "Total: Total Outlets", "integer"), col("tot_any_time", "Total: Geo-Fencing Covered Outlets", "integer"),
            col("tot_any_cover_pct", "Total: Geo-Fencing Cover %", "decimal", unit = "fraction"),
        )
        val totals = when (layout) {
            "new" -> PROGRESSION_TOTAL_COLS
            "vendor" -> vendorTotals
            else -> vendorTotals + col("tot_covered", "Total: Covered (Active On Last Day)", "integer")
        }
        val tail = when {
            territoryView(ctx) -> emptyList()
            layout == "new" -> listOf(col("flag", "Flag", "string"))
            layout == "vendor" -> listOf(col("amo_visit", "AMO Visit", "string"))
            else -> listOf(col("amo_visit", "AMO Visit", "string"), col("flag", "Flag", "string"))
        }
        return ids + perDay + totals + tail
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val days = WideLayout.days(ctx)
        val fence = "v.visit_kind = 'sr_call' AND v.entry_source = 'device' AND v.is_effective AND v.completed AND ${ctx.settings.capturedClause("v")} AND extract(isodow FROM v.business_date) <> 5"
        val perDay = days.joinToString(",\n               ") { d ->
            val l = WideLayout.lit(d)
            "coalesce(max(b.total_n) FILTER (WHERE b.day = $l), 0)::int AS \"${WideLayout.key(d, "total_outlets")}\", " +
                "coalesce(max(b.sched_n) FILTER (WHERE b.day = $l), 0)::int AS \"${WideLayout.key(d, "scheduled_outlets")}\", " +
                "coalesce(max(b.cov_n) FILTER (WHERE b.day = $l), 0)::int AS \"${WideLayout.key(d, "covered_outlets")}\""
        }
        val inner = """
            WITH r AS (
              SELECT g.route_id, g.route_code, g.route_name, g.route_class, g.zone_id, g.zone_name, g.house_name, g.territory_name, g.division_name, g.wing_name, ro.visit_days_mask,
                     hs.code AS house_code, z.code AS zone_code, t.code AS territory_code, dv.code AS division_code, w.code AS wing_code
                FROM dw.dim_geo g JOIN app.route ro ON ro.id = g.route_id JOIN app.zone z ON z.id = g.zone_id JOIN app.territory t ON t.id = g.territory_id
                JOIN app.division dv ON dv.id = g.division_id JOIN app.wing w ON w.id = g.wing_id LEFT JOIN app.house hs ON hs.id = g.house_id
               WHERE g.route_kind = 'sr' AND g.route_class IN ('normal', 'manual') AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("g.route_id")}
                 AND (g.status = 'active' OR EXISTS (SELECT 1 FROM dw.v_outlet_route_period q WHERE q.route_id = g.route_id
                                                      AND (q.valid_to IS NULL OR q.valid_to > :from) AND (q.valid_from IS NULL OR q.valid_from <= :to)))
            ), ${WideLayout.daysCte(days)},
            tot AS (
              SELECT p.route_id, dy.day, count(*)::int AS total_n,
                     count(*) FILTER (WHERE ((coalesce(rp.visit_days_mask, r.visit_days_mask)::int >> ((extract(isodow FROM dy.day)::int + 1) % 7)) & 1) = 1)::int AS sched_n
                FROM r JOIN dw.v_outlet_route_period p ON p.route_id = r.route_id
                JOIN days dy ON (p.valid_from IS NULL OR dy.day >= p.valid_from) AND (p.valid_to IS NULL OR dy.day < p.valid_to)
                LEFT JOIN app.route_planned rp ON rp.route_id = r.route_id AND dy.day >= rp.valid_from AND (rp.valid_to IS NULL OR dy.day < rp.valid_to)
               GROUP BY p.route_id, dy.day
            ), cc AS (
              SELECT DISTINCT p.route_id, v.business_date AS day, v.outlet_id
                FROM dw.v_visit v
                JOIN dw.v_outlet_route_period p ON p.outlet_id = v.outlet_id AND (p.valid_from IS NULL OR v.business_date >= p.valid_from) AND (p.valid_to IS NULL OR v.business_date < p.valid_to)
                JOIN r ON r.route_id = p.route_id
               WHERE v.business_date BETWEEN :from AND :to AND $fence
            ), cov AS (SELECT route_id, day, count(*)::int AS n FROM cc GROUP BY route_id, day),
            anyt AS (SELECT route_id, count(DISTINCT outlet_id)::int AS n FROM cc GROUP BY route_id),
            me AS (
              SELECT p.route_id, p.outlet_id FROM dw.v_outlet_route_period p JOIN r ON r.route_id = p.route_id
               WHERE (p.valid_from IS NULL OR :to >= p.valid_from) AND (p.valid_to IS NULL OR :to < p.valid_to)
            ), mcov AS (
              SELECT me.route_id, count(*)::int AS total_n,
                     count(*) FILTER (WHERE EXISTS (SELECT 1 FROM dw.v_visit v WHERE v.outlet_id = me.outlet_id AND v.business_date BETWEEN :from AND :to AND $fence))::int AS cov_n
                FROM me GROUP BY me.route_id
            ), b AS (
              SELECT r.route_id, dy.day, coalesce(tot.total_n, 0) AS total_n, coalesce(tot.sched_n, 0) AS sched_n, coalesce(cov.n, 0) AS cov_n
                FROM r CROSS JOIN days dy LEFT JOIN tot ON tot.route_id = r.route_id AND tot.day = dy.day LEFT JOIN cov ON cov.route_id = r.route_id AND cov.day = dy.day
            )
            SELECT r.wing_code, r.wing_name AS wing, r.division_code, r.division_name AS division, r.territory_code, r.territory_name AS territory, r.house_code, r.house_name AS house,
                   r.zone_code, r.zone_name AS zone, r.route_code, r.route_name AS route${if (perDay.isEmpty()) "" else ",\n               $perDay"},
                   coalesce(mc.total_n, 0) AS tot_total_outlets, coalesce(mc.cov_n, 0) AS tot_covered, coalesce(an.n, 0) AS tot_any_time,
                   CASE WHEN coalesce(mc.total_n, 0) = 0 AND coalesce(max(b.total_n), 0) = 0 THEN 'no_outlets' WHEN r.route_class = 'manual' THEN 'manual_route'
                        WHEN coalesce(an.n, 0) = 0 THEN 'never_geo_fenced' END AS flag
              FROM r LEFT JOIN b ON b.route_id = r.route_id LEFT JOIN mcov mc ON mc.route_id = r.route_id LEFT JOIN anyt an ON an.route_id = r.route_id
             GROUP BY r.route_id, r.route_code, r.route_name, r.route_class, r.zone_name, r.house_name, r.territory_name, r.division_name, r.wing_name, r.house_code, r.zone_code,
                      r.territory_code, r.division_code, r.wing_code, mc.total_n, mc.cov_n, an.n
        """.trimIndent()
        val pct = { cov: String, base: String -> "round(100.0 * $cov / nullif($base, 0), 2)" }
        // The old daily %: covered / Total Outlets as an unrounded fraction of 1 (numeric division; null when there is no outlet).
        val frac = { cov: String, base: String -> "(($cov)::numeric / nullif($base, 0))" }
        val layout = ctx.settings.geoLayout
        val terr = territoryView(ctx)
        // One day block and the Total block in the order of [columns]; [v] turns a count column of the route rows into the expression of this view (the column itself, or its sum).
        val v = { name: String -> if (terr) "sum(q.\"$name\")::int" else "q.\"$name\"" }
        val dayOut = days.flatMap { d ->
            val tk = WideLayout.key(d, "total_outlets"); val sk = WideLayout.key(d, "scheduled_outlets"); val ck = WideLayout.key(d, "covered_outlets")
            val total = "${v(tk)} AS \"$tk\""; val sched = "${v(sk)} AS \"$sk\""; val covered = "${v(ck)} AS \"$ck\""
            val old = "${frac(v(ck), v(tk))} AS \"${WideLayout.key(d, "total_cover_pct")}\""
            val new = "${pct(v(ck), v(sk))} AS \"${WideLayout.key(d, "cover_pct")}\""
            when (layout) { "new" -> listOf(total, sched, covered, new); "vendor" -> listOf(total, covered, old); else -> listOf(total, covered, old, sched, new) }
        }
        val vendorTotals = listOf("${v("tot_total_outlets")} AS tot_total_outlets", "${v("tot_any_time")} AS tot_any_time", "${frac(v("tot_any_time"), v("tot_total_outlets"))} AS tot_any_cover_pct")
        val totalOut = when (layout) {
            "new" -> listOf("${v("tot_total_outlets")} AS tot_total_outlets", "${v("tot_covered")} AS tot_covered", "${pct(v("tot_covered"), v("tot_total_outlets"))} AS tot_cover_pct", "${v("tot_any_time")} AS tot_any_time")
            "vendor" -> vendorTotals
            else -> vendorTotals + "${v("tot_covered")} AS tot_covered"
        }
        val tailOut = when {
            terr -> emptyList()
            layout == "new" -> listOf("q.flag")
            layout == "vendor" -> listOf("NULL::text AS amo_visit")
            else -> listOf("NULL::text AS amo_visit", "q.flag")
        }
        val sql = if (!terr) {
            """
            SELECT ${(listOf("q.wing_code", "q.wing", "q.division_code", "q.division", "q.territory_code", "q.territory", "q.house_code", "q.house", "q.zone_code", "q.zone", "q.route_code", "q.route") + dayOut + totalOut + tailOut).joinToString(", ")}
              FROM ($inner) q
            """.trimIndent()
        } else {
            """
            SELECT ${(listOf("q.wing_code", "q.wing", "q.division_code", "q.division", "q.territory_code", "q.territory") + dayOut + totalOut).joinToString(", ")}
              FROM ($inner) q
             GROUP BY q.wing_code, q.wing, q.division_code, q.division, q.territory_code, q.territory
            """.trimIndent()
        }
        return SqlSpec(sql, totalColumns = listOf("tot_total_outlets", "tot_covered", "tot_any_time"))
    }
}

/**
 * `by-outlet-geo-capture` (docs/reports/10): one row per outlet assigned to a route of the reach at any time in the period while active, closed-during-period outlets included (their current status
 * is the last column), with the days the outlet was called on inside its geo-fence and whether its base location was updated.
 *  - Route: the outlet's latest assignment in the period (`dw.v_outlet_route_period`).
 *  - Which calls count: `cfg.report.geo_count_rule` (V0435). `any_location` (default, the previous system: checked on 738,279 shops) counts every completed call with a real position from the
 *    start of the period; `in_radius` is the rule of the next lines.
 *  - Capture_Count: distinct non-Friday business dates in the period with a completed, non-voided phone call at the outlet inside the radius applied, counted only from the date of the first approved
 *    base location update on (`dw.v_outlet_base_location.first_update_on`); an outlet with no such update (it carries its migrated location) counts from the start of the period (D-GEOREP-03).
 *    Several calls on one day count once. Link to report 01: outlets with Capture_Count > 0 = the covered outlets of the period; SUM(Capture_Count) = the sum of the daily covered outlets.
 *  - Is_Base_Update: Yes when an approved base location update exists (capture, force-sale location change, base update, portal edit or verification), else No.
 * Not verified: whether a location change needs both the AMO and the TSO in our workflow (the source says so; our pipeline is AMO verification then portal approval).
 */
object ByOutletGeoCaptureReport : ReportHandler {
    override val setJoins get() = true
    override val roles: Set<Role> = GEO_REPORT_ROLES
    override val definition = definition(
        "by-outlet-geo-capture", "By Outlet Geo Capture", "geo", "outlet",
        listOf(
            col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"),
            col("house", "House", "string"), col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
            col("outlet_code", "Outlet_Code", "string"), col("outlet_name", "Outlet_Name", "string"), col("capture_count", "Capture_Count", "integer", unit = "days"),
            col("is_base_update", "Is_Base_Update", "string"), col("outlet_status", "Outlet_Status", "string"),
        ),
        listOf("period", "geo"), bn = "আউটলেট অনুযায়ী জিও ক্যাপচার",
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val sinceUpdate = if (ctx.settings.geoCountRule == "in_radius") "\n             AND (b.first_update_on IS NULL OR v.business_date >= b.first_update_on)" else ""
        return SqlSpec(
        """
        WITH per AS MATERIALIZED (
          SELECT DISTINCT ON (p.outlet_id) p.outlet_id, p.route_id
            FROM dw.v_outlet_route_period p JOIN dw.dim_geo g ON g.route_id = p.route_id
           WHERE (p.valid_to IS NULL OR p.valid_to > :from) AND (p.valid_from IS NULL OR p.valid_from <= :to)
             AND g.route_kind = 'sr' AND g.route_class IN ('normal', 'manual') AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("p.route_id")}
           ORDER BY p.outlet_id, coalesce(p.valid_from, DATE '1900-01-01') DESC, p.route_id
        ), b AS MATERIALIZED ( -- of the outlets listed only: the view groups the location history of every outlet
          SELECT x.outlet_id, x.first_update_on, x.base_updated FROM dw.v_outlet_base_location x WHERE x.outlet_id = ANY (ARRAY(SELECT outlet_id FROM per))
        ), cap AS (
          SELECT per.outlet_id, count(DISTINCT v.business_date)::int AS n
            FROM per JOIN dw.v_visit v ON v.outlet_id = per.outlet_id
            LEFT JOIN b ON b.outlet_id = per.outlet_id
           WHERE v.outlet_id = ANY (ARRAY(SELECT outlet_id FROM per)) AND v.business_date BETWEEN :from AND :to AND extract(isodow FROM v.business_date) <> 5
             AND v.visit_kind = 'sr_call' AND v.entry_source = 'device' AND v.is_effective AND v.completed AND ${ctx.settings.capturedClause("v")}$sinceUpdate
           GROUP BY per.outlet_id
        )
        SELECT g.wing_name AS wing, g.division_name AS division, t.code AS territory_code, g.territory_name AS territory, g.house_name AS house, z.code AS zone_code, g.zone_name AS zone,
               g.route_code, g.route_name AS route, o.outlet_code, o.outlet_name, coalesce(cap.n, 0) AS capture_count,
               CASE WHEN coalesce(b.base_updated, false) THEN 'Yes' ELSE 'No' END AS is_base_update, o.status AS outlet_status
          FROM per JOIN dw.dim_geo g ON g.route_id = per.route_id JOIN app.territory t ON t.id = g.territory_id JOIN app.zone z ON z.id = g.zone_id
          JOIN dw.v_dim_outlet o ON o.outlet_id = per.outlet_id
          LEFT JOIN cap ON cap.outlet_id = per.outlet_id LEFT JOIN b ON b.outlet_id = per.outlet_id
         WHERE o.outlet_id = ANY (ARRAY(SELECT outlet_id FROM per))
        """,
        totalColumns = listOf("capture_count"),
        )
    }
}

/** The identifying columns of the two call-detail layouts (report 12), one order for both: Sr_Id before Outlet_Code. */
private val CALL_ID_COLS = listOf(
    col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"),
    col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"), col("sr_id", "Sr_Id", "string"),
    col("outlet_code", "Outlet_Code", "string"), col("outlet_name", "Outlet_Name", "string"), col("owner_name", "Owner_Name", "string", pii = true),
)

/** The outer SELECT shared by both call layouts: outlet-level identity from the outlet's latest call in the period, then the day blocks of the inner `a`. */
private fun callOuter(dayCols: String) = """
    SELECT g.wing_name AS wing, g.division_name AS division, t.code AS territory_code, g.territory_name AS territory, g.zone_name AS zone, g.route_code, g.route_name AS route,
           u.username AS sr_id, o.outlet_code, o.outlet_name, ao.owner_name$dayCols
      FROM a LEFT JOIN dw.dim_geo g ON g.route_id = a.route_id LEFT JOIN app.territory t ON t.id = g.territory_id
      JOIN app.app_user u ON u.id = a.user_id JOIN dw.v_dim_outlet o ON o.outlet_id = a.outlet_id JOIN app.outlet ao ON ao.id = a.outlet_id
""".trimIndent()

private fun callScope(ctx: ReportContext, alias: String) =
    "$alias.business_date BETWEEN :from AND :to AND extract(isodow FROM $alias.business_date) <> 5 AND ${ctx.zoneClause("$alias.zone_id")} AND ${ctx.routeClause("coalesce($alias.route_id, -1)")}"

/** `repeat_sale` is the phone's Sales Journey status: reported only while `cfg.sale.journey_repeat_sale_enabled` is on, otherwise `new_sale`. */
private fun statusExpr(ctx: ReportContext, c: String) = if (ctx.repeatSaleEnabled) "$c.sale_status" else "CASE WHEN $c.sale_status = 'repeat_sale' THEN 'new_sale' ELSE $c.sale_status END"

/**
 * `by-outlet-zero-memo-reasoning` (docs/reports/12, layout a): which outlets were visited and did not buy, on which day and why. One row per outlet with at least one zero-memo call in the period; per non-Friday
 * day Sales_Status and Reason of the outlet's FINAL completed call that day when that call is a zero-memo call (completed, no active sale memo: never made, or edited down to zero), `--` otherwise. An outlet
 * that had a zero call and later sold is not shown that day. Reason is the label of the zero_sale_reason code the SR chose (Stock Available, Outlet Closed during visit, Absence of owner, Insufficient Cash);
 * "Not recorded" when a zero call carries none. Sr_Id and route are those of the outlet's latest such call in the period. Owner_Name is a personal column (masked without the claim).
 */
object ByOutletZeroMemoReasoningReport : ReportHandler {
    override val roles: Set<Role> = GEO_REPORT_ROLES
    override val dynamicColumns: Boolean = true
    override val definition = definition(
        "by-outlet-zero-memo-reasoning", "By Outlet Zero Memo Reasoning", "field_force", "outlet x day block", CALL_ID_COLS, listOf("period", "geo"),
        bn = "আউটলেট অনুযায়ী জিরো মেমোর কারণ",
    )

    override fun check(ctx: ReportContext) = WideLayout.checkSpan(ctx)

    override fun columns(ctx: ReportContext): List<ReportColumn> =
        CALL_ID_COLS + WideLayout.days(ctx).flatMap { d ->
            listOf(col(WideLayout.key(d, "sales_status"), WideLayout.label(d, "Sales_Status"), "string"), col(WideLayout.key(d, "reason"), WideLayout.label(d, "Reason"), "string"))
        }

    override fun spec(ctx: ReportContext): SqlSpec {
        val perDay = WideLayout.days(ctx).joinToString("") { d -> ",\n           a.\"${WideLayout.key(d, "sales_status")}\", a.\"${WideLayout.key(d, "reason")}\"" }
        val inner = WideLayout.days(ctx).joinToString("") { d ->
            val l = WideLayout.lit(d)
            ",\n               coalesce(max(CASE WHEN z.business_date = $l THEN z.status END), '--') AS \"${WideLayout.key(d, "sales_status")}\"," +
                "\n               coalesce(max(CASE WHEN z.business_date = $l THEN z.reason END), '--') AS \"${WideLayout.key(d, "reason")}\""
        }
        return SqlSpec(
            """
            WITH z AS (
              SELECT c.outlet_id, c.route_id, c.user_id, c.business_date, ${statusExpr(ctx, "c")} AS status, coalesce(ci.label_en, c.zero_sale_reason_code, 'Not recorded') AS reason
                FROM dw.v_sr_call c
                LEFT JOIN LATERAL (SELECT i.label_en FROM app.code_list_item i WHERE i.list_key = 'zero_sale_reason' AND i.code = c.zero_sale_reason_code
                                    ORDER BY (i.valid_from <= c.business_date AND (i.valid_to IS NULL OR i.valid_to > c.business_date)) DESC, i.valid_from DESC LIMIT 1) ci ON true
               WHERE c.is_final_of_day AND c.zero_call AND ${callScope(ctx, "c")}
            ), a AS (
              SELECT z.outlet_id, (array_agg(z.route_id ORDER BY z.business_date DESC))[1] AS route_id, (array_agg(z.user_id ORDER BY z.business_date DESC))[1] AS user_id$inner
                FROM z GROUP BY z.outlet_id
            )
            ${callOuter(perDay)}
            """.trimIndent(),
        )
    }
}

/**
 * `by-outlet-no-internet-memo` (docs/reports/12, layout b): the outlets in no-network areas. One row per outlet with at least one completed call created while the phone had no internet (the offline flag of
 * report 11; the flag stays after sync); per non-Friday day, for the outlet's last such call: Sale_Status, Internet_Speed, Data_Connection and Zero_Sale (Yes when the call ended without a sale), `--` when none.
 *  - Internet_Speed is 0 for every call listed, as in the previous system: the phone had no internet (no speed test is made: budgets of docs/04, D-GEOCALL-03). Data_Connection is an approximation from the connection facts of the close: Yes when the active network
 *    was cellular, No for wifi, ethernet, other or none, n/a when the phone sent none (older build). OPEN QUESTION for the owner: the exact mobile-data switch needs a new permission.
 * Links: per route, the offline calls = Offline_Call of report 11 only in the memo-bearing part (report 11 counts memos; this report counts calls, so a zero-sale offline call is here and not there).
 */
object ByOutletNoInternetMemoReport : ReportHandler {
    override val roles: Set<Role> = GEO_REPORT_ROLES
    override val dynamicColumns: Boolean = true
    override val definition = definition(
        "by-outlet-no-internet-memo", "By Outlet No Internet Memo", "field_force", "outlet x day block", CALL_ID_COLS, listOf("period", "geo"),
        bn = "আউটলেট অনুযায়ী ইন্টারনেট ছাড়া মেমো",
    )

    override fun check(ctx: ReportContext) = WideLayout.checkSpan(ctx)

    override fun columns(ctx: ReportContext): List<ReportColumn> =
        CALL_ID_COLS + WideLayout.days(ctx).flatMap { d ->
            listOf(
                col(WideLayout.key(d, "sale_status"), WideLayout.label(d, "Sale_Status"), "string"), col(WideLayout.key(d, "internet_speed"), WideLayout.label(d, "Internet_Speed"), "integer"),
                col(WideLayout.key(d, "data_connection"), WideLayout.label(d, "Data_Connection"), "string"), col(WideLayout.key(d, "zero_sale"), WideLayout.label(d, "Zero_Sale"), "string"),
            )
        }

    override fun spec(ctx: ReportContext): SqlSpec {
        val days = WideLayout.days(ctx)
        val perDay = days.joinToString("") { d ->
            ",\n           a.\"${WideLayout.key(d, "sale_status")}\", a.\"${WideLayout.key(d, "internet_speed")}\", a.\"${WideLayout.key(d, "data_connection")}\", a.\"${WideLayout.key(d, "zero_sale")}\""
        }
        val inner = days.joinToString("") { d ->
            val l = WideLayout.lit(d)
            ",\n               coalesce(max(CASE WHEN z.business_date = $l THEN z.status END), '--') AS \"${WideLayout.key(d, "sale_status")}\"," +
                "\n               max(CASE WHEN z.business_date = $l THEN 0 END) AS \"${WideLayout.key(d, "internet_speed")}\"," +
                "\n               coalesce(max(CASE WHEN z.business_date = $l THEN z.dc END), '--') AS \"${WideLayout.key(d, "data_connection")}\"," +
                "\n               coalesce(max(CASE WHEN z.business_date = $l THEN z.zs END), '--') AS \"${WideLayout.key(d, "zero_sale")}\""
        }
        return SqlSpec(
            """
            WITH z AS (
              SELECT c.outlet_id, c.route_id, c.user_id, c.business_date, ${statusExpr(ctx, "c")} AS status,
                     CASE WHEN c.net_type IS NULL THEN 'n/a' WHEN c.net_type = 'cellular' THEN 'Yes' ELSE 'No' END AS dc, CASE WHEN c.zero_call THEN 'Yes' ELSE 'No' END AS zs
                FROM dw.v_sr_call c
               WHERE c.is_final_offline_of_day AND ${callScope(ctx, "c")}
            ), a AS (
              SELECT z.outlet_id, (array_agg(z.route_id ORDER BY z.business_date DESC))[1] AS route_id, (array_agg(z.user_id ORDER BY z.business_date DESC))[1] AS user_id$inner
                FROM z GROUP BY z.outlet_id
            )
            ${callOuter(perDay)}
            """.trimIndent(),
        )
    }
}
