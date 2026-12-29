package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import com.aktcl.aron.contract.Role

/** Report handlers, batch B (N-051) and the AMO app's sales summary (F-API-017b). Programme reports (Target, Astha, gifts, leagues) stay out: docs/27. */

private const val USER_OF_DAY = "coalesce(rd.acting_user_id, rd.assigned_user_id)"

/**
 * `data-entry-log`: per SR and day, when the bundle was frozen (first download), the login, first and last upload and the number of uploads. One row per user-day
 * (a user covering two routes has one row listing both): uploads belong to the user, so they are never counted twice.
 */
object DataEntryLogReport : ReportHandler {
    override val definition = definition(
        "data-entry-log", "Data Entry Log by User", "ops", "user x day",
        listOf(
            col("business_date", "Date", "date"), col("username", "SR", "string"), col("route_codes", "Routes", "string"), col("bundle_downloaded_at", "Bundle downloaded", "timestamp"),
            col("logged_in_at", "Logged in", "timestamp"), col("in_field_at", "First upload", "timestamp"), col("last_batch_at", "Last upload", "timestamp"), col("synced_at", "Synced", "timestamp"),
            col("uploads", "Uploads", "integer"), col("records", "Records", "integer"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH days AS (
          SELECT rd.business_date, u.id AS uid, u.username, string_agg(g.route_code, ', ' ORDER BY g.route_code) AS route_codes, min(rd.target_frozen_at) AS bundle_downloaded_at,
                 min(rd.logged_in_at) AS logged_in_at, min(rd.in_field_at) AS in_field_at, max(rd.last_batch_at) AS last_batch_at, max(rd.synced_at) AS synced_at
            FROM app.route_day rd ${AsWasSql.geo("g", "rd.route_id", "rd.business_date", "JOIN", lo = ":from", hi = ":to")} JOIN app.app_user u ON u.id = $USER_OF_DAY
           WHERE ${ctx.dateClause("rd.business_date")} AND rd.planned AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("rd.route_id")}
           GROUP BY rd.business_date, u.id, u.username)
        SELECT d.business_date, d.username, d.route_codes, d.bundle_downloaded_at, d.logged_in_at, d.in_field_at, d.last_batch_at, d.synced_at,
               (SELECT count(*) FROM app.sync_batch sb WHERE sb.user_id = d.uid AND (sb.received_at AT TIME ZONE 'Asia/Dhaka')::date = d.business_date)::int AS uploads,
               (SELECT coalesce(sum(sb.record_count), 0) FROM app.sync_batch sb WHERE sb.user_id = d.uid AND (sb.received_at AT TIME ZONE 'Asia/Dhaka')::date = d.business_date)::int AS records
          FROM days d
        """,
        totalColumns = listOf("uploads", "records"),
    )
}

/** `final-submit-log`: every Final Submit with its cycle and the rows that arrived after it. */
object FinalSubmitLogReport : ReportHandler {
    override val definition = definition(
        "final-submit-log", "Final Submit Log by Route", "day_control", "route-day",
        listOf(
            col("business_date", "Date", "date"), col("zone_name", "Zone", "string"), col("route_code", "Route", "string"), col("username", "SR", "string"),
            col("sales_submitted_at", "Sales submitted", "timestamp"), col("final_submitted_at", "Final submitted", "timestamp"), col("submit_cycle", "Cycle", "integer"),
            col("late_rows_after_final", "Late rows", "integer"), col("submit_voided", "Voided", "bool"), col("submit_count_mismatch", "Count mismatch", "bool"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT rd.business_date, g.zone_name, g.route_code, u.username, rd.sales_submitted_at, rd.final_submitted_at, rd.submit_cycle, rd.late_rows_after_final, rd.submit_voided, rd.submit_count_mismatch
          FROM app.route_day rd ${AsWasSql.geo("g", "rd.route_id", "rd.business_date", "JOIN", lo = ":from", hi = ":to")} LEFT JOIN app.app_user u ON u.id = $USER_OF_DAY
         WHERE ${ctx.dateClause("rd.business_date")} AND rd.final_submitted_at IS NOT NULL AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("rd.route_id")}
        """,
        totalColumns = listOf("late_rows_after_final"),
    )
}

/**
 * `final-submit-status`: zone-days final-submitted or not, with the number of target routes in each state. `zone_final` is the one Final Submit formula
 * (R-W-03, D-TSO-MAN-53): [zoneSubmittedSql], the live `app.final_submit` projection, never the route-day states.
 */
object FinalSubmitStatusReport : ReportHandler {
    override val definition = definition(
        "final-submit-status", "Final Submit Status", "day_control", "zone-day",
        listOf(
            col("business_date", "Date", "date"), col("zone_name", "Zone", "string"), col("target_routes", "Target routes", "integer"), col("not_started", "Not logged in", "integer"),
            col("in_progress", "In progress", "integer"), col("sales_submitted", "Sales submitted", "integer"), col("final_submitted", "Final submitted", "integer"), col("zone_final", "Zone final", "bool"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT a.business_date, g.zone_name, count(*)::int AS target_routes, count(*) FILTER (WHERE a.day_state NOT IN ('sales_submitted', 'final_submitted') AND NOT (a.day_state IN ('logged_in', 'in_field', 'synced', 'submit_pending_rows') AND ${ctx.successfulLogin}))::int AS not_started,
               count(*) FILTER (WHERE a.day_state IN ('logged_in', 'in_field', 'synced', 'submit_pending_rows') AND ${ctx.successfulLogin})::int AS in_progress,
               count(*) FILTER (WHERE a.day_state = 'sales_submitted')::int AS sales_submitted, count(*) FILTER (WHERE a.day_state = 'final_submitted')::int AS final_submitted,
               ${zoneSubmittedSql("g.zone_id", "a.business_date")} AS zone_final
          FROM dw.agg_daily_route a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")}
         WHERE ${ctx.dateClause("a.business_date")} AND a.planned AND NOT a.exception_approved AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")}
         GROUP BY a.business_date, g.zone_id, g.zone_name
        """,
        totalColumns = listOf("target_routes", "not_started", "in_progress", "sales_submitted", "final_submitted"),
    )
}

/**
 * `gigo`: attendance check-in and check-out per SR and day, with the fix state of each and the hours between them. A check-out the Dhaka clock dates to the next
 * day (a late shift) is paired with the open check-in of the previous day; a check-out without a route stays on its user-day. The address is the SR's location: personal data.
 */
object GigoReport : ReportHandler {
    override val definition = definition(
        "gigo", "GIGO (Attendance)", "field_force", "user x day",
        listOf(
            col("business_date", "Date", "date"), col("username", "SR", "string"), col("route_code", "Route", "string"), col("check_in_at", "Check in", "timestamp"),
            col("check_out_at", "Check out", "timestamp"), col("hours", "Hours", "decimal", unit = "h"), col("check_in_fix", "Check-in fix", "string"), col("check_out_fix", "Check-out fix", "string"),
            col("any_mock", "Mock fix", "bool"), col("address", "Address", "string", pii = true), col("check_out_note", "Check-out note", "string"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH ev AS (
          SELECT e.*, CASE WHEN e.kind = 'check_out'
                            AND NOT EXISTS (SELECT 1 FROM app.attendance_event i WHERE i.user_id = e.user_id AND i.business_date = e.business_date AND i.kind = 'check_in' AND i.voided_at IS NULL)
                            AND EXISTS (SELECT 1 FROM app.attendance_event i WHERE i.user_id = e.user_id AND i.business_date = e.business_date - 1 AND i.kind = 'check_in' AND i.voided_at IS NULL)
                           THEN e.business_date - 1 ELSE e.business_date END AS day
            FROM app.attendance_event e WHERE e.voided_at IS NULL AND e.business_date BETWEEN CAST(:from AS date) - 1 AND CAST(:to AS date) + 1)
        SELECT ev.day AS business_date, u.username, (array_agg(g.route_code ORDER BY ev.captured_at) FILTER (WHERE g.route_code IS NOT NULL))[1] AS route_code,
               min(ev.captured_at) FILTER (WHERE ev.kind = 'check_in') AS check_in_at, max(ev.captured_at) FILTER (WHERE ev.kind = 'check_out' AND ev.closed_by = 'rep') AS check_out_at,
               round(extract(epoch FROM max(ev.captured_at) FILTER (WHERE ev.kind = 'check_out' AND ev.closed_by = 'rep') - min(ev.captured_at) FILTER (WHERE ev.kind = 'check_in'))::numeric / 3600, 2) AS hours,
               (array_agg(ev.fix_status ORDER BY ev.captured_at) FILTER (WHERE ev.kind = 'check_in'))[1] AS check_in_fix,
               (array_agg(ev.fix_status ORDER BY ev.captured_at DESC) FILTER (WHERE ev.kind = 'check_out' AND ev.closed_by = 'rep'))[1] AS check_out_fix,
               coalesce(bool_or(coalesce(ev.fix_is_mock, false)) FILTER (WHERE ev.closed_by = 'rep'), false) AS any_mock, (array_agg(ev.address_display ORDER BY ev.captured_at) FILTER (WHERE ev.kind = 'check_in'))[1] AS address,
               CASE WHEN bool_or(ev.kind = 'check_out' AND ev.closed_by = 'phone') AND NOT bool_or(ev.kind = 'check_out' AND ev.closed_by = 'rep')
                    THEN 'no check-out (closed by the phone)' END AS check_out_note
          FROM ev JOIN app.app_user u ON u.id = ev.user_id LEFT JOIN dw.dim_geo g ON g.route_id = ev.route_id
         WHERE ev.day BETWEEN :from AND :to
         GROUP BY ev.day, u.id, u.username
        HAVING bool_or(coalesce(${ctx.zoneClause("g.zone_id")}, false) AND ${ctx.routeClause("coalesce(ev.route_id, -1)")})
        """,
    )
}

/** `dss`: the daily sales summary per zone (and period). */
object DssReport : ReportHandler {
    override val definition = definition(
        "dss", "DSS (Daily Sales Summary)", "sales", "zone x period",
        listOf(
            col("zone_name", "Zone", "string"), col("period", "Period", "string"), col("target_routes", "Target routes", "integer"), col("logged_in_routes", "Logged in", "integer"),
            col("sales_submitted_routes", "Sales submitted", "integer"), col("visits", "Visits", "integer"), col("successful_calls", "Successful calls", "integer"),
            col("memos", "Memos", "integer"), col("gross_mtk", "Gross", "mtk", unit = "mtk"), col("net_mtk", "Net", "mtk", unit = "mtk"), col("dues_collected_mtk", "Dues collected", "mtk", unit = "mtk"),
        ),
        listOf("period", "date_grouping", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT g.zone_name, ${periodExpr(ctx, "a.business_date")} AS period, sum(a.target_routes)::int AS target_routes, sum(a.logged_in_routes)::int AS logged_in_routes,
               sum(a.sales_submitted_routes)::int AS sales_submitted_routes, sum(a.visits)::int AS visits, sum(a.successful_calls)::int AS successful_calls, sum(a.active_memo_count)::int AS memos,
               sum(a.gross_mtk)::bigint AS gross_mtk, sum(a.net_mtk)::bigint AS net_mtk, sum(a.dues_collected_mtk)::bigint AS dues_collected_mtk
          FROM dw.agg_daily_zone a JOIN (SELECT id AS zone_id, name AS zone_name FROM app.zone) g ON g.zone_id = a.zone_id
         WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.zoneClause("a.zone_id")}
         GROUP BY a.zone_id, g.zone_name, 2
        """,
        totalColumns = listOf("target_routes", "logged_in_routes", "sales_submitted_routes", "visits", "successful_calls", "memos", "gross_mtk", "net_mtk", "dues_collected_mtk"),
    )
}

/** `ds-rrs`: stock lifted, retail sold, free and returned by SKU and zone, with the closing stock of the SRs (distributor stock needs the indent portal, Phase 2). */
object DsRrsReport : ReportHandler {
    override val definition = definition(
        "ds-rrs", "DS-RRS", "sales", "zone x SKU",
        listOf(
            col("zone_name", "Zone", "string"), col("sku_code", "SKU", "string"), col("sku_name", "SKU name", "string"), col("base_unit", "Unit", "string"), col("issued_qty_base", "Stock lifted", "integer"),
            col("sold_qty_base", "Retail sold", "integer"), col("free_qty_base", "Free", "integer"), col("returned_qty_base", "Returned", "integer"), col("closing_qty_base", "Closing stock", "integer"),
        ),
        listOf("period", "geo", "category", "product_type", "products"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val (prod, binds) = productClause(ctx, "p")
        return SqlSpec(
            """
            SELECT g.zone_name, p.sku_code, p.short_name AS sku_name, p.base_unit, sum(a.issued_qty_base)::bigint AS issued_qty_base, sum(a.sold_qty_base)::bigint AS sold_qty_base,
                   sum(a.free_qty_base)::bigint AS free_qty_base, sum(a.returned_qty_base)::bigint AS returned_qty_base,
                   sum(a.issued_qty_base - a.sold_qty_base - a.free_qty_base - a.returned_qty_base)::bigint AS closing_qty_base
              FROM dw.agg_daily_route_sku a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")} ${AsWasSql.product("p", "a.sku_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")}
             WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("a.route_id")} AND $prod
             GROUP BY 1, 2, 3, 4
            """,
            binds,   // no totals row: every column is a quantity, and quantities of different categories (stick, piece, dozen) are never added
        )
    }
}

/**
 * `tso-top-sheet`. Without a `location`: the TSO's sheet, one row per route-day of the zone (unchanged). With a `location` (wing, division, territory, zone or route):
 * the current portal's Top Sheet (D-PORTAL-PARITY-10): one row per node with its number of routes, then per block (Total, or a brand) Sales A to D and Memo A to D.
 *
 * - Grade of a route: A from 100 %, B from 90 %, C from 80 %, D below 80 % or without a target ([pctBand], as the Daily Tracking Dashboard).
 * - Sales achievement = sold quantity / the monthly target at the pace of the period's working days. Memo achievement = memos / the target of the whole month.
 * - At route level the grade's column carries the route's own achievement and the other three are 0; above it each column is the share of the node's routes with that grade.
 * - `products` are brands: with `product_type` brand only their blocks, without a product type the Total block first. No products: the Total block alone.
 */
object TsoTopSheetReport : ReportHandler {
    override val definition = definition(
        "tso-top-sheet", "TSO Top Sheet", "day_control", "route-day",
        listOf(
            col("business_date", "Date", "date"), col("zone_name", "Zone", "string"), col("route_code", "Route", "string"), col("username", "SR", "string"), col("state", "State", "string"),
            col("target_outlets", "Target outlets", "integer"), col("visited_outlets", "Visited", "integer"), col("successful_calls", "Successful calls", "integer"), col("strike_rate_pct", "Strike rate %", "pct", unit = "%"),
            col("memos", "Memos", "integer"), col("net_mtk", "Net", "mtk", unit = "mtk"), col("geo_valid_pct", "Geo valid %", "pct", unit = "%"),
        ),
        listOf("period", "geo", "location", "products"),
    )

    override val dynamicColumns: Boolean get() = true
    override fun check(ctx: ReportContext) { if (ctx.query.location != null) geoLevel(ctx) }

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext {
        if (ctx.query.location == null) return ctx
        ctx.query.product_type?.let { if (it != "brand") invalidQuery("product_type", "invalid_value") }
        val ids = ctx.query.products.distinct()
        if (ids.size > MAX_BLOCKS) invalidQuery("products", "too_many")
        val brands = if (ids.isEmpty()) emptyList() else h.createQuery(
            "SELECT b.id, b.name FROM app.product_node b JOIN app.product_node s ON s.id = b.parent_id JOIN app.product_node c ON c.id = s.parent_id WHERE b.level = 'brand' AND b.id = ANY(:ids) ORDER BY c.sort, s.sort, b.sort, b.id",
        ).bindArray("ids", Long::class.javaObjectType, ids).map { rs, _ -> WideProduct(rs.getLong(1), rs.getString(2)) }.list()
        if (brands.size != ids.size) invalidQuery("products", "unknown_product")
        val total = if (ids.isEmpty() || ctx.query.product_type == null) listOf(WideProduct(0, "Total")) else emptyList()
        return ctx.withWide(WideSet("brand", total + brands, emptyList())).withPace((ctx.readPace ?: error("no calendar"))(h))
    }

    private const val MAX_BLOCKS = 30
    private val PLACES = listOf("wing" to "Wing", "division" to "Division", "territory" to "Territory", "zone" to "Zone", "route" to "Route")
    private val MEASURES = listOf("sales" to "Sales", "memo" to "Memo")
    private val GRADES = listOf("a", "b", "c", "d")

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        return PLACES.take(GEO_LEVELS.indexOf(geoLevel(ctx)) + 1).map { (k, label) -> col(k, label, "string") } + col("total_routes", "Total Routes", "integer") +
            ws.products.flatMap { p -> MEASURES.flatMap { (m, label) -> GRADES.map { g -> col(pKey(p, "${m}_$g"), "${p.name} $label ${g.uppercase()}", "decimal", unit = "ratio") } } }
    }

    private fun graded(ctx: ReportContext, ws: WideSet): SqlSpec {
        val pace = ctx.pace ?: error("prepare was not run")
        val level = geoLevel(ctx); val depth = GEO_LEVELS.indexOf(level) + 1; val route = level == "route"
        // The share of each month's target that the period's working days stand for. Dates and counts of our own calendar, no user text.
        val months = pace.months.joinToString(", ") { "(DATE '${it.first}', ${it.inRange}::numeric, ${it.inMonth}::numeric)" }
        val blocks = ws.products.flatMap { p ->
            MEASURES.flatMap { (m, _) ->
                val r = "x.${m}_r"
                val inBlock = "x.k = ${p.id}"
                val band = listOf("$r >= 1", "$r >= 0.9 AND $r < 1", "$r >= 0.8 AND $r < 0.9", "$r < 0.8")
                GRADES.mapIndexed { i, g ->
                    val value = when {
                        route -> "coalesce(max($r) FILTER (WHERE $inBlock AND ${band[i]}), 0)"
                        // D is every other route of the node: below 80 %, without a target, or without any figure.
                        i == 3 -> "(count(DISTINCT rt.route_id) - count(*) FILTER (WHERE $inBlock AND $r >= 0.8))::numeric / count(DISTINCT rt.route_id)"
                        else -> "count(*) FILTER (WHERE $inBlock AND ${band[i]})::numeric / count(DISTINCT rt.route_id)"
                    }
                    "round($value, 2) AS ${pKey(p, "${m}_$g")}"
                }
            }
        }
        val places = PLACES.take(depth)
        val sql = """
            WITH pace(month, days, of_days) AS (VALUES $months),
            rt AS (SELECT g.* FROM dw.dim_geo g WHERE $VENDOR_CPR_ROUTE AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("g.route_id")}),
            f AS (
              SELECT b.route_id, b.brand_id, sum(b.sold_qty_base)::numeric AS sa, sum(b.memo_count)::numeric AS ma, 0::numeric AS st, 0::numeric AS mt
                FROM dw.agg_daily_route_brand b JOIN rt ON rt.route_id = b.route_id WHERE ${ctx.dateClause("b.business_date")} GROUP BY 1, 2
              UNION ALL
              SELECT t.route_id, v.parent_id, 0, 0, sum(t.qty_base * p.days / nullif(p.of_days, 0)), 0
                FROM app.route_monthly_target t JOIN pace p ON p.month = t.month JOIN rt ON rt.route_id = t.route_id
                JOIN app.sku s ON s.id = t.sku_id JOIN app.product_node v ON v.id = s.variant_id GROUP BY 1, 2
              UNION ALL
              SELECT k.route_id, k.brand_id, 0, 0, 0, sum(k.memo_target)
                FROM app.route_brand_kpi_target k JOIN pace p ON p.month = k.month JOIN rt ON rt.route_id = k.route_id GROUP BY 1, 2),
            x AS (
              SELECT route_id, k, round(greatest(sum(sa), 0) / nullif(sum(st), 0), 4) AS sales_r, round(greatest(sum(ma), 0) / nullif(sum(mt), 0), 4) AS memo_r
                FROM (SELECT route_id, 0::bigint AS k, sa, ma, st, mt FROM f UNION ALL SELECT route_id, brand_id, sa, ma, st, mt FROM f) u
               WHERE k = ANY(:blocks) GROUP BY route_id, k)
            SELECT ${places.joinToString(", ") { (k, _) -> "min(rt.${k}_name) AS $k" }}, count(DISTINCT rt.route_id)::bigint AS total_routes, ${blocks.joinToString(", ")}
              FROM rt LEFT JOIN x ON x.route_id = rt.route_id GROUP BY ${places.joinToString(", ") { (k, _) -> "rt.${k}_id" }}
        """.trimIndent()
        return SqlSpec(sql, mapOf("blocks" to ws.products.map { it.id }.toTypedArray()))
    }

    override fun spec(ctx: ReportContext) = ctx.wide?.let { graded(ctx, it) } ?: SqlSpec(
        """
        SELECT a.business_date, g.zone_name, g.route_code, u.username, a.day_state AS state, CASE WHEN $VENDOR_CPR_ROUTE THEN a.target_outlets ELSE 0 END AS target_outlets, a.visited_outlets,
               CASE WHEN $VENDOR_CPR_ROUTE THEN a.successful_calls ELSE 0 END AS successful_calls,
               CASE WHEN $VENDOR_CPR_ROUTE THEN round(100.0 * a.successful_calls / nullif(a.target_outlets, 0), 2) END AS strike_rate_pct, a.active_memo_count AS memos, a.net_mtk,
               round(100.0 * a.completed_geo_valid_calls / nullif(a.completed_calls, 0), 2) AS geo_valid_pct
          FROM dw.agg_daily_route a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")}
          LEFT JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date LEFT JOIN app.app_user u ON u.id = $USER_OF_DAY
         WHERE ${ctx.dateClause("a.business_date")} AND (a.planned OR a.exception_approved) AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")}
        """,
        totalColumns = listOf("target_outlets", "visited_outlets", "successful_calls", "memos", "net_mtk"),
    )
}

/** `daily-tracking`: the Daily Tracking buckets as a report (same rule as the dashboard: call productivity = successful calls / target outlets). */
object DailyTrackingReport : ReportHandler {
    override val definition = definition(
        "daily-tracking", "Daily Tracking", "day_control", "route-day",
        listOf(
            col("business_date", "Date", "date"), col("zone_name", "Zone", "string"), col("route_code", "Route", "string"), col("username", "SR", "string"), col("state", "State", "string"),
            col("target_outlets", "Target outlets", "integer"), col("successful_calls", "Successful calls", "integer"), col("achievement_pct", "Achievement %", "pct", unit = "%"), col("bucket", "Bucket", "string"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH r AS (
          SELECT a.business_date, g.zone_name, g.route_code, u.username, a.day_state AS state, a.target_outlets, a.successful_calls, a.exception_approved, ${ctx.successfulLogin} AS login_ok,
                 round(100.0 * a.successful_calls / nullif(a.target_outlets, 0), 2) AS achievement_pct
            FROM dw.agg_daily_route a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")}
            LEFT JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date LEFT JOIN app.app_user u ON u.id = $USER_OF_DAY
           WHERE ${ctx.dateClause("a.business_date")} AND (a.planned OR a.exception_approved) AND $VENDOR_CPR_ROUTE AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")})
        SELECT business_date, zone_name, route_code, username, state, target_outlets, successful_calls, achievement_pct,
               CASE WHEN exception_approved THEN 'exception' WHEN state = 'not_started' OR NOT login_ok THEN 'not_logged_in' WHEN achievement_pct IS NULL THEN 'below_80'
                    WHEN achievement_pct >= 100 THEN 'ge_100' WHEN achievement_pct >= 90 THEN 'from_90' WHEN achievement_pct >= 80 THEN 'from_80' ELSE 'below_80' END AS bucket
          FROM r
        """,
    )
}

/**
 * `leaderboard`: ranking by net sales (the target-based achievement of the paper report belongs to the deferred target programme, docs/27).
 * `location` = user (default, an SR), route or zone chooses what is ranked.
 */
object LeaderboardReport : ReportHandler {
    override val definition = definition(
        "leaderboard", "Leaderboard", "field_force", "SR, route or zone",
        listOf(
            col("rank", "Rank", "integer"), col("name", "Name", "string"), col("net_mtk", "Net", "mtk", unit = "mtk"), col("memos", "Memos", "integer"),
            col("successful_calls", "Successful calls", "integer"), col("strike_rate_pct", "Strike rate %", "pct", unit = "%"),
        ),
        listOf("period", "geo", "location"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        // Entities are grouped by their id, never by their label (zone names are not unique).
        val (id, label, join) = when (ctx.query.location) {
            null, "user" -> Triple("u.id", "u.username", "JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date JOIN app.app_user u ON u.id = $USER_OF_DAY")
            "route" -> Triple("g.route_id", "g.route_code", "")
            "zone" -> Triple("g.zone_id", "g.zone_name", "")
            else -> throw com.aktcl.aron.backend.platform.ApiProblem(com.aktcl.aron.contract.ProblemCode.ERR_REPORT_INVALID_QUERY, "the leaderboard ranks user, route or zone", errors = listOf(com.aktcl.aron.backend.platform.FieldError("body.location", "not_supported")))
        }
        return SqlSpec(
            """
            SELECT rank() OVER (ORDER BY sum(a.net_mtk) DESC)::int AS rank, $label AS name, sum(a.net_mtk)::bigint AS net_mtk, sum(a.active_memo_count)::int AS memos,
                   coalesce(sum(a.successful_calls) FILTER (WHERE $VENDOR_CPR_ROUTE), 0)::int AS successful_calls,
                   round(100.0 * sum(a.successful_calls) FILTER (WHERE a.planned AND NOT a.exception_approved AND $VENDOR_CPR_ROUTE) / nullif(sum(a.target_outlets) FILTER (WHERE a.planned AND NOT a.exception_approved AND $VENDOR_CPR_ROUTE), 0), 2) AS strike_rate_pct
              FROM dw.agg_daily_route a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")} $join
             WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")}
             GROUP BY $id, $label
            """,
        )
    }
}

/**
 * `amo-call` (WEB-S-37; vendor: Wing..Zone, field force AMO, AMO picker, Report Type Summary, date, Report By = By Date or By Month).
 * `report_type` detail (the default, unchanged: one row per control or joint call with the assessment score) or summary (D-AMO-CALLREPORT-01): one row per AMO and day
 * (`report_by` date) or per AMO and month (`report_by` month) with the control, joint and sales calls and the distinct outlets covered. A sales call is a control or joint
 * call at which a live sale memo was captured on that very visit (ours: the vendor columns are not known); total_calls = control + joint. Voided calls are never counted.
 * `user_id` narrows to one AMO and is checked against the caller's reach by the engine; the rows are zone-clamped on top. No personal data columns.
 */
object AmoCallReport : ReportHandler {
    private val DETAIL = listOf(
        col("business_date", "Date", "date"), col("amo", "AMO", "string"), col("route_code", "Route", "string"), col("outlet_code", "Outlet code", "string"), col("outlet_name", "Outlet", "string"),
        col("visit_kind", "Call kind", "string"), col("opened_at", "Time", "timestamp"), col("assessed_sr", "Assessed SR", "string"), col("total_score", "Score", "integer"), col("max_score", "Maximum", "integer"),
        col("score_pct", "Score %", "pct", unit = "%"),
    )

