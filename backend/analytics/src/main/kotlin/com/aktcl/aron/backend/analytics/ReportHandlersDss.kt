package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle

/**
 * `dss-by-route` (WEB-S-23 DSS Report, reconcile row 11, D-WEBPORTAL-15): the vendor's Daily Sales Summary as one row per route for the period (normally one date) with the
 * SR, the target outlets, the memos and one quantity column per product (SKU by default), then a total row for each outlet class and an overall Total row.
 *
 * - The route rows and the overall Total come from the route-day aggregates, which already carry the Web Entry under the overlap rule, so they include it.
 * - The outlet-class rows come from `dw.agg_daily_outlet_sku`, which only holds what an outlet sold (an app sale): a Web Entry has no outlet, so the class rows
 *   never include it and their sum can be below the Total by the Web Entry quantity. The class is the outlet's channel (GT, DCC, Astha, RCC, MT, HoReCa); the vendor's
 *   own class names were not seen. Memos are not given per class (a memo count of distinct memos cannot be added per SKU), so that cell is empty.
 * - `dss` (zone x period) stays as it is; this is the vendor layout. The vendor's Excel header was not seen: the labels here follow the report spec, not a sample.
 *
 * Quantities are base units. The route's cell is `route_code`; the caller opens `by-outlet` filtered to that route for the outlet-wise sales (the web links it).
 */
object DssByRouteReport : ReportHandler {
    override val roles = REPORT_ROLES - Role.BRAND
    override val dynamicColumns: Boolean get() = true
    override val defaultSort = listOf("sec_order" to "asc")
    override val definition = definition(
        "dss-by-route", "DSS by Route", "sales", "route x product", fixedColumns(),
        listOf("period", "geo", "category", "product_type", "products"), bn = "রুট অনুযায়ী ডিএসএস",
    )

    private fun fixedColumns() = listOf(
        col("section", "Section", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"), col("username", "Username", "string"),
        col("sr_name", "Sr_Name", "string", pii = true), col("target_outlets", "Target Outlets", "integer"), col("memos", "Memos", "integer"),
    )

    override fun prepare(h: Handle, ctx: ReportContext): ReportContext = ctx.withWide(resolveWide(h, ctx))

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val ws = ctx.wide ?: return definition.columns
        return fixedColumns() + ws.products.map { col(pKey(it, "std"), "${it.name} STD", "integer") }
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val ws = ctx.wide ?: error("prepare was not run")
        val std = ws.products.map { pKey(it, "std") }
        val pv = (listOf("f.route_id", "f.business_date") + productPivot(ws, "f", "k", "std", null)).joinToString(", ")
        val classPivot = productPivot(ws, "c", "k", "std", null).joinToString(", ")
        val routeSelect = listOf("1 AS sec_order", "'Route' AS section", "min(g.route_code) AS route_code", "min(g.route_name) AS route", "${srAgg("username")} AS username",
            "${srAgg("full_name")} AS sr_name", "coalesce(sum(a.target_outlets), 0)::bigint AS target_outlets", "coalesce(sum(a.active_memo_count), 0)::bigint AS memos") +
            std.map { "coalesce(sum(pv.$it), 0)::bigint AS $it" }
        val classSelect = listOf("2 AS sec_order", "'Outlet class' AS section", "NULL::text AS route_code", "'Total ' || cp.channel AS route", "NULL::text AS username", "NULL::text AS sr_name",
            "NULL::bigint AS target_outlets", "NULL::bigint AS memos") + std.map { "coalesce(cp.$it, 0)::bigint AS $it" }
        val totalSelect = listOf("3 AS sec_order", "'Total' AS section", "NULL::text AS route_code", "'Total' AS route", "NULL::text AS username", "NULL::text AS sr_name",
            "coalesce(sum(r.target_outlets), 0)::bigint AS target_outlets", "coalesce(sum(r.memos), 0)::bigint AS memos") + std.map { "coalesce(sum(r.$it), 0)::bigint AS $it" }
        val key = levelKey(ws.level, "p")
        val sql = """
            WITH base AS (${routeDayBase(ctx, false)}),
            ${categoryFacts(ctx, ws.level == "category")},
            f AS (${levelFacts(ws.level, ctx)}),
            pv AS MATERIALIZED (SELECT $pv FROM f GROUP BY f.route_id, f.business_date),
            rr AS (
              SELECT ${routeSelect.joinToString(", ")}
                FROM base b ${AsWasSql.geo("g", "b.route_id", "b.business_date", "JOIN", lo = ":from", hi = ":to")}
                $GEO_CODE_JOINS $SR_LATERAL
                LEFT JOIN dw.agg_daily_route a ON a.route_id = b.route_id AND a.business_date = b.business_date
                LEFT JOIN pv ON pv.route_id = b.route_id AND pv.business_date = b.business_date
               WHERE ${ctx.zoneClause("g.zone_id")}
               GROUP BY g.route_id),
            cf AS (
              SELECT coalesce(o.channel, '(none)') AS channel, $key AS k, sum(s.sold_qty_base) AS std
                FROM dw.agg_daily_outlet_sku s JOIN dw.dim_outlet o ON o.outlet_id = s.outlet_id JOIN dw.dim_geo gz ON gz.route_id = s.route_id JOIN dw.dim_product p ON p.sku_id = s.sku_id
               WHERE ${ctx.dateClause("s.business_date")} AND ${ctx.routeClause("s.route_id")} AND ${ctx.zoneClause("gz.zone_id")}
               GROUP BY 1, $key),
            cp AS (SELECT c.channel${if (classPivot.isEmpty()) "" else ", $classPivot"} FROM cf c GROUP BY c.channel)
            SELECT sec_order, section, route_code, route, username, sr_name, target_outlets, memos${std.joinToString("") { ", $it" }} FROM rr
            UNION ALL
            SELECT ${classSelect.joinToString(", ")} FROM cp
            UNION ALL
            SELECT ${totalSelect.joinToString(", ")} FROM rr r
        """.trimIndent()
        return SqlSpec(sql)   // the Total row is part of the rows (never summed again with the class rows)
    }
}
