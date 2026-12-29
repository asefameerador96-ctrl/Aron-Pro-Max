package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle

/**
 * TSO SR Daily Dashboard Report (docs/reports/17, D-PORTAL-PARITY-14): one day, the share of a territory's outlets that reached their sales and memo target per brand, and the
 * outlets that did not. The targets of the month are per route: an outlet's target of the day is the route's month target / working days of the month / active outlets of the
 * route, and never more than one memo. An outlet of a route without a target for the brand reached nothing and is not on the missed list.
 */
internal object SrDaily {
    val ROLES: Set<Role> = REPORT_ROLES - Role.BRAND
    const val MAX_BRANDS = 40

    fun oneDay(ctx: ReportContext) { if (ctx.from != ctx.to) invalidQuery("period", "one_day") }

    /** The brands that have a product, in the order of the product tree. */
    fun brands(h: Handle): List<WideProduct> = h.createQuery(
        """SELECT b.id, b.name FROM app.product_node b JOIN app.product_node s ON s.id = b.parent_id JOIN app.product_node c ON c.id = s.parent_id
            WHERE b.level = 'brand' AND b.status = 'active' AND EXISTS (SELECT 1 FROM app.product_node v JOIN app.sku k ON k.variant_id = v.id WHERE v.parent_id = b.id)
            ORDER BY c.sort, s.sort, b.sort, b.id LIMIT $MAX_BRANDS""",
    ).map { rs, _ -> WideProduct(rs.getLong(1), rs.getString(2)) }.list()

    fun pace(h: Handle, ctx: ReportContext): ReportContext = ctx.withPace((ctx.readPace ?: error("no calendar"))(h))

    /**
     * `ob` = the outlets, `tg` = target of ONE outlet per route and block, `sl` = what an outlet bought per block. A block is a brand, or 0 = every brand that
     * passes [brandFilter] together.
     */
    fun cte(ctx: ReportContext, brandFilter: (String) -> String): String {
        val pace = ctx.pace ?: error("prepare was not run")
        // Dates and counts of our own calendar, no user text.
        val months = pace.months.joinToString(", ") { "(DATE '${it.first}', ${it.inRange}::numeric, ${it.inMonth}::numeric)" }
        fun blocks(col: String) = "CROSS JOIN LATERAL (VALUES (0::bigint), ($col)) AS u(k)"
        return """
            pace(month, days, of_days) AS (VALUES $months),
            ob AS (SELECT o.outlet_id, o.outlet_code, o.outlet_name, g.route_id, g.route_code, g.route_name, g.zone_id, g.zone_name, g.territory_id, g.territory_name,
                          count(*) OVER (PARTITION BY g.route_id) AS outlets
                     FROM dw.dim_outlet o JOIN dw.dim_geo g ON g.route_id = o.route_id
                    WHERE o.status = 'active' AND $VENDOR_CPR_ROUTE AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("g.route_id")}),
            rn AS (SELECT DISTINCT route_id, outlets FROM ob),
            tr AS (
              SELECT t.route_id, u.k, sum(t.qty_base * p.days / nullif(p.of_days, 0)) AS st, 0::numeric AS mt
                FROM app.route_monthly_target t JOIN pace p ON p.month = t.month JOIN rn ON rn.route_id = t.route_id
                JOIN app.sku s ON s.id = t.sku_id JOIN app.product_node v ON v.id = s.variant_id ${blocks("v.parent_id")} WHERE ${brandFilter("v.parent_id")} GROUP BY 1, 2
              UNION ALL
              SELECT b.route_id, u.k, 0, sum(b.memo_target * p.days / nullif(p.of_days, 0))
                FROM app.route_brand_kpi_target b JOIN pace p ON p.month = b.month JOIN rn ON rn.route_id = b.route_id ${blocks("b.brand_id")} WHERE ${brandFilter("b.brand_id")} GROUP BY 1, 2),
            tg AS (SELECT tr.route_id, tr.k, sum(tr.st) / rn.outlets AS st, least(sum(tr.mt) / rn.outlets, 1) AS mt FROM tr JOIN rn ON rn.route_id = tr.route_id GROUP BY tr.route_id, tr.k, rn.outlets),
            sl AS (SELECT l.outlet_id, u.k, sum(l.qty_base)::numeric AS q, count(DISTINCT l.memo_client_uuid)::numeric AS m
                     FROM dw.fact_memo_line l JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date
                     JOIN app.sku s ON s.id = l.sku_id JOIN app.product_node v ON v.id = s.variant_id ${blocks("v.parent_id")}
                    WHERE ${ctx.dateClause("m.business_date")} AND ${ctx.dateClause("l.business_date")} AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("m.route_id")} AND m.status = 'active' AND NOT l.voided
                      AND l.line_kind = 'sale' AND ${brandFilter("v.parent_id")} GROUP BY 1, 2)
        """.trimIndent()
    }

    private fun missed(name: String, change: (ReportQuery) -> ReportQuery) = WorkbookSheet("tso-sr-daily-missed", { ReportOutputs.SheetLayout(name.sheetName(), 0, 0) }, change)

    /** A sheet name has at most 31 characters and none of `[ ] : * ? / \`. */
    private fun String.sheetName() = replace(Regex("""[\[\]:*?/\\]"""), " ").replace(Regex(" +"), " ").take(31).trim()

    val workbook = WorkbookHandler(
        "tso-sr-daily-workbook", "TSO SR Daily Dashboard Report", "field_force", ROLES,
        listOf(
            WorkbookSheet("tso-sr-daily", { ReportOutputs.SheetLayout("Summary", 0, 0) }),
            missed("Cigarette Target Missed Outlets") { it.copy(product_type = "category", products = emptyList()) },
            missed("Total") { it.copy(product_type = null, products = emptyList()) },
        ),
        afterFirst = { h -> brands(h).map { b -> missed("${b.name} Target Missed Outlets") { it.copy(product_type = "brand", products = listOf(b.id)) } } },
    ) { from, _ -> "SR Daily Dashboard Report ($from).xlsx" }
}

