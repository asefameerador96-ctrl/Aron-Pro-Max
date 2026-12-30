package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import org.jdbi.v3.core.Handle

/**
 * Wide reports (D-REPORTS-SALES-01): the sales reports of docs/reports/02, 03 and 07 have one column pair per product, so the column list is a
 * function of the run. The handler's `prepare` resolves the products once ([resolveWide]); `columns` and `spec` read them from the context.
 */
class WideProduct(val id: Long, val name: String, /** The category the product belongs to (its first SKU's), for the place of the category totals. */ val categoryId: Long = 0)

class WideCategory(val id: Long, val code: String, val name: String)

/** The products of a wide run at one [level] (category, segment, brand, variant or sku) and the categories they belong to, in the report's column order. */
class WideSet(val level: String, val products: List<WideProduct>, val categories: List<WideCategory>)

/** Most products one wide run may carry (two columns each): a bigger header is a different, narrower question. */
internal const val WIDE_MAX_PRODUCTS = 60

internal fun invalidQuery(field: String, why: String): Nothing =
    throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "invalid $field", errors = listOf(FieldError("body.$field", why)))

internal fun pKey(p: WideProduct, suffix: String) = "p${p.id}_$suffix"
internal fun cKey(c: WideCategory, suffix: String) = "c${c.id}_$suffix"

/** The `dw.dim_product` column of a product level. */
internal fun levelKey(level: String, alias: String): String = when (level) {
    "category" -> "$alias.category_id"
    "segment" -> "$alias.segment_id"
    "brand" -> "$alias.brand_id"
    "variant" -> "$alias.variant_id"
    else -> "$alias.sku_id"
}

private fun levelName(level: String, alias: String): String = when (level) {
    "category" -> "$alias.category_name"
    "segment" -> "$alias.segment_name"
    "brand" -> "$alias.brand_name"
    "variant" -> "$alias.variant_name"
    else -> "$alias.short_name"
}

/**
 * The products a wide run shows: the selected `products` of the chosen `product_type` level (default sku), else every product of the level inside
 * the selected `category` ids, else the whole level. Names are today's product tree; the figures under them are as was (the aggregates carry the
 * tree of their day). At most [WIDE_MAX_PRODUCTS].
 *
 * Column order (M-31, D-REPORTS-PARITY-05): the product master's, as the current portal prints it: category (Cigarette, Bidi, Lighter, Match), then the SKU's `Sort`
 * (`app.sku.sort`, read from the master itself so it cannot drift; 0 = not set), ties by the SKU id of the previous system (a numeric `app.sku.external_ref`), then
 * our id. A level above the SKU takes the position of its first SKU.
 *
 * `active_status` narrows the list as the current portal's Active Status does: only products with a SKU of that status today are shown (D-PORTAL-PARITY-05).
 * It never changes the figures under a product that is shown. [productStatus] false: the report uses the filter for its outlets (docs/reports/03).
 */
internal fun resolveWide(h: Handle, ctx: ReportContext, productStatus: Boolean = true): WideSet {
    val level = ctx.query.product_type ?: "sku"
    val (chosen, binds) = productClause(ctx, "p")
    val status = when (if (productStatus) ctx.query.active_status else "all") { "active" -> " AND EXISTS (SELECT 1 FROM app.sku a WHERE a.id = p.sku_id AND a.status = 'active')"; "inactive" -> " AND EXISTS (SELECT 1 FROM app.sku a WHERE a.id = p.sku_id AND a.status <> 'active')"; else -> "" }
    val prod = "($chosen)$status"
    fun <T> run(sql: String, map: (java.sql.ResultSet) -> T): List<T> {
        val q = h.createQuery(sql)
        binds.forEach { (k, v) -> if (v is Array<*>) q.bindArray(k, Long::class.javaObjectType, v.map { it as Long }) else q.bind(k, v) }
        return q.map { rs, _ -> map(rs) }.list()
    }
    val idCol = levelKey(level, "p")
    val products = run(
        "SELECT $idCol AS id, min(${levelName(level, "p")}) AS name, min(p.category_id) AS category_id FROM dw.dim_product p LEFT JOIN app.sku sk ON sk.id = p.sku_id WHERE $prod GROUP BY $idCol " +
            "ORDER BY min(CASE p.category_code WHEN 'cigarette' THEN 1 WHEN 'bidi' THEN 2 WHEN 'lighter' THEN 3 WHEN 'match' THEN 4 ELSE 5 END), " +
            "min(coalesce(nullif(sk.sort, 0), 2147483647)), min(CASE WHEN sk.external_ref ~ '^[0-9]{1,18}$' THEN sk.external_ref::bigint ELSE 9223372036854775807 END), min(p.sku_id), $idCol",
    ) { WideProduct(it.getLong("id"), it.getString("name"), it.getLong("category_id")) }
    if (products.size > WIDE_MAX_PRODUCTS) invalidQuery("products", "too_many")
    val categories = run(
        "SELECT p.category_id AS id, min(p.category_code) AS code, min(p.category_name) AS name FROM dw.dim_product p WHERE $prod GROUP BY p.category_id " +
            "ORDER BY CASE min(p.category_code) WHEN 'cigarette' THEN 1 WHEN 'bidi' THEN 2 WHEN 'lighter' THEN 3 WHEN 'match' THEN 4 ELSE 5 END, p.category_id",
    ) { WideCategory(it.getLong("id"), it.getString("code"), it.getString("name")) }
    return WideSet(level, products, categories)
}

