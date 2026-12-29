package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle

/**
 * Sales reports built from the sanitised specs docs/reports/02, 03, 07 and 11 (lane reports-sales, D-REPORTS-SALES-01..). Quantities are base units
 * (sticks, pieces, dozens), memo counts are distinct memos, money would be integer milli-taka (none of these reports shows money). Scope is the engine's
 * (the caller's reach from the token; selectors only narrow). A BRAND user is refused: none of the four has a brand-only cut (the portal gate refuses BRAND on
 * report queries as well; this is the second lock).
 */
private val SALES_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

private fun pairColumns(ws: WideSet, memoOnlyBsr: Boolean): List<ReportColumn> =
    if (memoOnlyBsr) ws.products.flatMap { p -> listOf(col(pKey(p, "memo"), "${p.name} Memo", "integer"), col(pKey(p, "bsr"), "${p.name} BSR", "decimal", unit = "ratio")) }
    else ws.products.flatMap { p -> listOf(col(pKey(p, "std"), "${p.name} STD", "integer"), col(pKey(p, "memo"), "${p.name} Memo", "integer")) }

private fun sumCols(ws: WideSet, std: Boolean, memo: Boolean): List<String> =
    ws.products.flatMap { p -> listOfNotNull(if (std) pKey(p, "std") else null, if (memo) pKey(p, "memo") else null) } +
        ws.categories.flatMap { c -> listOfNotNull(if (std) cKey(c, "std") else null, if (memo) cKey(c, "memo") else null) }

// ---------------------------------------------------------------------------------------------------------------------------------------------------
// 02 STD and Memo by Route

/**
 * The value column keys of report 02 in column order (M-31): each category's products, then that category's `Total` pair right after its last product, as the
 * current portal prints them; a product whose category is not among the set's categories (never expected) comes last. The key is `p<id>` or `c<id>`.
 */
private fun order02(ws: WideSet): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    val placed = mutableSetOf<Long>()
    for (c in ws.categories) {
        for (p in ws.products) if (p.categoryId == c.id) { out += "p${p.id}" to p.name; placed += p.id }
        out += "c${c.id}" to "Total ${c.name}"
    }
    return ws.products.filter { it.id !in placed }.map { "p${it.id}" to it.name } + out
}

/** The location levels of report 02, the Distribution House between territory and zone (the current portal's Location list). */
private val LEVELS_02 = listOf("wing", "division", "territory", "house", "zone", "route")

