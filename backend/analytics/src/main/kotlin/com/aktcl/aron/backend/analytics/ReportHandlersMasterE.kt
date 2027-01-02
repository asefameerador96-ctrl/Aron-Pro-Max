package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle

/**
 * Report handlers, batch E (lane reports-master, D-OWNER-GAPS-01; specs docs/reports/09-promotion.md and 08-astha-outlet.md).
 */

/**
 * `promotion` (docs/reports/09-promotion.md): the cashback and the free items given, one row per date, route, promotion and discount type, in the column order of the
 * vendor report (Date, geography down to the route, Brand = the promotion name, Discount_Type, Volume, Value), plus a trailing `category` so a download of all four
 * categories never merges two of them (a per-category download is the `category` filter). Rows exist only where an offer was given. The figures and the rules for
 * discount type, category, cross-SKU free goods, entire-memo and stacked offers are in [PromotionSpecSql]; money is integer milli-taka, Volume is in base units.
 *
 * Scope is the memo's frozen zone and route under the caller's reach. A BRAND user (the only level that reads by product) is cut to the brands of its LIVE
 * `app.user_brand_scope` rows (not the token), and no row at all when it has none; an entire-memo row names no brand, so a BRAND user never sees it.
 * The export is streamed row by row by the engine (xlsx above the sync limit is a job); the engine's `cfg.ops.report_export_max_rows` (default 200,000) bounds one
 * file, so a fleet-size month is exported per category and per zone range.
 *
 * Lane promo-engine-2 (contract 1.59.0, D-PROMO2-07):
 *  - Brand is the display name of the offer's group (`app.offer_group`, named on the Promotion Portal) when the group has one, else the offer title as before.
 *  - `promotion` keeps one offer (the vendor's single-select Promotion filter).
 *  - THE VENDOR LAYOUT: with `location` (wing, division, territory, house or route: the vendor's Location Type) the rows are grouped the way the vendor's Promotion
 *    Report is: Date (only with `date_grouping` day, "By Date"; `total` drops it), <Location>_Code, <Location>, Brand, Discount_Type, Volume, Value, Sales_Volume.
 *    Sales_Volume is the bought quantity the offers were measured on, taken once per memo, offer and line. The xlsx of that layout is the vendor's sheet: named
 *    "Promotion report", the title "Promotion Report ( from to to )" merged over B2:F3, the header on row 6 from column B, and the vendor's file name.
 */
object PromotionSpecReport : ReportHandler {
    /** The SQL cuts every row to `app.user_brand_scope` of a BRAND caller, so this is the one report (and export) that role may run (owner ruling 2026-12-04 s3). */
    override val brandCut: Boolean get() = true
    override val definition = definition(
        "promotion", "Promotion", "sales", "date x route x promotion x discount type",
        listOf(
            col("business_date", "Date", "date"), col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division_Code", "string"), col("division", "Division", "string"),
            col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("house_code", "House_Code", "string"), col("house", "House", "string"),
            col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
            col("brand", "Brand", "string"), col("discount_type", "Discount_Type", "string"), col("volume", "Volume", "integer", unit = "base"), col("value_mtk", "Value", "mtk", unit = "mtk"),
            col("category", "Category", "string"),
        ),
        listOf("period", "date_grouping", "location", "geo", "category", "promotion"),
    )

    private val vendorLocations = mapOf("wing" to "Wing", "division" to "Division", "territory" to "Territory", "house" to "House", "route" to "Route")
    private fun vendorLocation(ctx: ReportContext): String? = ctx.query.location?.let { vendorLocations[it] }
    private fun byDate(ctx: ReportContext) = ctx.query.date_grouping == "day"

    override val dynamicColumns: Boolean get() = true