/** One `sum(x.<value>) FILTER (WHERE x.<key> = <id>) AS <column>` per product and per requested value column; [std] and [memo] name the source columns (null = not wanted). */
internal fun productPivot(ws: WideSet, alias: String, keyCol: String, std: String?, memo: String?): List<String> =
    ws.products.flatMap { p ->
        listOfNotNull(
            std?.let { c -> "sum($alias.$c) FILTER (WHERE $alias.$keyCol = ${p.id}) AS ${pKey(p, "std")}" },
            memo?.let { c -> "sum($alias.$c) FILTER (WHERE $alias.$keyCol = ${p.id}) AS ${pKey(p, "memo")}" },
        )
    }

/** The same pivot over the categories of the set. */
internal fun categoryPivot(ws: WideSet, alias: String, keyCol: String, std: String?, memo: String?): List<String> =
    ws.categories.flatMap { c ->
        listOfNotNull(
            std?.let { x -> "sum($alias.$x) FILTER (WHERE $alias.$keyCol = ${c.id}) AS ${cKey(c, "std")}" },
            memo?.let { x -> "sum($alias.$x) FILTER (WHERE $alias.$keyCol = ${c.id}) AS ${cKey(c, "memo")}" },
        )
    }

/**
 * Per route-day and product-level node: quantity (`std`) and distinct memos (`memo`), from the route-day aggregates that already carry the Web Entry under the
 * overlap rule (`dw.agg_daily_route_sku|variant|brand|segment`). The category level has no aggregate: it is the CTE `cat` of [categoryFacts].
 * Columns: route_id, business_date, k (the node id), std, memo.
 */
internal fun levelFacts(level: String, ctx: ReportContext): String {
    val where = "${ctx.dateClause("s.business_date")} AND ${ctx.placeClause("s.route_id")}"
    return when (level) {
        "category" -> "SELECT route_id, business_date, cat AS k, std, memo FROM cat"
        "sku" -> "SELECT s.route_id, s.business_date, s.sku_id AS k, s.sold_qty_base AS std, s.memo_count AS memo FROM dw.agg_daily_route_sku s WHERE $where"
        "variant" -> "SELECT s.route_id, s.business_date, s.variant_id AS k, s.sold_qty_base AS std, s.memo_count AS memo FROM dw.agg_daily_route_variant s WHERE $where"
        "segment" -> "SELECT s.route_id, s.business_date, s.segment_id AS k, s.sold_qty_base AS std, s.memo_count AS memo FROM dw.agg_daily_route_segment s WHERE $where"
        else -> "SELECT s.route_id, s.business_date, s.brand_id AS k, s.sold_qty_base AS std, s.memo_count AS memo FROM dw.agg_daily_route_brand s WHERE $where"
    }
}

/**
 * CTE `wday`: the route-days of the run that have a live Web Entry. The figures of a Web Entry are looked up for these days only ([webSkus]): asked for the whole period, the view
 * `dw.v_route_day_sku_sales` first adds up every memo line of it, to find the few lines an entry has.
 */