private fun idColumns02(level: String, grouping: String, classification: String = "total"): List<ReportColumn> {
    val i = LEVELS_02.indexOf(level)
    val out = mutableListOf(col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"))
    if (i >= 1) { out += col("division_code", "Division_Code", "string"); out += col("division", "Division", "string") }
    if (i >= 2) { out += col("territory_code", "Territory_Code", "string"); out += col("territory", "Territory", "string") }
    if (i >= 3) { out += col("house_code", "House_Code", "string"); out += col("house", "House", "string") }
    if (i >= 4) {
        out += col("zone_code", "Zone_Code", "string"); out += col("zone", "Zone", "string")
    }
    if (i >= 5) {
        out += col("route_code", "Route_Code", "string"); out += col("route", "Route", "string")
        out += col("username", "Username", "string"); out += col("sr_name", "Sr_Name", "string", pii = true)
    }
    when (classification) {
        "channel" -> out += col("classification", "Channel", "string")
        "sub_channel" -> out += col("classification", "Sub_Channel", "string")
    }
    // A week is named by its first day, a month 2026-12, a year 2026; the period total has no date.
    when (grouping) {
        "day" -> out += col("business_date", "Date", "date")
        "week", "month", "year" -> out += col("business_date", "Date", "string")
    }
    return out
}

private class IdSql(val select: List<String>, val group: List<String>)

private fun idSql02(level: String, grouping: String): IdSql {
    val i = LEVELS_02.indexOf(level)
    val sel = mutableListOf("min(wg.code) AS wing_code", "min(g.wing_name) AS wing")
    val grp = mutableListOf("g.wing_id")
    if (i >= 1) { sel += "min(dv.code) AS division_code"; sel += "min(g.division_name) AS division"; grp += "g.division_id" }
    if (i >= 2) { sel += "min(tr.code) AS territory_code"; sel += "min(g.territory_name) AS territory"; grp += "g.territory_id" }
    if (i >= 3) { sel += "min(hs.code) AS house_code"; sel += "min(g.house_name) AS house"; grp += "g.house_id" }
    if (i >= 4) { sel += "min(zn.code) AS zone_code"; sel += "min(g.zone_name) AS zone"; grp += "g.zone_id" }
    if (i >= 5) {
        sel += "min(g.route_code) AS route_code"; sel += "min(g.route_name) AS route"
        sel += "${srAgg("username")} AS username"; sel += "${srAgg("full_name")} AS sr_name"
        grp += "g.route_id"
    }
    val period = when (grouping) {
        "day" -> "b.business_date"
        "week" -> "to_char(date_trunc('week', b.business_date), 'YYYY-MM-DD')"
        "month" -> "to_char(b.business_date, 'YYYY-MM')"
        "year" -> "to_char(b.business_date, 'YYYY')"
        else -> null
    }
    if (period != null) { sel += "$period AS business_date"; grp += period }
    return IdSql(sel, grp)
}

/**
 * `std-memo-by-route` (docs/reports/02): STD (quantity sold) and Memo (distinct memos) per product, one row per route and day (or per route for the period), with
 * the SR assigned that day, the category totals (memos distinct over the category, not the sum of its products) and the choice of location level and product level.
 */
object StdMemoByRouteReport : ReportHandler {
    override val roles = SALES_ROLES
    override val definition = definition(
        "std-memo-by-route", "STD Memo Report", "sales", "route x day x product", idColumns02("route", "day"),
        listOf("period", "date_grouping", "location", "geo", "category", "product_type", "active_status", "products"), bn = "রুট অনুযায়ী এসটিডি ও মেমো",
    )

    /** The current portal's Report Type: both columns per product (the default), STD only or Memo only. */
    private fun std(ctx: ReportContext) = ctx.query.std_memo_type != "memo"
    private fun memo(ctx: ReportContext) = ctx.query.std_memo_type != "std"

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext {
        geoLevel(ctx, LEVELS_02)
        return ctx.withWide(resolveWide(h, ctx))
    }

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        return idColumns02(geoLevel(ctx, LEVELS_02), ctx.query.date_grouping, ctx.query.classification) + order02(ws).flatMap { (k, name) ->
            listOfNotNull(if (std(ctx)) col("${k}_std", "$name STD", "integer") else null, if (memo(ctx)) col("${k}_memo", "$name Memo", "integer") else null)
        }
    }

    /**
     * The vendor's subtotal rows in the Excel file (M-32): on by `cfg.report.std_memo_subtotals`, for the route and zone levels, when the request names no sort (the
     * rows then arrive in the default order: wing, division, territory, zone codes, route, date). A zone row set gets territory totals and above.
     */
    override fun xlsxSubtotals(ctx: ReportContext): ReportOutputs.SubtotalSpec? {
        val ws = ctx.wide ?: return null
        val level = geoLevel(ctx, LEVELS_02)
        if (!ctx.settings.stdMemoSubtotals || ctx.query.classification != "total" || level !in setOf("route", "zone") || ctx.query.output.sort.isNotEmpty()) return null
        val levels = listOf(
            ReportOutputs.SubtotalLevel("WING", "wing_code", "wing"), ReportOutputs.SubtotalLevel("DIVISION", "division_code", "division"),
            ReportOutputs.SubtotalLevel("TERRITORY", "territory_code", "territory"),
        ) + (if (level == "route") listOf(ReportOutputs.SubtotalLevel("ZONE", "zone_code", "zone")) else emptyList())
        return ReportOutputs.SubtotalSpec(levels, sumCols(ws, std(ctx), memo(ctx)), "wing_code")
    }

    /** The vendor sheet (docs/reports/02): sheet `STD & Memo Report`, column A empty, the title above, the header on row 9 and the data from row 10. */
    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout {
        fun words(s: String) = s.replaceFirstChar(Char::uppercase)
        val type = when (ctx.query.std_memo_type) { "std" -> "STD"; "memo" -> "MEMO"; else -> "STD MEMO" }
        val by = when (ctx.query.classification) { "channel" -> "Channel"; "sub_channel" -> "Sub Channel"; else -> "Total" }
        // The file name says the choices, as the current portal's does.
        val name = "By ${words(geoLevel(ctx, LEVELS_02))} By ${words(ctx.wide?.level ?: "sku")} By $by Classification By ${words(ctx.query.date_grouping)} Date By $type (${ctx.from} - ${ctx.to}).xlsx"
        return ReportOutputs.XlsxLayout("STD & Memo Report", "STD & Memo Report ( ${ctx.from} to ${ctx.to} )", 8, 1, name)
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val level = geoLevel(ctx, LEVELS_02)
        val day = ctx.query.date_grouping == "day"
        val id = idSql02(level, ctx.query.date_grouping)
        val select = id.select + order02(ws).flatMap { (k, _) -> listOfNotNull(if (std(ctx)) "${k}_std" else null, if (memo(ctx)) "${k}_memo" else null) }.map { "coalesce(sum(${if (it.startsWith("p")) "pv" else "cv"}.$it), 0)::bigint AS $it" }
        if (ctx.query.classification != "total") return SqlSpec(classified(ctx, ws, level, id, select), totalColumns = sumCols(ws, std(ctx), memo(ctx)))
        val pv = (listOf("f.route_id", "f.business_date") + productPivot(ws, "f", "k", "std", "memo")).joinToString(", ")
        val cv = (listOf("c.route_id", "c.business_date") + categoryPivot(ws, "c", "cat", "std", "memo")).joinToString(", ")
        val sql = """
            WITH base AS (${routeDayBase(ctx, day)}),
            ${categoryFacts(ctx, ws.categories.isNotEmpty())},
            f AS (${levelFacts(ws.level, ctx)}),
            pv AS (SELECT $pv FROM f GROUP BY f.route_id, f.business_date),
            cv AS (SELECT $cv FROM cat c GROUP BY c.route_id, c.business_date)
            SELECT ${select.joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              $GEO_CODE_JOINS ${if (level == "route") SR_LATERAL else ""}
              LEFT JOIN pv ON pv.route_id = b.route_id AND pv.business_date = b.business_date
              LEFT JOIN cv ON cv.route_id = b.route_id AND cv.business_date = b.business_date
             WHERE ${ctx.zoneClause("g.zone_id")}
             GROUP BY ${id.group.joinToString(", ")}
        """.trimIndent()
        return SqlSpec(sql, totalColumns = sumCols(ws, std(ctx), memo(ctx)))
    }

    /**
     * The Classification Type of the current portal: a row per place, period and channel (or sub channel) of the outlet. It reads the memo lines, since the route-day
     * aggregates have no outlet, with the same Web Entry rule: a SKU the Web Entry replaces is taken from the entry. An entry names no outlet, so its quantity, and that of an
     * outlet without a sub channel, stands in the row "Not classified"; the quantities of the rows add up to the row of `total`. Only places and classes with a sale have a row.
     */
    private fun classified(ctx: ReportContext, ws: WideSet, level: String, id: IdSql, select: List<String>): String {
        val name = if (ctx.query.classification == "channel") "o.channel" else "sc.name"
        val node = when (ws.level) { "category" -> "p.category_id"; "segment" -> "p.segment_id"; "brand" -> "p.brand_id"; "variant" -> "p.variant_id"; else -> "p.sku_id" }
        fun facts(k: String, alias: String) = "SELECT s.route_id, s.business_date, s.cls, $k AS $alias, sum(s.qty)::bigint AS std, (count(DISTINCT s.memo) + coalesce(max(s.web_memos), 0))::bigint AS memo " +
            "FROM src s JOIN dw.dim_product p ON p.sku_id = s.sku_id GROUP BY 1, 2, 3, 4"
        val pv = (listOf("f.route_id", "f.business_date", "f.cls") + productPivot(ws, "f", "k", "std", "memo")).joinToString(", ")
        val cv = (listOf("c.route_id", "c.business_date", "c.cls") + categoryPivot(ws, "c", "cat", "std", "memo")).joinToString(", ")
        return """
            WITH web AS (SELECT v.route_id, v.business_date, v.sku_id, v.sold_qty_base, v.memo_count FROM dw.v_route_day_sku_sales v
                          WHERE ${ctx.dateClause("v.business_date")} AND ${ctx.zoneClause("v.zone_id")} AND ${ctx.routeClause("v.route_id")} AND v.source IN ('web', 'web_replaces_app')),
            src AS (SELECT l.route_id, l.business_date, coalesce($name, 'Not classified') AS cls, l.sku_id, l.qty_base AS qty, l.memo_client_uuid AS memo, NULL::int AS web_memos
                      FROM dw.fact_memo_line l JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date
                      LEFT JOIN dw.dim_outlet o ON o.outlet_id = l.outlet_id LEFT JOIN app.sub_channel sc ON sc.id = o.sub_channel_id
                      LEFT JOIN web w ON w.route_id = l.route_id AND w.business_date = l.business_date AND w.sku_id = l.sku_id
                     WHERE ${ctx.dateClause("l.business_date")} AND ${ctx.dateClause("m.business_date")} AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("l.route_id")}
                       AND m.status = 'active' AND m.line_count > 0 AND NOT l.voided AND l.line_kind = 'sale' AND w.sku_id IS NULL
                    UNION ALL
                    SELECT w.route_id, w.business_date, 'Not classified', w.sku_id, w.sold_qty_base, NULL::uuid, w.memo_count FROM web w),
            base AS (SELECT DISTINCT s.route_id, s.business_date, s.cls FROM src s),
            pv AS (SELECT $pv FROM (${facts(node, "k")}) f GROUP BY f.route_id, f.business_date, f.cls),
            cv AS (SELECT $cv FROM (${facts("p.category_id", "cat")}) c GROUP BY c.route_id, c.business_date, c.cls)
            SELECT ${(id.select + "b.cls AS classification" + select.drop(id.select.size)).joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              $GEO_CODE_JOINS ${if (level == "route") SR_LATERAL else ""}
              LEFT JOIN pv ON pv.route_id = b.route_id AND pv.business_date = b.business_date AND pv.cls = b.cls
              LEFT JOIN cv ON cv.route_id = b.route_id AND cv.business_date = b.business_date AND cv.cls = b.cls
             WHERE ${ctx.zoneClause("g.zone_id")}
             GROUP BY ${(id.group + "b.cls").joinToString(", ")}
        """.trimIndent()
    }
}