    override fun check(ctx: ReportContext) {
        if (ctx.query.location == null) return
        if (vendorLocation(ctx) == null) throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "location must be wing, division, territory, house or route", errors = listOf(FieldError("body.location", "not_supported")))
        if (ctx.query.date_grouping !in setOf("total", "day")) throw ApiProblem(ProblemCode.ERR_REPORT_INVALID_QUERY, "date_grouping must be total or day", errors = listOf(FieldError("body.date_grouping", "not_supported")))
    }

    override fun columns(ctx: ReportContext): List<ReportColumn> {
        val loc = vendorLocation(ctx) ?: return definition.columns
        return listOfNotNull(
            if (byDate(ctx)) col("business_date", "Date", "date") else null,
            col("location_code", "${loc}_Code", "string"), col("location", loc, "string"), col("brand", "Brand", "string"), col("discount_type", "Discount_Type", "string"),
            col("volume", "Volume", "integer", unit = "base"), col("value_mtk", "Value", "mtk", unit = "mtk"), col("sales_volume", "Sales_Volume", "integer", unit = "base"),
        )
    }

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? {
        val loc = vendorLocation(ctx) ?: return null
        val category = ctx.query.category.singleOrNull()?.let { id ->
            h.createQuery("SELECT name FROM app.product_node WHERE id = :id AND level = 'category'").bind("id", id).mapTo(String::class.java).findOne().orElse(null)
        }?.replace(Regex("[^A-Za-z0-9]+"), "-")?.trim('-')?.takeIf { it.isNotEmpty() } ?: "All"
        val grouping = if (byDate(ctx)) "date" else "total"
        return ReportOutputs.XlsxLayout(
            sheet = "Promotion report", title = "Promotion Report ( ${ctx.from} to ${ctx.to} )", headerRow = 5, firstCol = 1,
            fileName = "Promotion-report-by-$category-by-${loc.lowercase()}-by-$grouping-(${ctx.from}-to-${ctx.to}).xlsx", body = true,
        )
    }

    private fun vendorSpec(ctx: ReportContext, loc: String, scope: String, where: String, binds: Map<String, Any?>): SqlSpec {
        val (code, name) = when (loc) {
            "Wing" -> "w.code" to "w.name"
            "Division" -> "dv.code" to "dv.name"
            "Territory" -> "t.code" to "t.name"
            "House" -> "h.code" to "h.name"
            else -> "r.code" to "r.name"
        }
        val date = if (byDate(ctx)) "business_date, " else ""
        return SqlSpec(
            """
            WITH ${PromotionSpecSql.prCte(scope, category = ctx.query.category.isNotEmpty())},
            per AS (
              SELECT pr.business_date, coalesce($code, '') AS location_code, coalesce($name, '') AS location, coalesce(g.name_en, o.title_en, 'Offer ' || pr.offer_id) AS brand, pr.discount_type,
                     pr.memo_id, pr.offer_id, coalesce(pr.line_no, 0) AS ln,
                     coalesce(sum(pr.qty_base) FILTER (WHERE pr.kind = 'free_goods'), 0) AS vol, coalesce(sum(pr.value_mtk) FILTER (WHERE pr.kind = 'offer'), 0) AS val,
                     coalesce(max(pr.basis_qty_base), 0) AS basis
                FROM pr
                LEFT JOIN app.zone z ON z.id = pr.zone_id LEFT JOIN app.house h ON h.id = z.house_id
                LEFT JOIN app.territory t ON t.id = pr.territory_id LEFT JOIN app.division dv ON dv.id = pr.division_id LEFT JOIN app.wing w ON w.id = pr.wing_id
                LEFT JOIN app.route r ON r.id = pr.route_id LEFT JOIN dw.v_offer o ON o.offer_id = pr.offer_id LEFT JOIN app.offer_group g ON g.group_code = o.group_code
               WHERE $where
               GROUP BY pr.business_date, $code, $name, g.name_en, o.title_en, pr.discount_type, pr.memo_id, pr.offer_id, coalesce(pr.line_no, 0)
            )
            SELECT ${date}location_code, location, brand, discount_type, sum(vol)::bigint AS volume, sum(val)::bigint AS value_mtk, sum(basis)::bigint AS sales_volume
              FROM per
             GROUP BY ${date}location_code, location, brand, discount_type
            HAVING sum(vol) > 0 OR sum(val) > 0
            """,
            binds, totalColumns = listOf("value_mtk"),
        )
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val binds = mutableMapOf<String, Any?>()
        val brandCut = if (ctx.principal.role == Role.BRAND) {
            binds["brand_uid"] = ctx.principal.userId
            " AND v.brand_id IN (SELECT b.brand_id FROM app.user_brand_scope b WHERE b.user_id = :brand_uid)"
        } else ""
        val scope = "${ctx.dateClause("v.business_date")} AND ${ctx.zoneClause("v.zone_id")} AND ${ctx.routeClause("coalesce(v.route_id, -1)")}$brandCut"
        val cat = (if (ctx.query.category.isNotEmpty()) { binds["cats"] = ctx.query.category.toTypedArray(); "pr.category_id = ANY(:cats)" } else "true") +
            (ctx.query.promotion?.let { binds["promo"] = it; " AND pr.offer_id = :promo" } ?: "")
        vendorLocation(ctx)?.let { return vendorSpec(ctx, it, scope, cat, binds) }
        return SqlSpec(
            """
            WITH ${PromotionSpecSql.prCte(scope)}
            SELECT pr.business_date, w.code AS wing_code, w.name AS wing, dv.code AS division_code, dv.name AS division, t.code AS territory_code, t.name AS territory,
                   h.code AS house_code, h.name AS house, z.code AS zone_code, z.name AS zone, r.code AS route_code, r.name AS route,
                   coalesce(g.name_en, o.title_en, 'Offer ' || pr.offer_id) AS brand, pr.discount_type,
                   coalesce(sum(pr.qty_base) FILTER (WHERE pr.kind = 'free_goods'), 0)::bigint AS volume,
                   coalesce(sum(pr.value_mtk) FILTER (WHERE pr.kind = 'offer'), 0)::bigint AS value_mtk,
                   coalesce(pr.category_code, '') AS category
              FROM pr
              LEFT JOIN app.zone z ON z.id = pr.zone_id LEFT JOIN app.house h ON h.id = z.house_id
              LEFT JOIN app.territory t ON t.id = pr.territory_id LEFT JOIN app.division dv ON dv.id = pr.division_id LEFT JOIN app.wing w ON w.id = pr.wing_id
              LEFT JOIN app.route r ON r.id = pr.route_id LEFT JOIN dw.v_offer o ON o.offer_id = pr.offer_id LEFT JOIN app.offer_group g ON g.group_code = o.group_code
             WHERE $cat
             GROUP BY pr.business_date, w.code, w.name, dv.code, dv.name, t.code, t.name, h.code, h.name, z.code, z.name, r.code, r.name, pr.route_id, pr.offer_id, o.title_en, g.name_en, pr.discount_type, pr.category_code
            HAVING coalesce(sum(pr.qty_base) FILTER (WHERE pr.kind = 'free_goods'), 0) > 0 OR coalesce(sum(pr.value_mtk) FILTER (WHERE pr.kind = 'offer'), 0) > 0
            """,
            binds, totalColumns = listOf("value_mtk"),
        )
    }
}