internal fun webDays(ctx: ReportContext): String =
    "wday AS MATERIALIZED (SELECT DISTINCT e.route_id, e.business_date FROM app.web_entry_route_day e " +
        "WHERE ${ctx.dateClause("e.business_date")} AND ${ctx.placeClause("e.route_id")} AND e.replaced_at IS NULL AND e.voided_at IS NULL)"

/** The SKUs a Web Entry counts for (alone or in place of the app's sales) on the days of `wday`: route_id, business_date, sku_id and [cols] of the view `v`. OFFSET 0 keeps the lookup a step per day; merged into the join, the view added up every memo line there is (minutes with months of sales). */
internal fun webSkus(ctx: ReportContext, cols: String): String =
    "SELECT v.route_id, v.business_date, v.sku_id, $cols FROM wday d JOIN LATERAL (SELECT * FROM dw.v_route_day_sku_sales x WHERE x.route_id = d.route_id AND x.business_date = d.business_date OFFSET 0) v ON true " +
        "WHERE ${ctx.zoneClause("v.zone_id")} AND v.source IN ('web', 'web_replaces_app')"

/**
 * The CTE chain `wday, csold, wsk, capp, cweb, cm, cat` (route_id, business_date, cat, std, memo) of the category level: quantity from the SKU aggregate (effective,
 * Web Entry included); distinct memos with a sale line of the category from the daily table (V0429), or on a day with a Web Entry from the memo-line facts of the SKUs it does not replace, and for the SKUs it
 * does the "Total [Category] Memo" the TSO typed on the entry (app.web_entry_category_memo, D-WEBPORTAL-13), or, for an entry saved before that field existed, the largest memo count
 * a counted web line of the category names (the earlier lower bound), the greater of the two sources, never their sum. [needed] false gives an empty `cat` so no memo line is read.
 */
internal fun categoryFacts(ctx: ReportContext, needed: Boolean): String {
    if (!needed) return "cat AS (SELECT NULL::bigint AS route_id, NULL::date AS business_date, NULL::bigint AS cat, 0::bigint AS std, 0::bigint AS memo WHERE false)"
    return """
        csold AS (SELECT s.route_id, s.business_date, p.category_id AS cat, sum(s.sold_qty_base) AS std
                    FROM dw.agg_daily_route_sku s JOIN dw.dim_product p ON p.sku_id = s.sku_id
                   WHERE ${ctx.dateClause("s.business_date")} AND ${ctx.placeClause("s.route_id")} GROUP BY 1, 2, 3),
        ${webDays(ctx)},
        wsk AS (${webSkus(ctx, "v.memo_count")}),
        capp AS (SELECT c.route_id, c.business_date, c.category_id AS cat, c.memo_count AS n FROM dw.agg_daily_route_category c
                  WHERE ${ctx.dateClause("c.business_date")} AND ${ctx.placeClause("c.route_id")}
                    AND NOT EXISTS (SELECT 1 FROM wday d WHERE d.route_id = c.route_id AND d.business_date = c.business_date)
                 UNION ALL
                 SELECT l.route_id, l.business_date, p.category_id AS cat, count(DISTINCT l.memo_client_uuid) AS n
                   FROM wday d JOIN dw.fact_memo_line l ON l.route_id = d.route_id AND l.business_date = d.business_date
                   JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date
                   JOIN dw.dim_product p ON p.sku_id = l.sku_id
                   LEFT JOIN wsk ON wsk.route_id = l.route_id AND wsk.business_date = l.business_date AND wsk.sku_id = l.sku_id
                  WHERE ${ctx.dateClause("l.business_date")} AND ${ctx.dateClause("m.business_date")} AND ${ctx.zoneClause("m.zone_id")} AND ${ctx.routeClause("l.route_id")}
                    AND m.status = 'active' AND m.line_count > 0 AND NOT l.voided AND l.line_kind = 'sale' AND wsk.sku_id IS NULL
                  GROUP BY 1, 2, 3),
        cwl AS (SELECT w.route_id, w.business_date, p.category_id AS cat, p.category_code, max(w.memo_count) AS n FROM wsk w JOIN dw.dim_product p ON p.sku_id = w.sku_id GROUP BY 1, 2, 3, 4),
        cweb AS (SELECT l.route_id, l.business_date, l.cat,
                        coalesce((SELECT cm.memo_count FROM app.web_entry_category_memo cm JOIN app.web_entry_route_day we ON we.client_uuid = cm.entry_client_uuid
                                   WHERE cm.route_id = l.route_id AND cm.business_date = l.business_date AND cm.category_code = l.category_code
                                     AND cm.voided_at IS NULL AND we.replaced_at IS NULL AND we.voided_at IS NULL), l.n) AS n
                   FROM cwl l),
        cm AS (SELECT coalesce(a.route_id, w.route_id) AS route_id, coalesce(a.business_date, w.business_date) AS business_date, coalesce(a.cat, w.cat) AS cat,
                      greatest(coalesce(a.n, 0), coalesce(w.n, 0)) AS memo
                 FROM capp a FULL JOIN cweb w ON w.route_id = a.route_id AND w.business_date = a.business_date AND w.cat = a.cat),
        cat AS MATERIALIZED (SELECT coalesce(s.route_id, m.route_id) AS route_id, coalesce(s.business_date, m.business_date) AS business_date, coalesce(s.cat, m.cat) AS cat,
                       coalesce(s.std, 0) AS std, coalesce(m.memo, 0) AS memo
                  FROM csold s FULL JOIN cm m ON m.route_id = s.route_id AND m.business_date = s.business_date AND m.cat = s.cat)
    """.trimIndent()
}