/**
 * `route-std-live` (D-PORTAL-PARITY-05): the current portal's "Route Wise Live STD Report": Wing, Division, Territory, Zone, Route, the quantity sold of each chosen
 * product, then each category's total, one row per route of the period. Quantities are base units. `route-std` (route x SKU rows) stays as it is: the AMO app reads it.
 * The total of a category is the sum over the category, whatever products are chosen, as in `std-memo-by-route`.
 */
object RouteStdLiveReport : ReportHandler {
    override val roles = SALES_ROLES
    private val ID = listOf(col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory", "Territory", "string"), col("zone", "Zone", "string"), col("route", "Route", "string"))
    override val definition = definition(
        "route-std-live", "Route Wise Live STD Report", "sales", "route x product", ID,
        listOf("period", "geo", "category", "product_type", "active_status", "products"), bn = "রুট অনুযায়ী লাইভ এসটিডি রিপোর্ট",
    )
    override val dynamicColumns: Boolean get() = true

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = ctx.withWide(resolveWide(h, ctx))

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        return ID + order02(ws).map { (k, name) -> col("${k}_std", name, "integer") }
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val values = order02(ws).map { (k, _) -> "coalesce(sum(${if (k.startsWith("p")) "pv" else "cv"}.${k}_std), 0)::bigint AS ${k}_std" }
        val pv = (listOf("f.route_id", "f.business_date") + productPivot(ws, "f", "k", "std", null)).joinToString(", ")
        val cv = (listOf("c.route_id", "c.business_date") + categoryPivot(ws, "c", "cat", "std", null)).joinToString(", ")
        val sql = """
            WITH base AS (${routeDayBase(ctx, false)}),
            ${categoryFacts(ctx, ws.categories.isNotEmpty())},
            f AS (${levelFacts(ws.level, ctx)}),
            pv AS (SELECT $pv FROM f GROUP BY f.route_id, f.business_date),
            cv AS (SELECT $cv FROM cat c GROUP BY c.route_id, c.business_date)
            SELECT ${(listOf("min(g.wing_name) AS wing", "min(g.division_name) AS division", "min(g.territory_name) AS territory", "min(g.zone_name) AS zone", "min(g.route_name) AS route") + values).joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              LEFT JOIN pv ON pv.route_id = b.route_id AND pv.business_date = b.business_date
              LEFT JOIN cv ON cv.route_id = b.route_id AND cv.business_date = b.business_date
             WHERE ${ctx.zoneClause("g.zone_id")}
             GROUP BY g.wing_id, g.division_id, g.territory_id, g.zone_id, g.route_id
        """.trimIndent()
        return SqlSpec(sql, totalColumns = ws.products.map { pKey(it, "std") } + ws.categories.map { cKey(it, "std") })
    }
}