/**
 * `astha` (docs/reports/08-astha-outlet.md, "Outlet wise Total Sales & Memo Target vs Actual Sales & Memo, only cigarette"): one row per Astha outlet that has a target
 * in the months of the period, in the vendor's column order: the outlet's route and tier, then Sales Volume, Sales Value and Memo each as Total Target, Till Date,
 * Achievement % and Remaining. The period is the quarter (or months) asked for: the targets of every month the period touches are summed, the till-date figures
 * count the memos of the period's own days (from to to), so a quarter view is `from` the first to `to` the last day of the quarter.
 *
 *  - Volume target: the sum of the outlet's brand targets (`std_target` of rows with a brand); in a month without any brand row the All Brand row's `std_target`
 *    is the target for all cigarettes (D-ASTHA-LIST-02); Memo target: the outlet's all-brand memo row (the memo target is per
 *    outlet, never per brand); Value target: the sum of every row's `value_target_mtk`.
 *  - Till Date Volume: cigarette sale-line quantity (base units, sticks) of the outlet's ACTIVE (latest version) memos, whoever made them. Till Date Memo: the distinct
 *    such memos that contain a cigarette line. Till Date Value: the cigarette sale lines' gross at the price of the sale, as the previous system counts it (checked on a
 *    quarter of one wing: every shop with the same volume has the same value). With `cfg.kpi.value_net_of_discount` on it is that LESS the offers priced on those lines,
 *    which is what the SR's device showed at the sale; the KPI and programme figures follow the same switch. A memo-level (Entire Memo) offer (no line, no SKU) is put on the memo's cigarette lines: all of it for a
 *    cigarette-only memo, pro rata by gross (cigarette gross over the gross of all the memo's sale lines) for a mixed memo, so the device's total is matched.
 *  - Achievement % = Till Date / Total Target x 100 (null when the target is 0); Remaining = max(Target - Till Date, 0).
 *  - From Q4 2026 the volume target is by brand: `brands_with_target` and `brands_reached` (the brand's till-date quantity at least its brand target) are the per-outlet
 *    counts of that rule; the per-brand reach list (outlets reached per brand) is not built here.
 *  - The tier is the outlet's sub-channel today (the target upload stores no tier of its own); the phone is a personal column.
 * Not for BRAND (a total-cigarette figure would carry other brands) nor for SR, AMO and SUPPORT.
 */