/** The geography levels of a location filter, shallowest first. */
internal val GEO_LEVELS = listOf("wing", "division", "territory", "zone", "route")

internal fun geoLevel(ctx: ReportContext, allowed: List<String> = GEO_LEVELS): String {
    val l = ctx.query.location ?: "route"
    if (l !in allowed) invalidQuery("location", "invalid_value")
    return l
}

/** The `LEFT JOIN`s of the current names and codes of the as-was nodes (alias g, from [AsWasSql.geo]). */
internal const val GEO_CODE_JOINS =
    "LEFT JOIN app.wing wg ON wg.id = g.wing_id LEFT JOIN app.division dv ON dv.id = g.division_id LEFT JOIN app.territory tr ON tr.id = g.territory_id " +
        "LEFT JOIN app.house hs ON hs.id = g.house_id LEFT JOIN app.zone zn ON zn.id = g.zone_id"

/**
 * The SR assigned to the route on the date of the base row `b` (alias sr: username, full_name): the route-day's assigned user, else the primary assignment valid
 * that day (history, not today's assignment); no SR leaves them null.
 */
internal const val SR_LATERAL =
    "LEFT JOIN LATERAL (SELECT u.username, u.full_name FROM app.app_user u WHERE u.id = coalesce(" +
        "(SELECT rd.assigned_user_id FROM app.route_day rd WHERE rd.route_id = b.route_id AND rd.business_date = b.business_date), " +
        "(SELECT ra.user_id FROM app.route_assignment ra WHERE ra.route_id = b.route_id AND ra.kind = 'primary' AND ra.valid_from <= b.business_date " +
        "AND (ra.valid_to IS NULL OR ra.valid_to > b.business_date) LIMIT 1))) sr ON true"

/** The SR of the last day of a group (a period total names the SR who ended it). */
internal fun srAgg(col: String) = "(array_agg(sr.$col ORDER BY b.business_date DESC) FILTER (WHERE sr.$col IS NOT NULL))[1]"

/**
 * Route-days the report reads. By day: every route x every calendar day of the period, so a day with no sale is a row of zeros (Fridays too), narrowed to routes
 * that are or were in the caller's zones; otherwise the route-days the aggregates hold (planned or sold).
 */
internal fun routeDayBase(ctx: ReportContext, byDay: Boolean): String =
    if (byDay)
        "SELECT g0.route_id, CAST(:from AS date) + gs.n AS business_date FROM dw.dim_geo g0 " +
            "CROSS JOIN generate_series(0, CAST(:to AS date) - CAST(:from AS date)) AS gs(n) " +
            "WHERE ${ctx.routeClause("g0.route_id")} AND (${ctx.zoneClause("g0.zone_id")} OR EXISTS (SELECT 1 FROM app.route_zone_history zh WHERE zh.route_id = g0.route_id " +
            "AND ${ctx.zoneClause("zh.zone_id")} AND daterange(zh.valid_from, zh.valid_to, '[)') && daterange(CAST(:from AS date), CAST(:to AS date), '[]')))"
    else
        "SELECT a.route_id, a.business_date FROM dw.agg_daily_route a WHERE ${ctx.dateClause("a.business_date")} AND ${ctx.placeClause("a.route_id")}"