// ---------------------------------------------------------------------------------------------------------------------------------------------------
// 07 CPR and BSR

private fun idColumns07(level: String): List<ReportColumn> {
    val i = GEO_LEVELS.indexOf(level)
    val out = mutableListOf(col("wing", "Wing", "string"))
    if (i >= 1) out += col("division", "Division", "string")
    if (i >= 2) { out += col("territory_code", "Territory_Code", "string"); out += col("territory", "Territory", "string") }
    if (i >= 3) out += col("zone", "Zone", "string")
    if (i >= 4) { out += col("route_code", "Route_Code", "string"); out += col("route", "Route", "string") }
    return out + listOf(
        col("target_outlets", "Target Outlets", "integer"), col("successful_calls", "Successful Call", "integer"),
        col("cpr", "CPR", "decimal", unit = "ratio"),
    )
}

/**
 * `cpr-bsr-by-route` (docs/reports/07): Target Outlets, Successful Call and CPR per route, then per product the memos that contain it and
 * **BSR = memos containing the product / Target Outlets** (the spec's definition; the older `route-bsr-cpr` and `sales-summary` keep `bsr_pct` = brand memos /
 * the route's active memos, which the spec calls the call/memo ratio). Route-days are the national route set: planned, not excused, normal SR routes (manual,
 * dummy and AMO routes are left out). Target Outlets falls back to the live Web Entry's target, then the route's active outlets, on a day without a frozen target, and Web Entry calls count (the greater of app and web, never the sum). Higher levels sum the counts and divide (never average ratios). Ratios are fractions of 1 with six decimals.
 */
object CprBsrByRouteReport : ReportHandler {
    override val roles = SALES_ROLES
    override val definition = definition(
        "cpr-bsr-by-route", "CPR and BSR by Route", "sales", "route x product", idColumns07("route"),
        listOf("period", "location", "geo", "category", "product_type", "active_status", "products"), bn = "রুট অনুযায়ী সিপিআর ও বিএসআর",
    )

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext {
        geoLevel(ctx)
        return ctx.withWide(resolveWide(h, ctx))
    }

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        return idColumns07(geoLevel(ctx)) + pairColumns(ws, true)
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val level = geoLevel(ctx)
        val i = GEO_LEVELS.indexOf(level)
        val sel = mutableListOf("min(g.wing_name) AS wing")
        val grp = mutableListOf("g.wing_id")
        if (i >= 1) { sel += "min(g.division_name) AS division"; grp += "g.division_id" }
        if (i >= 2) { sel += "min(tr.code) AS territory_code"; sel += "min(g.territory_name) AS territory"; grp += "g.territory_id" }
        if (i >= 3) { sel += "min(g.zone_name) AS zone"; grp += "g.zone_id" }
        if (i >= 4) { sel += "min(g.route_code) AS route_code"; sel += "min(g.route_name) AS route"; grp += "g.route_id" }
        sel += "coalesce(sum(b.target_outlets), 0)::bigint AS target_outlets"
        sel += "coalesce(sum(b.successful_calls), 0)::bigint AS successful_calls"
        sel += "round(sum(b.successful_calls)::numeric / nullif(sum(b.target_outlets), 0), 6) AS cpr"
        for (p in ws.products) {
            sel += "coalesce(sum(pv.${pKey(p, "memo")}), 0)::bigint AS ${pKey(p, "memo")}"
            sel += "round(coalesce(sum(pv.${pKey(p, "memo")}), 0)::numeric / nullif(sum(b.target_outlets), 0), 6) AS ${pKey(p, "bsr")}"
        }
        val pv = (listOf("f.route_id", "f.business_date") + productPivot(ws, "f", "k", null, "memo")).joinToString(", ")
        val sql = """
            WITH oc AS (SELECT o.route_id, count(*) AS n FROM app.outlet o WHERE o.status = 'active' AND ${ctx.routeClause("o.route_id")} GROUP BY o.route_id),
            -- Target Outlets of a route-day: the figure frozen at the first bundle; when no bundle was downloaded (absent SR, Web Entry day) the route's active outlets
            -- (the live Web Entry's own target first, then the route's active outlets: the fallback the Web Entry screen itself uses). Successful Call: the greater of the app and Web Entry calls.
            base AS (SELECT a.route_id, a.business_date,
                            coalesce(rd.target_outlets, we.target_outlets, oc.n, 0)::bigint AS target_outlets,
                            greatest(a.successful_calls, coalesce(we.successful_calls, 0))::bigint AS successful_calls
                       FROM dw.agg_daily_route a
                       LEFT JOIN app.route_day rd ON rd.route_id = a.route_id AND rd.business_date = a.business_date
                       LEFT JOIN app.web_entry_route_day we ON we.route_id = a.route_id AND we.business_date = a.business_date AND we.replaced_at IS NULL AND we.voided_at IS NULL
                       LEFT JOIN oc ON oc.route_id = a.route_id
                      WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.routeClause("a.route_id")} AND a.planned AND NOT a.exception_approved),
            ${categoryFacts(ctx, ws.level == "category")},
            f AS (${levelFacts(ws.level, ctx)}),
            pv AS (SELECT $pv FROM f GROUP BY f.route_id, f.business_date)
            SELECT ${sel.joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              $GEO_CODE_JOINS
              LEFT JOIN pv ON pv.route_id = b.route_id AND pv.business_date = b.business_date
             -- One boolean, not two comparisons: on these computed columns the planner expects 1 row from two equalities and loops over the base rows (24 s instead of 1 s for the country).
             WHERE ${ctx.zoneClause("g.zone_id")} AND coalesce(g.route_class = 'normal' AND g.route_kind = 'sr', false)
             GROUP BY ${grp.joinToString(", ")}
        """.trimIndent()
        return SqlSpec(sql, totalColumns = listOf("target_outlets", "successful_calls") + ws.products.map { pKey(it, "memo") })
    }
}