object AsthaOutletReport : ReportHandler {
    override val roles = REPORT_ROLES - Role.BRAND
    /** Mobile No keeps the vendor's place and is empty without the reveal. */
    override val maskedColumnsStay get() = true
    override val pageSales = PageSales(
        "outlet_code",
        setOf(
            "volume_till_date", "volume_achievement_pct", "volume_remaining", "value_till_date_mtk", "value_achievement_pct", "value_remaining_mtk",
            "memo_till_date", "memo_achievement_pct", "memo_remaining", "brands_reached",
        ),
    )
    override val definition = definition(
        "astha", "Astha Outlet", "outlet", "outlet",
        listOf(
            col("sl", "SL", "integer"), col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"),
            col("zone", "Zone", "string"), col("route_code", "Route Code", "string"), col("route", "Route", "string"), col("route_frequency", "Route Frequency", "integer", unit = "per week"),
            col("outlet_name", "Astha Outlet Name", "string"), col("outlet_code", "Outlet Code", "string"), col("mobile_no", "Mobile No", "string", pii = true), col("astha_category", "Astha Category", "string"),
            col("volume_target", "Volume: Total Target", "decimal", unit = "stick"), col("volume_till_date", "Volume: Till Date Volume", "integer", unit = "stick"),
            col("volume_achievement_pct", "Volume: Achievement %", "pct", unit = "%"), col("volume_remaining", "Volume: Remaining Volume", "decimal", unit = "stick"),
            col("value_target_mtk", "Value: Total Target", "mtk", unit = "mtk"), col("value_till_date_mtk", "Value: Till Date Value", "mtk", unit = "mtk"),
            col("value_achievement_pct", "Value: Achievement %", "pct", unit = "%"), col("value_remaining_mtk", "Value: Remaining Value", "mtk", unit = "mtk"),
            col("memo_target", "Memo: Total Target", "integer"), col("memo_till_date", "Memo: Till Date Memo", "integer"),
            col("memo_achievement_pct", "Memo: Achievement %", "pct", unit = "%"), col("memo_remaining", "Memo: Remaining Memo", "integer"),
            col("brands_with_target", "Brands with a target", "integer"), col("brands_reached", "Brands reached", "integer"),
        ),
        listOf("period", "geo"),
    )