    override val definition = definition("amo-call", "AMO Call Report", "field_force", "AMO call (detail) or AMO x day or month (summary)", DETAIL, listOf("period", "geo", "field_force_type", "user_id", "report_type", "report_by"))

    override val dynamicColumns get() = true

    override fun columns(ctx: ReportContext): List<ReportColumn> =
        if (ctx.query.report_type != "summary") DETAIL
        else listOf(
            col("user_id", "AMO id", "integer"), col("amo", "AMO", "string"), col("period", if (ctx.query.report_by == "month") "Month" else "Date", if (ctx.query.report_by == "month") "string" else "date"),
            col("control_calls", "Control calls", "integer"), col("joint_calls", "Joint calls", "integer"), col("sales_calls", "Calls with a sale", "integer"),
            col("total_calls", "Total calls", "integer"), col("outlets_covered", "Outlets covered", "integer"),
        )

    override fun spec(ctx: ReportContext): SqlSpec {
        val user = if (ctx.query.user_id == null) "" else "AND v.user_id = :amoid"
        val binds = mapOf("fft" to ctx.query.field_force_type, "amoid" to ctx.query.user_id)
        if (ctx.query.report_type == "summary") {
            val period = if (ctx.query.report_by == "month") "to_char(v.business_date, 'YYYY-MM')" else "v.business_date"
            return SqlSpec(
                """
                SELECT v.user_id, am.username AS amo, $period AS period,
                       count(*) FILTER (WHERE v.visit_kind = 'amo_control_call')::int AS control_calls, count(*) FILTER (WHERE v.visit_kind = 'amo_joint_call')::int AS joint_calls,
                       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM app.memo m WHERE m.visit_client_uuid = v.visit_client_uuid AND m.business_date = v.business_date
                                                        AND m.status = 'active' AND m.voided_at IS NULL AND m.memo_kind = 'sale'))::int AS sales_calls,
                       count(*)::int AS total_calls, count(DISTINCT v.outlet_id)::int AS outlets_covered
                  FROM dw.fact_visit v JOIN app.app_user am ON am.id = v.user_id
                 WHERE ${ctx.dateClause("v.business_date")} AND v.visit_kind IN ('amo_control_call', 'amo_joint_call') AND NOT v.voided AND ${ctx.zoneClause("v.zone_id")} AND ${ctx.routeClause("coalesce(v.route_id, -1)")}
                   AND :fft <> 'sr' $user
                 GROUP BY v.user_id, am.username, $period
                """,
                binds, listOf("control_calls", "joint_calls", "sales_calls", "total_calls"),
            )
        }
        return SqlSpec(
            """
            SELECT v.business_date, am.username AS amo, g.route_code, o.outlet_code, o.outlet_name, v.visit_kind, v.opened_at, sr.username AS assessed_sr, ca.total_score, ca.max_score,
                   round(100.0 * ca.total_score / nullif(ca.max_score, 0), 2) AS score_pct
              FROM dw.fact_visit v JOIN app.app_user am ON am.id = v.user_id JOIN dw.dim_outlet o ON o.outlet_id = v.outlet_id LEFT JOIN dw.dim_geo g ON g.route_id = v.route_id
              LEFT JOIN app.call_assessment ca ON ca.visit_client_uuid = v.visit_client_uuid AND ca.voided_at IS NULL LEFT JOIN app.app_user sr ON sr.id = ca.assessed_user_id
             WHERE ${ctx.dateClause("v.business_date")} AND v.visit_kind IN ('amo_control_call', 'amo_joint_call') AND NOT v.voided AND ${ctx.zoneClause("v.zone_id")} AND ${ctx.routeClause("coalesce(v.route_id, -1)")}
               AND :fft <> 'sr' $user
            """,
            binds,
        )
    }
}

/** `sr-outlets`: the outlets of the routes in scope with the SR on the route, the last visit and the outstanding dues at the end of the period. */
object SrOutletsReport : ReportHandler {
    override val definition = definition(
        "sr-outlets", "SR Outlets", "outlet", "outlet",
        listOf(
            col("route_code", "Route", "string"), col("sr", "SR", "string"), col("outlet_code", "Outlet code", "string"), col("outlet_name", "Outlet", "string"), col("channel", "Channel", "string"),
            col("status", "Status", "string"), col("last_visit_date", "Last visit", "date"), col("outstanding_mtk", "Outstanding dues", "mtk", unit = "mtk"),
        ),
        listOf("period", "geo", "outlet_code", "active_status"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val status = when (ctx.query.active_status) { "active" -> "AND o.status = 'active'"; "inactive" -> "AND o.status <> 'active'"; else -> "" }
        return SqlSpec(
            """
            SELECT g.route_code, (SELECT string_agg(DISTINCT u.username, ', ') FROM app.route_assignment ra JOIN app.app_user u ON u.id = ra.user_id
                                   WHERE ra.route_id = o.route_id AND ra.valid_from <= :to AND (ra.valid_to IS NULL OR ra.valid_to >= :to) AND ra.ended_at IS NULL) AS sr,
                   o.outlet_code, o.outlet_name, o.channel, o.status,
                   (SELECT max(v.business_date) FROM app.visit v WHERE v.outlet_id = o.outlet_id AND v.business_date <= :to AND v.visit_kind = 'sr_call' AND v.voided_at IS NULL) AS last_visit_date,
                   (SELECT coalesce(sum(l.amount_mtk), 0) FROM app.due_ledger l WHERE l.outlet_id = o.outlet_id AND l.business_date <= :to)::bigint AS outstanding_mtk
              FROM dw.dim_outlet o JOIN dw.dim_geo g ON g.route_id = o.route_id
             WHERE ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("o.route_id")} AND (CAST(:ocode AS text) IS NULL OR o.outlet_code = :ocode) $status
            """,
            mapOf("ocode" to ctx.query.outlet_code?.takeIf { it.isNotBlank() }),
            listOf("outstanding_mtk"),
        )
    }
}

/** `discount`: discount lines by kind, offer and SKU. Offer and DRP programmes are deferred (docs/27), so this lists nothing until a programme writes lines. */
object DiscountReport : ReportHandler {
    override val definition = definition(
        "discount", "Discount Report", "sales", "memo discount line",
        listOf(
            col("business_date", "Date", "date"), col("memo_no", "Memo no", "string"), col("route_code", "Route", "string"), col("kind", "Kind", "string"), col("offer_id", "Offer", "integer"),
            col("sku_code", "SKU", "string"), col("qty_base", "Quantity", "integer"), col("value_mtk", "Value", "mtk", unit = "mtk"),
        ),
        listOf("period", "geo", "category", "product_type", "products"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val (prod, binds) = productClause(ctx, "p")
        val filter = if (prod == "true") "" else "AND EXISTS (SELECT 1 FROM dw.dim_product p WHERE p.sku_id = d.sku_id AND $prod)"
        return SqlSpec(
        """
        SELECT d.business_date, m.memo_no, g.route_code, d.kind, d.offer_id, s.code AS sku_code, d.qty_base, d.value_mtk
          FROM app.memo_discount d JOIN dw.fact_memo m ON m.memo_client_uuid = d.memo_client_uuid AND m.business_date = d.business_date JOIN dw.dim_geo g ON g.route_id = m.route_id
          LEFT JOIN app.sku s ON s.id = d.sku_id
         WHERE ${ctx.dateClause("d.business_date")} AND ${ctx.dateClause("m.business_date")} AND d.voided_at IS NULL AND m.status = 'active' AND m.line_count > 0 AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("m.route_id")} $filter
        """,
        binds, listOf("qty_base", "value_mtk"),
        )
    }
}

/**
 * `free-sample` (D-PORTAL-PARITY-07): the current portal's "Sample Entry Report": one row per route that gave a sample in the period (Wing, Division, Territory, Zone,
 * Route Name), one column per SKU in catalogue order with the base units given (memo lines of kind free_sample).
 */
object FreeSampleReport : ReportHandler {
    private val ID = listOf(col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory", "Territory", "string"), col("zone", "Zone", "string"), col("route", "Route Name", "string"))
    override val definition = definition("free-sample", "Sample Entry Report", "sales", "route x SKU", ID, listOf("period", "geo", "category", "product_type", "products"))
    override val dynamicColumns: Boolean get() = true

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = ctx.withWide(resolveWide(h, ctx))

    override fun columns(ctx: ReportContext): List<ReportColumn> = ID + (ctx.wide?.products.orEmpty().map { col("p${it.id}_qty", it.name, "integer") })

    override fun spec(ctx: ReportContext): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val key = levelKey(ws.level, "p")
        val values = ws.products.map { "coalesce(sum(ml.qty_base) FILTER (WHERE $key = ${it.id}), 0)::bigint AS p${it.id}_qty" }
        return SqlSpec(
            """
            SELECT ${(listOf("min(g.wing_name) AS wing", "min(g.division_name) AS division", "min(g.territory_name) AS territory", "min(g.zone_name) AS zone", "min(g.route_name) AS route") + values).joinToString(", ")}
              FROM app.memo_line ml JOIN dw.fact_memo m ON m.memo_client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
              JOIN dw.dim_geo g ON g.route_id = m.route_id ${AsWasSql.product("p", "ml.sku_id", "ml.business_date", "JOIN", lo = ":from", hi = ":to")}
             WHERE ${ctx.dateClause("ml.business_date")} AND ${ctx.dateClause("m.business_date")} AND ml.line_kind = 'free_sample' AND ml.voided_at IS NULL AND m.status = 'active' AND m.line_count > 0
               AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("m.route_id")}
             GROUP BY g.wing_id, g.division_id, g.territory_id, g.zone_id, g.route_id
            """,
            totalColumns = ws.products.map { "p${it.id}_qty" },
        )
    }
}

/**
 * `sales-summary` (F-API-017b): the AMO app's Sales Summary Up To Now: a card per route (CPR, memos, net) with its brand table (memos with the brand, BSR).
 * Contract 1.11.0 (D-AMO-FND-09): `target_qty_base` / `target_value_mtk` are the brand's target on the route and `route_target_qty_base` /
 * `route_target_value_mtk` the route's whole target (repeated on every row of the route like `net_mtk`), from `app.route_monthly_target` of the Dhaka
 * month of the period's last day (D-TARGET-MIN-01); null when no target row exists. The value is the target quantity priced at the outlet price in
 * force on that day, half up per SKU row; a target SKU without a price adds nothing to the value.
 * Contract 1.11.2 (D-AMO-FND-16): `memos_cigarette`, `memos_bidi`, `memos_match`, `memos_lighter` are the route's accepted (active) memos with at least
 * one sale line of the category in the report window, each memo once per category (a memo of two categories counts once in each), repeated on every row
 * of the route like `net_mtk`; same counting rule as CategoryVolume.memos, over from/to, on the route-days the report itself includes (zone and route scope per day); the category is the SKU's current one.
 */
object SalesSummaryReport : ReportHandler {
    override val roles = REPORT_ROLES + Role.AMO
    override val definition = definition(
        "sales-summary", "Sales Summary Up To Now", "sales", "route x brand",
        listOf(
            col("route_code", "Route", "string"), col("route_id", "Route id", "integer"), col("route_name", "Route name", "string"), col("target_outlets", "Target outlets", "integer"), col("successful_calls", "Successful calls", "integer"),
            col("cpr_pct", "CPR %", "pct", unit = "%"), col("memos", "Memos", "integer"), col("net_mtk", "Net", "mtk", unit = "mtk"), col("brand_name", "Brand", "string"),
            col("brand_memos", "Memos with brand", "integer"), col("bsr_pct", "BSR %", "pct", unit = "%"),
            col("target_qty_base", "Brand target (base units)", "integer"), col("target_value_mtk", "Brand target value", "mtk", unit = "mtk"),
            col("route_target_qty_base", "Route target (base units)", "integer"), col("route_target_value_mtk", "Route target value", "mtk", unit = "mtk"),
            col("memos_cigarette", "Memos with cigarette", "integer"), col("memos_bidi", "Memos with bidi", "integer"),
            col("memos_match", "Memos with match", "integer"), col("memos_lighter", "Memos with lighter", "integer"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        -- Target outlets, successful calls, CPR and BSR count the normal SR routes only (vendor rule, row 41); memos and net keep every route.
        WITH rt AS (SELECT a.route_id, sum(a.target_outlets) FILTER (WHERE a.planned AND NOT a.exception_approved AND $VENDOR_CPR_ROUTE) AS t,
                           sum(a.successful_calls) FILTER (WHERE $VENDOR_CPR_ROUTE) AS sc, sum(a.active_memo_count) AS memos, sum(a.net_mtk) AS net, bool_or($VENDOR_CPR_ROUTE) AS cls
                      FROM dw.agg_daily_route a ${AsWasSql.geo("g", "a.route_id", "a.business_date", "JOIN", lo = ":from", hi = ":to")}
                     WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")} GROUP BY a.route_id),
        br AS (SELECT route_id, brand_id, sum(memo_count) AS bm FROM dw.agg_daily_route_brand WHERE ${ctx.dateClause("business_date")}${ctx.reachInCte("route_id", "business_date", byDay = false)} GROUP BY 1, 2),
        tg AS (SELECT t.route_id, p.brand_id, sum(t.qty_base)::bigint AS q,
                      sum((t.qty_base * pr.amount_mtk * 2 + pr.per_base_qty) / (2 * pr.per_base_qty)) FILTER (WHERE pr.amount_mtk IS NOT NULL)::bigint AS v
                 FROM app.route_monthly_target t JOIN rt ON rt.route_id = t.route_id JOIN dw.dim_product p ON p.sku_id = t.sku_id
                 LEFT JOIN LATERAL (SELECT x.amount_mtk, x.per_base_qty FROM app.sku_price x
                                     WHERE x.sku_id = t.sku_id AND x.price_type = 'outlet' AND x.valid_from <= :to AND (x.valid_to IS NULL OR x.valid_to > :to)
                                     ORDER BY x.valid_from DESC LIMIT 1) pr ON true
                WHERE t.month = date_trunc('month', CAST(:to AS timestamp))::date GROUP BY 1, 2),
        tr AS (SELECT route_id, sum(q)::bigint AS q, sum(v)::bigint AS v FROM tg GROUP BY 1),
        cm AS (SELECT l.route_id,
                      count(DISTINCT l.memo_client_uuid) FILTER (WHERE cp.category_code = 'cigarette')::int AS m_cig, count(DISTINCT l.memo_client_uuid) FILTER (WHERE cp.category_code = 'bidi')::int AS m_bidi,
                      count(DISTINCT l.memo_client_uuid) FILTER (WHERE cp.category_code = 'match')::int AS m_match, count(DISTINCT l.memo_client_uuid) FILTER (WHERE cp.category_code = 'lighter')::int AS m_lighter
                 FROM dw.fact_memo_line l JOIN dw.dim_product cp ON cp.sku_id = l.sku_id
                WHERE ${ctx.dateClause("l.business_date")} AND l.line_kind = 'sale' AND NOT l.voided AND l.memo_status = 'active' AND (l.route_id, l.business_date) IN (SELECT d.route_id, d.business_date FROM dw.agg_daily_route d WHERE ${ctx.dateClause("d.business_date")} AND ${ctx.zoneClause("d.zone_id")} AND ${ctx.routeClause("d.route_id")}) GROUP BY 1),
        bb AS (SELECT route_id, brand_id FROM br UNION SELECT route_id, brand_id FROM tg)
        SELECT g.route_code, rt.route_id, g.route_name, coalesce(rt.t, 0)::int AS target_outlets, rt.sc::int AS successful_calls, round(100.0 * rt.sc / nullif(rt.t, 0), 2) AS cpr_pct,
               rt.memos::int AS memos, rt.net::bigint AS net_mtk, p.brand_name, br.bm::int AS brand_memos, CASE WHEN rt.cls THEN round(100.0 * br.bm / nullif(rt.t, 0), 2) END AS bsr_pct,
               tg.q AS target_qty_base, tg.v AS target_value_mtk, tr.q AS route_target_qty_base, tr.v AS route_target_value_mtk,
               coalesce(cm.m_cig, 0) AS memos_cigarette, coalesce(cm.m_bidi, 0) AS memos_bidi, coalesce(cm.m_match, 0) AS memos_match, coalesce(cm.m_lighter, 0) AS memos_lighter
          FROM rt JOIN dw.dim_geo g ON g.route_id = rt.route_id LEFT JOIN cm ON cm.route_id = rt.route_id LEFT JOIN bb ON bb.route_id = rt.route_id
          LEFT JOIN br ON br.route_id = bb.route_id AND br.brand_id = bb.brand_id
          LEFT JOIN tg ON tg.route_id = bb.route_id AND tg.brand_id = bb.brand_id LEFT JOIN tr ON tr.route_id = rt.route_id
          LEFT JOIN LATERAL (SELECT coalesce((SELECT name FROM app.product_node WHERE id = bb.brand_id), 'n' || bb.brand_id) AS brand_name) p ON true
        """,
    )
}

/**
 * `tso-visit-log` (tso-manual B3, XA-03, D-TSO-MAN-35, R-F-12; docs/24 s12.3): one row per planned outlet of the TSOs'
 * visit plans (Set Plan) whose plan date is in the period, in reach by the plan's route (the route chosen in Set Plan,
 * else the outlets' smallest route; the outlet's zone without either):
 * - status `completed` with the capture time of the first Visit Query (a `retailer_questionnaire` assessment of that
 *   planned outlet), else `pending`;
 * - both answers by criterion key (`sr_visits_regularly`, `sr_prints_memo` of the V0139 rubric; the text, else yes or no,
 *   else the score), the delegate flag, and the task the TSO assigned for that outlet on the Visit Query's day when the
 *   delegate flag is set (its title, the task type's label as Assign Task sends it, and its status).
 * Column keys and labels are the web catalogue's (W1).
 */
object TsoVisitLogReport : ReportHandler {
    override val definition = definition(
        "tso-visit-log", "TSO Visit Log", "field_force", "planned outlet",
        listOf(
            col("plan_date", "Plan date", "date", bn = "পরিকল্পনার তারিখ"), col("tso", "TSO", "string", bn = "টিএসও"), col("zone", "Zone", "string", bn = "জোন"),
            col("route", "Route", "string", bn = "রুট"), col("outlet_code", "Outlet code", "string", bn = "আউটলেট কোড"), col("outlet_name", "Outlet", "string", bn = "আউটলেট"),
            col("status", "Status", "string", bn = "অবস্থা"), col("completed_at", "Completed at", "timestamp", bn = "সম্পন্নের সময়"),
            col("sr_visits_regularly", "Does the SR visit your shop regularly?", "string", bn = "SR আপনার দোকান নিয়মিত ভিজিট করে?"),
            col("sr_prints_memo", "Does the SR give you a printed memo regularly?", "string", bn = "SR নিয়মিত মেমো প্রিন্ট করে দেয়?"),
            col("delegate_task", "Task delegated", "bool", bn = "কাজ দেওয়া হয়েছে"), col("task", "Task", "string", bn = "কাজ"), col("task_status", "Task status", "string", bn = "কাজের অবস্থা"),
        ),
        listOf("period", "geo"),
        bn = "টিএসও ভিজিট লগ",
    )

    /** The answer of the Visit Query [q] to the rubric criterion [key]. */
    private fun answer(key: String) = """
        (SELECT coalesce(ans.answer_text, CASE ans.answer_bool WHEN true THEN 'yes' WHEN false THEN 'no' END, ans.score::text)
           FROM app.call_assessment_answer ans
           JOIN app.rubric_version rv ON rv.rubric_id = q.rubric_id AND rv.version = q.rubric_version
           CROSS JOIN LATERAL jsonb_array_elements(rv.criteria) c
          WHERE ans.assessment_client_uuid = q.client_uuid AND ans.voided_at IS NULL
            AND (c ->> 'criterion_id')::bigint = ans.criterion_id AND c ->> 'key' = '$key'
          ORDER BY ans.captured_at DESC, ans.id DESC LIMIT 1)"""

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT p.plan_date, u.username AS tso, z.name AS zone, r.name AS route, o.code AS outlet_code, o.name AS outlet_name,
               CASE WHEN q.client_uuid IS NULL THEN 'pending' ELSE 'completed' END AS status, q.captured_at AS completed_at,
               ${answer("sr_visits_regularly")} AS sr_visits_regularly, ${answer("sr_prints_memo")} AS sr_prints_memo,
               q.delegate_task, tk.title AS task, tk.status AS task_status
          FROM app.visit_plan_outlet po
          JOIN app.visit_plan p ON p.client_uuid = po.plan_client_uuid
          JOIN app.app_user u ON u.id = p.user_id
          JOIN app.outlet o ON o.id = po.outlet_id
          CROSS JOIN LATERAL (SELECT coalesce(p.route_id, (SELECT min(o2.route_id) FROM app.visit_plan_outlet x JOIN app.outlet o2 ON o2.id = x.outlet_id
                                                          WHERE x.plan_client_uuid = p.client_uuid AND x.voided_at IS NULL)) AS route_id) pr
          LEFT JOIN app.route r ON r.id = pr.route_id
          LEFT JOIN app.zone z ON z.id = coalesce(r.zone_id, o.zone_id)
          LEFT JOIN LATERAL (SELECT a.client_uuid, a.captured_at, a.business_date, a.delegate_task, a.rubric_id, a.rubric_version FROM app.call_assessment a
                              WHERE a.visit_plan_outlet_client_uuid = po.client_uuid AND a.kind = 'retailer_questionnaire' AND a.voided_at IS NULL
                              ORDER BY a.captured_at, a.id LIMIT 1) q ON true
          LEFT JOIN LATERAL (SELECT t.title, t.status FROM app.task t
                              WHERE q.delegate_task AND t.user_id = p.user_id AND t.outlet_id = po.outlet_id AND t.business_date = q.business_date AND t.voided_at IS NULL
                              ORDER BY t.captured_at, t.id LIMIT 1) tk ON true
         WHERE po.voided_at IS NULL AND p.voided_at IS NULL AND ${ctx.dateClause("p.plan_date")}
           AND ${ctx.zoneClause("coalesce(r.zone_id, o.zone_id)")} AND ${ctx.routeClause("coalesce(pr.route_id, -1)")}
        """,
    )
}

/**
 * `posm-survey` (SRM-B-08, contract 1.16.0): the answers of the POSM survey (and the other surveys) per outlet, read from the reuse view
 * `dw.v_survey_response`. Scope is the report context's (zone and route clauses on the view's own columns, token reach only); the photo is a flag, the media id
 * is never in the view. Voided answers are left out. The report lists EVERY survey kind (posm, amo_survey, tso_visit_query: the `Survey` column says which), under the key the owner asked for.
 * A text answer is free text and can hold a phone number: the view is personal and bi_reader does not read `answer_text` (V0191); this report, behind its own role and scope checks, is where the text is read.
 */
object PosmSurveyReport : ReportHandler {
    override val definition = definition(
        "posm-survey", "Survey Answers (every survey kind)", "field_force", "survey answer",
        listOf(
            col("business_date", "Date", "date", bn = "তারিখ"), col("zone_name", "Zone", "string", bn = "জোন"), col("route_code", "Route", "string", bn = "রুট"),
            col("outlet_code", "Outlet code", "string", bn = "আউটলেট কোড"), col("outlet_name", "Outlet", "string", bn = "আউটলেট"), col("username", "SR", "string", bn = "এসআর"),
            col("survey_kind", "Survey", "string", bn = "জরিপ"), col("question", "Question", "string", bn = "প্রশ্ন"), col("answer", "Answer", "string", bn = "উত্তর"),
            col("photo_taken", "Photo", "bool", bn = "ছবি"),
        ),
        listOf("period", "geo"),
        bn = "জরিপের উত্তর (সব ধরনের জরিপ)",
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT sv.business_date, z.name AS zone_name, r.code AS route_code, o.code AS outlet_code, o.name AS outlet_name, u.username, sv.survey_kind,
               coalesce(sv.question_label_en, '#' || sv.question_id) AS question,
               coalesce(sv.answer_text, sv.answer_option_code, CASE sv.answer_bool WHEN true THEN 'yes' WHEN false THEN 'no' END, sv.answer_num::text) AS answer,
               sv.photo_taken
          FROM dw.v_survey_response sv
          JOIN app.app_user u ON u.id = sv.user_id
          LEFT JOIN app.outlet o ON o.id = sv.outlet_id
          LEFT JOIN app.route r ON r.id = sv.route_id
          LEFT JOIN app.zone z ON z.id = coalesce(sv.zone_id, o.zone_id)
         WHERE sv.is_effective AND ${ctx.dateClause("sv.business_date")}
           AND ${ctx.zoneClause("coalesce(sv.zone_id, o.zone_id)")} AND ${ctx.routeClause("coalesce(sv.route_id, -1)")}
        """,
    )
}