/** `tso-sr-daily`: per territory the active outlets and, per brand and in total, the share that reached the sales and the memo target of the day (the Summary sheet). */
object TsoSrDailyReport : ReportHandler {
    override val roles = SrDaily.ROLES
    override val dynamicColumns: Boolean get() = true
    override val definition = definition(
        "tso-sr-daily", "TSO SR Daily Dashboard", "field_force", "territory x day",
        listOf(col("territory_code", "Territory Code", "string"), col("territory_name", "Territory Name", "string"), col("outlets", "Outlets", "integer")),
        listOf("period", "geo"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc")

    override fun check(ctx: ReportContext) = SrDaily.oneDay(ctx)
    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = SrDaily.pace(h, ctx.withWide(WideSet("brand", SrDaily.brands(h) + WideProduct(0, "Total"), emptyList())))

    override fun columns(ctx: ReportContext): List<ReportColumn> = definition.columns + (ctx.wide?.products ?: emptyList()).flatMap { p ->
        listOf(col(pKey(p, "sales"), "${p.name} Sales Target Achieved", "decimal", unit = "ratio"), col(pKey(p, "memo"), "${p.name} Memo Target Achieved", "decimal", unit = "ratio"))
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val products = (ctx.wide ?: error("prepare was not run")).products
        val shares = products.joinToString("") { p ->
            listOf("sales" to "s", "memo" to "m").joinToString("") { (name, c) -> ", round(coalesce(sum(hit.$c) FILTER (WHERE hit.k = ${p.id}), 0) / t.outlets, 4) AS ${pKey(p, name)}" }
        }
        return SqlSpec(
            """
            WITH ${SrDaily.cte(ctx) { "true" }},
            t AS (SELECT territory_id, territory_name, count(*)::numeric AS outlets FROM ob GROUP BY 1, 2),
            hit AS (SELECT ob.territory_id, tg.k, count(*) FILTER (WHERE tg.st > 0 AND sl.q >= tg.st) AS s, count(*) FILTER (WHERE tg.mt > 0 AND sl.m >= tg.mt) AS m
                      FROM sl JOIN ob ON ob.outlet_id = sl.outlet_id JOIN tg ON tg.route_id = ob.route_id AND tg.k = sl.k GROUP BY 1, 2)
            SELECT te.code AS territory_code, t.territory_name, t.outlets::bigint AS outlets$shares
              FROM t JOIN app.territory te ON te.id = t.territory_id LEFT JOIN hit ON hit.territory_id = t.territory_id
             GROUP BY te.code, t.territory_id, t.territory_name, t.outlets
            """.trimIndent(),
        )
    }
}

/** `tso-sr-daily-missed`: the outlets below their sales or memo target of the day, for one brand, for all cigarettes (`product_type` category) or for everything. */
object TsoSrDailyMissedReport : ReportHandler {
    override val roles = SrDaily.ROLES
    override val definition = definition(
        "tso-sr-daily-missed", "Target Missed Outlets", "field_force", "outlet x day",
        listOf(
            col("territory_code", "Territory Code", "string"), col("territory_name", "Territory Name", "string"), col("zone_name", "Zone", "string"), col("route_code", "Route Code", "string"),
            col("route_name", "Route", "string"), col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"), col("sales_target", "Sales Target", "decimal"),
            col("sales", "Sales Achievement", "decimal"), col("memo_target", "Memo Target", "decimal"), col("memos", "Memo Achievement", "integer"),
        ),
        listOf("period", "geo", "products"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc", "route_code" to "asc", "outlet_code" to "asc")

    override fun check(ctx: ReportContext) {
        SrDaily.oneDay(ctx)
        when (ctx.query.product_type) {
            "brand" -> if (ctx.query.products.size != 1) invalidQuery("products", "one_brand")
            null, "category" -> if (ctx.query.products.isNotEmpty()) invalidQuery("products", "not_supported")
            else -> invalidQuery("product_type", "invalid_value")
        }
    }

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = SrDaily.pace(h, ctx)

    override fun spec(ctx: ReportContext): SqlSpec {
        // One block: every line and target that passes the filter counts together.
        val filter: (String) -> String = when (ctx.query.product_type) {
            "brand" -> { c -> "$c = ${ctx.query.products.single()}" }
            "category" -> { c -> "$c IN (SELECT dp.brand_id FROM dw.dim_product dp WHERE dp.category_code = 'cigarette')" }
            else -> { _ -> "true" }
        }
        return SqlSpec(
            """
            WITH ${SrDaily.cte(ctx, filter)}
            SELECT te.code AS territory_code, ob.territory_name, ob.zone_name, ob.route_code, ob.route_name, ob.outlet_code, ob.outlet_name, round(tg.st, 2) AS sales_target,
                   coalesce(sl.q, 0) AS sales, round(tg.mt, 2) AS memo_target, coalesce(sl.m, 0)::bigint AS memos
              FROM ob JOIN tg ON tg.route_id = ob.route_id AND tg.k = 0 JOIN app.territory te ON te.id = ob.territory_id LEFT JOIN sl ON sl.outlet_id = ob.outlet_id AND sl.k = 0
             WHERE (tg.st > 0 AND coalesce(sl.q, 0) < tg.st) OR (tg.mt > 0 AND coalesce(sl.m, 0) < tg.mt)
            """.trimIndent(),
        )
    }
}