// ---------------------------------------------------------------------------------------------------------------------------------------------------
// 11 Online / Offline sales and calls

private fun idColumns11(level: String, last: List<ReportColumn>): List<ReportColumn> {
    val route = level == "route"
    val out = mutableListOf(
        col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory", "Territory", "string"), col("territory_code", "Territory_Code", "string"),
    )
    if (route) out += listOf(
        col("house", "House", "string"), col("zone", "Zone", "string"), col("zone_code", "Zone_Code", "string"), col("route", "Route", "string"),
        col("route_code", "Route_Code", "string"), col("sr_name", "Sr_Name", "string", pii = true), col("username", "Username", "string"),
    )
    return out + last
}

private fun idSql11(level: String): IdSql {
    val sel = mutableListOf("min(g.wing_name) AS wing", "min(g.division_name) AS division", "min(g.territory_name) AS territory", "min(tr.code) AS territory_code")
    val grp = mutableListOf("g.wing_id", "g.division_id", "g.territory_id")
    if (level == "route") {
        sel += "min(g.house_name) AS house"; sel += "min(g.zone_name) AS zone"; sel += "min(zn.code) AS zone_code"; sel += "min(g.route_name) AS route"
        sel += "min(g.route_code) AS route_code"; sel += "${srAgg("full_name")} AS sr_name"; sel += "${srAgg("username")} AS username"
        grp += "g.house_id"; grp += "g.zone_id"; grp += "g.route_id"
    }
    return IdSql(sel, grp)
}

private fun split11(part: String, total: String): List<ReportColumn> =
    listOf(
        col("total_$part", "Total_$total", "integer"), col("offline_$part", "Offline_$total", "integer"), col("online_$part", "Online_$total", "integer"),
        col("offline_${part}_percentage", "Offline_${total}_Percentage", "decimal", unit = "fraction"), col("online_${part}_percentage", "Online_${total}_Percentage", "decimal", unit = "fraction"),
    )

private fun level11(ctx: ReportContext) = geoLevel(ctx, listOf("territory", "route"))

private fun split11Select(part: String, offline: String, online: String): List<String> {
    val off = "coalesce(sum($offline), 0)"
    val on = "coalesce(sum($online), 0)"
    return listOf(
        "($off + $on)::bigint AS total_$part", "$off::bigint AS offline_$part", "$on::bigint AS online_$part",
        "round($off::numeric / nullif($off + $on, 0), 6) AS offline_${part}_percentage", "round($on::numeric / nullif($off + $on, 0), 6) AS online_${part}_percentage",
    )
}

/**
 * `online-offline-sales` (docs/reports/11, sheets Territory Sales(Cigarette) and Route Sales(Cigarette)): cigarette sticks sold on memos created offline versus
 * online (the flag the device set at creation, kept after sync); `location` territory or route (default). The route is every memo of the route whoever made it
 * (assigned SR, cover or AMO device). Web Entry sales and paper-backfilled memos (entry_source 'manual') have no device flag: they are not in this report (Total = Offline + Online holds).
 */
object OnlineOfflineSalesReport : ReportHandler {
    override val roles = SALES_ROLES
    override val definition = definition(
        "online-offline-sales", "Online / Offline Sales (Cigarette)", "ops", "route or territory", idColumns11("route", split11("std", "Std")),
        listOf("period", "location", "geo"), bn = "অনলাইন অফলাইন বিক্রয় (সিগারেট)",
    )

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext { level11(ctx); return ctx }
    override fun columns(ctx: ReportContext) = idColumns11(level11(ctx), split11("std", "Std"))

    override fun spec(ctx: ReportContext): SqlSpec {
        val level = level11(ctx)
        val id = idSql11(level)
        val sel = id.select + split11Select("std", "ms.off_q", "ms.on_q")
        val sql = """
            WITH base AS (SELECT a.route_id, a.business_date FROM dw.agg_daily_route a WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.routeClause("a.route_id")}),
            ms AS (SELECT m.route_id, m.business_date, sum(l.qty_base) FILTER (WHERE m.captured_offline) AS off_q, sum(l.qty_base) FILTER (WHERE NOT m.captured_offline) AS on_q
                     FROM dw.fact_memo m JOIN dw.fact_memo_line l ON l.memo_client_uuid = m.memo_client_uuid AND l.business_date = m.business_date
                     JOIN dw.dim_product p ON p.sku_id = l.sku_id
                    WHERE ${ctx.dateClause("m.business_date")} AND ${ctx.dateClause("l.business_date")} AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("m.route_id")}
                      AND m.entry_source = 'device' AND m.status = 'active' AND m.line_count > 0 AND NOT l.voided AND l.line_kind = 'sale' AND p.category_code = 'cigarette'
                    GROUP BY m.route_id, m.business_date)
            SELECT ${sel.joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              $GEO_CODE_JOINS ${if (level == "route") SR_LATERAL else ""}
              LEFT JOIN ms ON ms.route_id = b.route_id AND ms.business_date = b.business_date
             WHERE ${ctx.zoneClause("g.zone_id")}
             GROUP BY ${id.group.joinToString(", ")}
        """.trimIndent()
        return SqlSpec(sql, totalColumns = listOf("total_std", "offline_std", "online_std"))
    }
}