    /**
     * The vendor's sheet (docs/reports/08): `All_Cigarette`, the title over E2:J3 and three heading rows from row 7: Sales over Volume and Value, then Memo. Our two brand
     * counts follow the vendor's columns; Mobile No keeps its place and is empty for a caller without the reveal.
     */
    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout {
        val cols = definition.columns
        val at = { prefix: String -> cols.withIndex().filter { it.value.key.startsWith(prefix) }.map { it.index } }
        val heads = ArrayList<ReportOutputs.Span>()
        cols.forEachIndexed { i, c ->
            if (c.label_en.contains(": ")) heads += ReportOutputs.Span(8, i, 8, i, c.label_en.substringAfter(": ")) else heads += ReportOutputs.Span(6, i, 8, i, c.label_en)
        }
        val vol = at("volume_"); val value = at("value_"); val memo = at("memo_")
        heads += ReportOutputs.Span(6, vol.first(), 6, value.last(), "Sales"); heads += ReportOutputs.Span(7, vol.first(), 7, vol.last(), "Volume")
        heads += ReportOutputs.Span(7, value.first(), 7, value.last(), "Value"); heads += ReportOutputs.Span(6, memo.first(), 7, memo.last(), "Memo")
        val q = (ctx.from.monthValue - 1) / 3 + 1
        val quarter = listOf("Jan-Mar", "Apr-Jun", "Jul-Sep", "Oct-Dec")[q - 1]
        return ReportOutputs.XlsxLayout(
            "All_Cigarette", "Outlet wise Total Sales & Memo Target vs Actual Sales & Memo (Only Cigarette)", 6, 0,
            "All Cigarette Astha Report-(${ctx.from.year} Q-$q ($quarter)).xlsx", ReportOutputs.Span(1, 4, 2, 9), 3, heads, body = true,
        )
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val months = "t.outlet_id IS NOT NULL AND t.month BETWEEN (CAST(:from AS date) - (extract(day FROM CAST(:from AS date))::int - 1)) AND CAST(:to AS date)"
        // The value is the list-price value of the sales, as in the previous system; the switch of the programme and KPI figures takes the offers off (D-MONEY-05, D-ASTHA-VALUE-01).
        val net = ctx.settings.valueNetOfDiscount
        val value = if (net) "l.gross_mtk - coalesce(d.v, 0) - coalesce(mo.v::numeric * l.gross_mtk / nullif(mt.gross, 0), 0)" else "l.gross_mtk"
        val offerJoins = if (!net) "" else """
                LEFT JOIN pr d ON d.memo_client_uuid = l.memo_client_uuid AND d.business_date = l.business_date AND d.line_no = l.line_no
                LEFT JOIN pr mo ON mo.memo_client_uuid = l.memo_client_uuid AND mo.business_date = l.business_date AND mo.line_no IS NULL
                LEFT JOIN mt ON mt.memo_client_uuid = l.memo_client_uuid AND mt.business_date = l.business_date"""
        val offers = if (!net) "" else """pr AS MATERIALIZED (
              SELECT pp.memo_client_uuid, pp.business_date, pp.line_no, sum(pp.value_mtk) AS v
                FROM dw.v_memo_promotion pp JOIN me ON me.memo_client_uuid = pp.memo_client_uuid AND me.business_date = pp.business_date
               WHERE pp.is_effective AND pp.kind = 'offer' AND (pp.line_no IS NOT NULL OR pp.sku_id IS NULL) AND ${ctx.dateClause("pp.business_date")} GROUP BY 1, 2, 3),
            mt AS (SELECT x.memo_client_uuid, x.business_date, sum(x.gross_mtk)::numeric AS gross FROM sl x
                    WHERE x.memo_client_uuid IN (SELECT pr.memo_client_uuid FROM pr WHERE pr.line_no IS NULL) GROUP BY 1, 2),
            """
        return SqlSpec(
            """
            WITH tg0 AS (
              SELECT t.outlet_id, sum(t.std_target) FILTER (WHERE t.brand_id IS NOT NULL OR NOT t.by_brand) AS vol_target, sum(t.value_target_mtk)::bigint AS val_target,
                     coalesce(sum(t.memo_target) FILTER (WHERE t.brand_id IS NULL), 0)::bigint AS memo_target,
                     (array_agg(t.route_id ORDER BY t.month DESC, t.id DESC))[1] AS route_id
                FROM (SELECT t.*, bool_or(t.brand_id IS NOT NULL) OVER (PARTITION BY t.outlet_id, t.month) AS by_brand FROM app.astha_target t WHERE $months) t GROUP BY t.outlet_id),
            -- The caller's area first: a quarter of the whole country is tens of millions of lines, and the shops of one area are found through their own memos.
            tg AS MATERIALIZED (SELECT x.* FROM tg0 x JOIN app.route r0 ON r0.id = x.route_id WHERE ${ctx.zoneClause("r0.zone_id")} AND ${ctx.routeClause("r0.id")}),
            -- A page on the screen reads the sales of its own shops only (`pageSales`); an export reads them all.
            me AS MATERIALIZED (SELECT m.memo_client_uuid, m.business_date FROM tg JOIN app.outlet po ON po.id = tg.outlet_id AND ${ctx.pageClause("po.code")}
                                  JOIN dw.v_memo m ON m.outlet_id = tg.outlet_id AND ${ctx.dateClause("m.business_date")}),
            sl AS MATERIALIZED (
              SELECT l.outlet_id, l.memo_client_uuid, l.business_date, l.line_no, l.sku_id, l.qty_base, l.gross_mtk
                FROM me JOIN dw.v_memo_line l ON l.memo_client_uuid = me.memo_client_uuid AND l.business_date = me.business_date
               WHERE l.is_effective AND l.line_kind = 'sale' AND ${ctx.dateClause("l.business_date")}),
            ${offers}ln AS (
              SELECT l.outlet_id, l.memo_client_uuid, p.brand_id, l.qty_base, $value AS net_mtk
                FROM sl l
                JOIN dw.v_dim_product p ON p.sku_id = l.sku_id AND p.category_code = 'cigarette'$offerJoins),
            act AS (SELECT outlet_id, sum(qty_base)::bigint AS vol, sum(net_mtk)::bigint AS val, count(DISTINCT memo_client_uuid)::bigint AS memos FROM ln GROUP BY outlet_id),
            br AS (SELECT outlet_id, brand_id, sum(qty_base) AS q FROM ln GROUP BY outlet_id, brand_id),
            brt AS (SELECT t.outlet_id, t.brand_id, sum(t.std_target) AS tq FROM app.astha_target t WHERE $months AND t.brand_id IS NOT NULL GROUP BY t.outlet_id, t.brand_id),
            reach AS (SELECT brt.outlet_id, (count(*) FILTER (WHERE brt.tq > 0))::int AS with_target, (count(*) FILTER (WHERE brt.tq > 0 AND coalesce(br.q, 0) >= brt.tq))::int AS reached
                        FROM brt LEFT JOIN br ON br.outlet_id = brt.outlet_id AND br.brand_id = brt.brand_id GROUP BY brt.outlet_id)
            SELECT (row_number() OVER (ORDER BY t.code, r.code, o.code))::int AS sl, w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, z.name AS zone,
                   r.code AS route_code, r.name AS route, CASE r.visit_kind WHEN 'daily' THEN 6 WHEN '3f' THEN 3 WHEN '2f' THEN 2 END AS route_frequency,
                   o.name AS outlet_name, o.code AS outlet_code, o.contact_number AS mobile_no, sc.name AS astha_category,
                   coalesce(tg.vol_target, 0) AS volume_target, coalesce(act.vol, 0)::bigint AS volume_till_date,
                   round(100::numeric * coalesce(act.vol, 0) / nullif(tg.vol_target, 0), 2) AS volume_achievement_pct, greatest(coalesce(tg.vol_target, 0) - coalesce(act.vol, 0), 0) AS volume_remaining,
                   coalesce(tg.val_target, 0) AS value_target_mtk, coalesce(act.val, 0)::bigint AS value_till_date_mtk,
                   round(100::numeric * coalesce(act.val, 0) / nullif(tg.val_target, 0), 2) AS value_achievement_pct, greatest(coalesce(tg.val_target, 0) - coalesce(act.val, 0), 0)::bigint AS value_remaining_mtk,
                   tg.memo_target::int AS memo_target, coalesce(act.memos, 0)::int AS memo_till_date,
                   round(100::numeric * coalesce(act.memos, 0) / nullif(tg.memo_target, 0), 2) AS memo_achievement_pct, greatest(tg.memo_target - coalesce(act.memos, 0), 0)::int AS memo_remaining,
                   coalesce(reach.with_target, 0) AS brands_with_target, coalesce(reach.reached, 0) AS brands_reached
              FROM tg JOIN app.outlet o ON o.id = tg.outlet_id JOIN app.route r ON r.id = tg.route_id JOIN app.zone z ON z.id = r.zone_id
              JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id JOIN app.wing w ON w.id = dv.wing_id
              LEFT JOIN app.sub_channel sc ON sc.id = o.sub_channel_id LEFT JOIN act ON act.outlet_id = tg.outlet_id LEFT JOIN reach ON reach.outlet_id = tg.outlet_id
             WHERE ${ctx.zoneClause("r.zone_id")} AND ${ctx.routeClause("r.id")}
            """,
        )
    }
}