/**
 * `online-offline-calls` (docs/reports/11, sheets Territory Wise Call and Route Wise Call): every completed SR outlet call, with or without a sale, split by the
 * flag the device set when the call was made. Total_Call is therefore higher than Successful Call of `cpr-bsr-by-route`; the difference is the zero-sale calls.
 */
object OnlineOfflineCallsReport : ReportHandler {
    override val roles = SALES_ROLES
    override val definition = definition(
        "online-offline-calls", "Online / Offline Calls", "ops", "route or territory", idColumns11("route", split11("call", "Call")),
        listOf("period", "location", "geo"), bn = "অনলাইন অফলাইন কল",
    )

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext { level11(ctx); return ctx }
    override fun columns(ctx: ReportContext) = idColumns11(level11(ctx), split11("call", "Call"))

    override fun spec(ctx: ReportContext): SqlSpec {
        val level = level11(ctx)
        val id = idSql11(level)
        val sel = id.select + split11Select("call", "cl.off_c", "cl.on_c")
        val sql = """
            WITH base AS (SELECT a.route_id, a.business_date FROM dw.agg_daily_route a WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.routeClause("a.route_id")}),
            cl AS (SELECT f.route_id, f.business_date, count(*) FILTER (WHERE v.captured_offline) AS off_c, count(*) FILTER (WHERE NOT v.captured_offline) AS on_c
                     FROM dw.fact_visit f JOIN app.visit v ON v.client_uuid = f.visit_client_uuid AND v.business_date = f.business_date
                    WHERE ${ctx.dateClause("f.business_date")} AND ${ctx.dateClause("v.business_date")} AND ${ctx.zoneClause("f.zone_id")} AND ${ctx.routeClause("f.route_id")}
                      AND f.completed AND NOT f.voided AND f.visit_kind = 'sr_call'
                    GROUP BY f.route_id, f.business_date)
            SELECT ${sel.joinToString(", ")}
              FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
              $GEO_CODE_JOINS ${if (level == "route") SR_LATERAL else ""}
              LEFT JOIN cl ON cl.route_id = b.route_id AND cl.business_date = b.business_date
             WHERE ${ctx.zoneClause("g.zone_id")}
             GROUP BY ${id.group.joinToString(", ")}
        """.trimIndent()
        return SqlSpec(sql, totalColumns = listOf("total_call", "offline_call", "online_call"))
    }
}

// ---------------------------------------------------------------------------------------------------------------------------------------------------
// 03 By Outlet by product

private fun idColumns03(): List<ReportColumn> = listOf(
    col("wing_code", "Wing Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division Code", "string"), col("division", "Division", "string"),
    col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"), col("house_code", "House Code", "string"), col("house", "House", "string"),
    col("zone_code", "Zone Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route Code", "string"), col("route", "Route", "string"),
    col("visit_frequency", "Visit Frequency", "integer", unit = "per week"), col("visit_day", "Visit Day", "string"),
    col("sales_rep_id", "Sales_Rep_Id", "string"), col("sales_rep_name", "Sales_Rep_Name", "string", pii = true), col("phone_no", "Phone_No", "string", pii = true),
    col("status", "Status", "string"), col("latitude", "Latitude", "decimal"), col("longitude", "Longitude", "decimal"),
    col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"), col("cluster", "Cluster", "string"), col("cluster_type", "Cluster Type", "string"),
    col("sub_channel", "Sub-Channel", "string"), col("channel", "Channel", "string"),
)

/**
 * `by-outlet-product` (docs/reports/03, By SKU layout): one row per outlet with STD and Memo for each product of the chosen level for the period, the outlet's
 * placement, schedule, SR and location. Memos are the latest version of each memo, distinct per outlet and product node (a memo with two SKUs of one brand counts
 * once at brand level). Without a STD or memo criterion every outlet of the master inside the caller's reach is listed (zero rows included); with one, only the
 * buying outlets whose totals pass it (applied to the outlet totals over the selected products, never to single memos; the STD criterion is in thousands as the
 * spec's label says). The sales are cut by the zone and route the memo was made on, so a moved outlet's past sales stay with the old route's reach. The sales
 * are attributed to the channel and sub-channel the outlet had on the memo date (D-OWNER-FOLLOW-APSIS-01 row 34): an outlet that moved inside the period has one row per
 * placement with its sales split between them (totals unchanged; the STD and memo criteria still apply to the outlet's total), and the zero-sale rows keep today's
 * placement. A row is an outlet on the route of its memos (a moved outlet's past sales stay with the old route, whose geography chain, as on the memo date, and SR
 * of that date the row shows); the cluster column is today's.
 */
object ByOutletProductReport : ReportHandler {
    /** The key of an output row: the outlet on the route of the memo, with the channel, geography chain and SR as on the memo date. */
    private const val PK = "outlet_id, rid, ch, sc, gz, gt, gd, gw, gh, sr"

    override val roles = SALES_ROLES
    override val definition = definition(
        "by-outlet-product", "By Outlet by Product", "outlet", "outlet x product", idColumns03(),
        listOf("period", "geo", "category", "product_type", "products", "active_status", "sub_channels", "std_criteria", "memo_criteria", "outlet_code"), bn = "আউটলেট ও পণ্য অনুযায়ী",
    )

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = ctx.withWide(resolveWide(h, ctx, productStatus = false))

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        val hidden = when (ctx.query.std_memo_type) { "std" -> "_memo"; "memo" -> "_std"; else -> null } // the current portal's Report Type
        return idColumns03() + pairColumns(ws, false).filter { hidden == null || !it.key.endsWith(hidden) }
    }

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout {
        val level = ctx.wide?.level ?: "sku"
        return ReportOutputs.XlsxLayout("By outlet by $level", "By outlet by $level report ( ${ctx.from} to ${ctx.to} )", 6, 0, "By Outlet By ${level.replaceFirstChar(Char::uppercase)} Std Memo Report (${ctx.from} - ${ctx.to}).xlsx")
    }

    override fun spec(ctx: ReportContext): SqlSpec = outletSpec(ctx, false)

    /** Most value columns of the by-day layout: products x days. */
    private const val MAX_DAY_COLUMNS = 400

    private fun days(ctx: ReportContext): List<java.time.LocalDate> = generateSequence(ctx.from) { it.plusDays(1) }.takeWhile { !it.isAfter(ctx.to) }.toList()
    private fun dayKey(p: WideProduct, d: java.time.LocalDate) = "p${p.id}_d${d.toString().replace("-", "")}"

    /** The current portal's words for a day: `3rd december`. */
    private fun dayWords(d: java.time.LocalDate): String {
        val n = d.dayOfMonth
        val end = if (n in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$n$end ${d.month.name.lowercase()}"
    }

    /** By Outlet By Day (docs/reports/03): the same outlet columns, then the STD of each day; with several products each day's column names its product. */
    internal fun dayColumns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: error("prepare was not run")
        val days = days(ctx)
        if (ws.products.size * days.size > MAX_DAY_COLUMNS) invalidQuery("products", "too_many")
        return idColumns03() + ws.products.flatMap { p -> days.map { d -> col(dayKey(p, d), if (ws.products.size == 1) dayWords(d) else "${p.name} ${dayWords(d)}", "integer") } }
    }

    internal fun outletSpec(ctx: ReportContext, byDay: Boolean): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val sub = if (ctx.query.sub_channels.isEmpty()) "" else "AND k.sc = ANY(:subs)"
        val bd = if (byDay) ", bd" else ""
        val (prod, prodBinds) = productClause(ctx, "p")
        val std = ctx.query.std_criteria.takeUnless { byDay }
        val memo = ctx.query.memo_criteria.takeUnless { byDay }
        val criteria = listOfNotNull(
            std?.let { "coalesce(tot.std, 0) ${it.op} :stdv" },
            memo?.let { "coalesce(tot.memos, 0) ${it.op} :memov" },
        )
        val status = when (ctx.query.active_status) { "active" -> "AND o.status = 'active'"; "inactive" -> "AND o.status <> 'active'"; else -> "" }
        // A zero-sale outlet keeps today's placement; a sold row carries the placement the memo had (route, geography chain, channel, SR on the memo date).
        val zeroFill = if (criteria.isEmpty()) "UNION ALL SELECT x.outlet_id, x.route_id, x.channel, x.sub_channel_id, xg.zone_id, xg.territory_id, xg.division_id, xg.wing_id, xg.house_id, CAST(NULL AS bigint) " +
            "FROM dw.dim_outlet x LEFT JOIN dw.dim_geo xg ON xg.route_id = x.route_id WHERE ${ctx.zoneClause("x.zone_id")} AND ${ctx.routeClause("x.route_id")} AND NOT EXISTS (SELECT 1 FROM tot t0 WHERE t0.outlet_id = x.outlet_id)" else ""
        val pkCols = PK.split(", ")
        val pv = (pkCols.map { "ln.$it" } + (if (byDay) ws.products.flatMap { p -> days(ctx).map { d -> "sum(ln.std) FILTER (WHERE ln.k = ${p.id} AND ln.bd = DATE '$d') AS ${dayKey(p, d)}" } } else productPivot(ws, "ln", "k", "std", "memo"))).joinToString(", ")
        val pvJoin = pkCols.joinToString(" AND ") { "pv.$it IS NOT DISTINCT FROM k.$it" }
        val reach = "(${ctx.zoneClause("k.gz")} AND ${ctx.routeClause("k.rid")})"
        val sel = listOf(
            "CASE WHEN $reach THEN wg.code END AS wing_code", "CASE WHEN $reach THEN wg.name END AS wing", "CASE WHEN $reach THEN dv.code END AS division_code", "CASE WHEN $reach THEN dv.name END AS division", "CASE WHEN $reach THEN tr.code END AS territory_code",
            "CASE WHEN $reach THEN tr.name END AS territory", "CASE WHEN $reach THEN hs.code END AS house_code", "CASE WHEN $reach THEN hs.name END AS house", "CASE WHEN $reach THEN zn.code END AS zone_code", "CASE WHEN $reach THEN zn.name END AS zone",
            "CASE WHEN $reach THEN r.code END AS route_code", "CASE WHEN $reach THEN r.name END AS route",
            "CASE WHEN $reach THEN CASE r.visit_kind WHEN 'daily' THEN 6 WHEN '3f' THEN 3 WHEN '2f' THEN 2 END END AS visit_frequency",
            "CASE WHEN $reach THEN array_to_string(ARRAY[CASE WHEN (r.visit_days_mask & 1) > 0 THEN 'Sat' END, CASE WHEN (r.visit_days_mask & 2) > 0 THEN 'Sun' END, " +
                "CASE WHEN (r.visit_days_mask & 4) > 0 THEN 'Mon' END, CASE WHEN (r.visit_days_mask & 8) > 0 THEN 'Tue' END, " +
                "CASE WHEN (r.visit_days_mask & 16) > 0 THEN 'Wed' END, CASE WHEN (r.visit_days_mask & 32) > 0 THEN 'Thu' END, " +
                "CASE WHEN (r.visit_days_mask & 64) > 0 THEN 'Fri' END], ', ') END AS visit_day",
            "CASE WHEN $reach THEN sr.username END AS sales_rep_id", "CASE WHEN $reach THEN coalesce(sr.full_name, 'Vacant') END AS sales_rep_name", "CASE WHEN $reach THEN sr.phone END AS phone_no",
            "o.status AS status", "o.lat AS latitude", "o.lng AS longitude", "o.code AS outlet_code", "o.name AS outlet_name", "cl.name AS cluster",
            "cl.cluster_type AS cluster_type", "sc.name AS sub_channel", "k.ch AS channel",
        ) + (if (byDay) ws.products.flatMap { p -> days(ctx).map { dayKey(p, it) } } else ws.products.flatMap { p -> listOf(pKey(p, "std"), pKey(p, "memo")) }).map { "coalesce(pv.$it, 0)::bigint AS $it" }
        val sql = """
            WITH fm AS MATERIALIZED (SELECT m.memo_client_uuid, m.business_date, m.outlet_id, m.route_id FROM dw.fact_memo m
                         WHERE ${ctx.dateClause("m.business_date")} AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("m.route_id")} AND m.status = 'active' AND m.line_count > 0),
            ${AsWasSql.outletCte("oo", "SELECT fm.outlet_id FROM fm", ":from", ":to")},
            ${AsWasSql.geoCte("mg", "SELECT fm.route_id FROM fm", ":from", ":to")},
            lm AS (SELECT m.outlet_id, m.route_id AS rid, oo.channel AS ch, oo.sub_channel_id AS sc, mg.zone_id AS gz, mg.territory_id AS gt, mg.division_id AS gd,
                               mg.wing_id AS gw, mg.house_id AS gh,
                               coalesce((SELECT rd.assigned_user_id FROM app.route_day rd WHERE rd.route_id = m.route_id AND rd.business_date = m.business_date),
                                        (SELECT ra.user_id FROM app.route_assignment ra WHERE ra.route_id = m.route_id AND ra.kind = 'primary' AND ra.valid_from <= m.business_date
                                            AND (ra.valid_to IS NULL OR ra.valid_to > m.business_date) LIMIT 1)) AS sr,
                               l.memo_client_uuid, m.business_date AS bd, ${levelKey(ws.level, "p")} AS k, l.qty_base
                          FROM dw.fact_memo_line l JOIN fm m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date
                          JOIN oo ${AsWasSql.outletOn("oo", "m.outlet_id", "m.business_date")}
                          LEFT JOIN mg ${AsWasSql.geoOn("mg", "m.route_id", "m.business_date")}
                          JOIN dw.dim_product p ON p.sku_id = l.sku_id
                         WHERE ${ctx.dateClause("l.business_date")} AND NOT l.voided AND l.line_kind = 'sale' AND $prod),
            ln AS (SELECT $PK, k$bd, count(DISTINCT memo_client_uuid) AS memo, sum(qty_base) AS std FROM lm GROUP BY $PK, k$bd),
            tot AS (SELECT outlet_id, count(DISTINCT memo_client_uuid) AS memos, sum(qty_base) AS std FROM lm GROUP BY outlet_id),
            pv AS (SELECT $pv FROM ln GROUP BY ${pkCols.joinToString { "ln.$it" }}),
            keys AS (SELECT $PK FROM (SELECT DISTINCT $PK FROM lm) q $zeroFill)
            SELECT ${sel.joinToString(", ")}
              FROM keys k JOIN app.outlet o ON o.id = k.outlet_id
              LEFT JOIN app.route r ON r.id = k.rid
              LEFT JOIN app.wing wg ON wg.id = k.gw LEFT JOIN app.division dv ON dv.id = k.gd LEFT JOIN app.territory tr ON tr.id = k.gt
              LEFT JOIN app.house hs ON hs.id = k.gh LEFT JOIN app.zone zn ON zn.id = k.gz
              LEFT JOIN app.cluster cl ON cl.id = o.cluster_id LEFT JOIN app.sub_channel sc ON sc.id = k.sc
              LEFT JOIN LATERAL (SELECT u.username, u.full_name, u.phone FROM app.app_user u WHERE $reach AND u.id = coalesce(k.sr,
                   (SELECT ra.user_id FROM app.route_assignment ra WHERE ra.route_id = k.rid AND ra.kind = 'primary' AND ra.valid_from <= CAST(:to AS date)
                       AND (ra.valid_to IS NULL OR ra.valid_to > CAST(:to AS date)) LIMIT 1),
                   (SELECT rd.assigned_user_id FROM app.route_day rd WHERE rd.route_id = k.rid AND rd.business_date BETWEEN CAST(:from AS date) AND CAST(:to AS date)
                       AND rd.assigned_user_id IS NOT NULL ORDER BY rd.business_date DESC LIMIT 1))) sr ON true
              LEFT JOIN pv ON $pvJoin LEFT JOIN tot ON tot.outlet_id = o.id
             WHERE (CAST(:ocode AS text) IS NULL OR o.code = :ocode) $status $sub ${criteria.joinToString("") { " AND $it" }}
        """.trimIndent()
        val binds = mutableMapOf<String, Any?>("ocode" to ctx.query.outlet_code?.takeIf { it.isNotBlank() })
        binds.putAll(prodBinds)
        if (sub.isNotEmpty()) binds["subs"] = ctx.query.sub_channels.toTypedArray()
        std?.let { binds["stdv"] = it.value * 1000.0 }
        memo?.let { binds["memov"] = it.value }
        return SqlSpec(sql, binds)
    }
}
