package com.aktcl.aron.backend.analytics

/** Report handlers, batch C (N-052). No Target, Astha, Campaign Gift, Diamond League or Superstar handlers: docs/27. */

/**
 * `memo-number-gaps` (F-SYS-069, F-API-017a): numbers missing from a user's series of a business date (docs/24 s7.5). Within each device block
 * (`bind_ordinal x 500 + n`, or the overflow range from 5001) every number from the block's first to its highest seen must be a memo of any
 * status (voided and superseded numbers are never reused, so they are not gaps) or a `sale_abort` record that burned it. What is left is
 * `missing`; a number a `sale_abort` explains is `sale_aborted`. Computed on read from the stored records of the caller's scope.
 */
object MemoNumberGapsReport : ReportHandler {
    override val setJoins get() = true
    override val definition = definition(
        "memo-number-gaps", "Memo Number Gaps", "ops", "user x day x number",
        listOf(
            col("username", "User", "string"), col("business_date", "Date", "date"), col("device_ordinal", "Phone block", "integer"), col("seq", "Number", "integer"),
            col("memo_no", "Memo no", "string"), col("explanation", "Explanation", "string"), col("abort_reason", "Abort reason", "string"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH vis AS MATERIALIZED (
          SELECT m.user_id, m.business_date FROM app.memo m LEFT JOIN dw.dim_geo g ON g.route_id = m.route_id
           WHERE ${ctx.dateClause("m.business_date")} AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.placeClause("m.route_id")}
          UNION
          SELECT a.user_id, a.business_date FROM app.sale_abort a LEFT JOIN dw.dim_geo g ON g.route_id = a.route_id
           WHERE ${ctx.dateClause("a.business_date")} AND a.memo_no IS NOT NULL AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.placeClause("a.route_id")}),
        -- every number of a user-day in reach, whatever route it was used on
        seen AS MATERIALIZED (
          SELECT m.user_id, m.business_date, split_part(m.memo_no, '-', 3)::int AS seq, 'memo' AS src, NULL::text AS reason
            FROM vis v JOIN app.memo m ON m.user_id = v.user_id AND m.business_date = v.business_date WHERE ${ctx.dateClause("m.business_date")}
          UNION ALL
          SELECT a.user_id, a.business_date, split_part(a.memo_no, '-', 3)::int, 'abort', a.reason
            FROM vis v JOIN app.sale_abort a ON a.user_id = v.user_id AND a.business_date = v.business_date WHERE ${ctx.dateClause("a.business_date")} AND a.memo_no IS NOT NULL),
        blocked AS (SELECT *, CASE WHEN seq <= 5000 THEN ((seq - 1) / 500) * 500 ELSE 5000 + ((seq - 5001) / 1000) * 1000 END AS base FROM seen),
        tops AS (SELECT b.user_id, b.business_date, b.base, max(b.seq) AS top FROM blocked b GROUP BY 1, 2, 3),
        used AS (SELECT s.user_id, s.business_date, s.seq, bool_or(s.src = 'memo') AS memo, (array_agg(s.reason) FILTER (WHERE s.src = 'abort'))[1] AS reason FROM seen s GROUP BY 1, 2, 3),
        wanted AS (SELECT t.user_id, t.business_date, t.base, n AS seq FROM tops t CROSS JOIN LATERAL generate_series(t.base + 1, t.top) AS n)
        SELECT u.username, w.business_date, CASE WHEN w.base < 5000 THEN w.base / 500 ELSE (w.base - 5000) / 1000 END AS device_ordinal, w.seq,
               u.username || '-' || to_char(w.business_date, 'YYMMDD') || '-' || lpad(w.seq::text, 3, '0') AS memo_no,
               CASE WHEN x.seq IS NOT NULL THEN 'sale_aborted' ELSE 'missing' END AS explanation, x.reason AS abort_reason
          FROM wanted w JOIN app.app_user u ON u.id = w.user_id
          LEFT JOIN used x ON x.user_id = w.user_id AND x.business_date = w.business_date AND x.seq = w.seq
         WHERE x.memo IS NOT TRUE
        """,
    )
}

/** `suspicious-location` (F-API-034): risk signals in reach with their review events and the user-day total that decides "suspicious" (s11.4). */
object SuspiciousLocationReport : ReportHandler {
    override val definition = definition(
        "suspicious-location", "Suspicious Locations", "geo", "risk signal",
        listOf(
            col("business_date", "Date", "date"), col("username", "User", "string"), col("route_code", "Route", "string"), col("code", "Signal", "string"),
            col("severity", "Severity", "integer"), col("score", "Score", "decimal"), col("status", "Status", "string"), col("subject_type", "Subject", "string"),
            col("outlet_code", "Outlet", "string"), col("user_day_score", "User-day score", "decimal"), col("suspicious", "Suspicious user-day", "bool"),
            col("reviews", "Reviews", "integer"), col("last_review_action", "Last review", "string"), col("last_review_note", "Review note", "string"),
            col("last_reviewed_at", "Reviewed at", "timestamp"),
        ),
        listOf("period", "geo"),
    )

    // Signals are scoped by their own zone/route; a user-level signal without either is shown to national callers only.
    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH sig AS (
          SELECT s.*, sum(s.score) FILTER (WHERE s.status IN ('open', 'confirmed')) OVER (PARTITION BY s.user_id, s.business_date) AS day_score
            FROM app.risk_signal s WHERE ${ctx.dateClause("s.business_date")})
        SELECT s.business_date, u.username, g.route_code, s.code, s.severity::int AS severity, s.score, s.status, s.subject_type, o.outlet_code,
               coalesce(s.day_score, 0) AS user_day_score, coalesce(s.day_score, 0) >= :threshold AS suspicious,
               (SELECT count(*) FROM app.risk_signal_review r WHERE r.signal_id = s.id AND r.voided_at IS NULL)::int AS reviews,
               lr.action AS last_review_action, lr.note AS last_review_note, lr.captured_at AS last_reviewed_at
          FROM sig s LEFT JOIN app.app_user u ON u.id = s.user_id LEFT JOIN dw.dim_geo g ON g.route_id = s.route_id
          LEFT JOIN app.visit v ON s.subject_type = 'visit' AND v.client_uuid = CASE WHEN s.subject_type = 'visit' AND s.subject_id ~ '^[0-9a-fA-F-]{36}$' THEN s.subject_id::uuid END AND v.business_date = s.business_date LEFT JOIN dw.dim_outlet o ON o.outlet_id = v.outlet_id
          LEFT JOIN LATERAL (SELECT r.action, r.note, r.captured_at FROM app.risk_signal_review r WHERE r.signal_id = s.id AND r.voided_at IS NULL ORDER BY r.captured_at DESC, r.id DESC LIMIT 1) lr ON true
         WHERE ${ctx.zoneClause("coalesce(s.zone_id, g.zone_id)")} AND ${ctx.routeClause("coalesce(s.route_id, -1)")}
        """,
        mapOf("threshold" to ctx.suspiciousThreshold),
    )
}

private fun qcScope(ctx: ReportContext) = "l.voided_at IS NULL AND ${ctx.dateClause("l.business_date")} AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("coalesce(l.route_id, -1)")}"


/**
 * The QC the TSO entered on the web (app.qc_summary_entry, market with a route, warehouse per zone; D-34) is read next to the app QC of the SR visits, never added
 * to it: every row names its `origin` (app or web), a web row has no outlet, no unit price and no settlement (the vendor evidence gives the web QC no price; D-WEBPORTAL-12), and a
 * quantity is per row. The web QC type follows the app's: market = MKT, warehouse = MFC. The `qc_source` filter (QC Type: market or warehouse) narrows both origins.
 */
private fun qcSourceClause(ctx: ReportContext, expr: String) = if (ctx.query.qc_source == "all") "true" else "$expr = :qcs"
private fun webQcScope(ctx: ReportContext) = "e.voided_at IS NULL AND ${ctx.dateClause("e.business_date")} AND ${ctx.zoneClause("e.zone_id")} AND ${ctx.routeClause("coalesce(e.route_id, -1)")}"

/** `qc-report`: quality-control entries by visit, SKU and fault (the app QC and the web QC, each row naming its origin). */
object QcReport : ReportHandler {
    override val definition = definition(
        "qc-report", "QC Report", "sales", "QC line",
        listOf(
            col("business_date", "Date", "date"), col("route_code", "Route", "string"), col("username", "SR", "string"), col("outlet_code", "Outlet code", "string"), col("outlet_name", "Outlet", "string"),
            col("sku_code", "SKU", "string"), col("fault_type_code", "Fault", "string"), col("fault_group", "QC type", "string"), col("source", "Source", "string"), col("qty_base", "Quantity", "integer"),
            col("unit_price_mtk", "Unit price", "mtk", unit = "mtk"), col("settlement_mtk", "Settlement", "mtk", unit = "mtk"), col("applied_to_memo", "Applied to memo", "bool"),
            col("origin", "Origin", "string"),
        ),
        listOf("period", "geo", "category", "product_type", "products", "qc_source"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val (prod, binds) = productClause(ctx, "p")
        return SqlSpec(
            """
            SELECT l.business_date, g.route_code, u.username, o.outlet_code, o.outlet_name, p.sku_code, l.fault_type_code, l.fault_group, CASE l.fault_group WHEN 'MKT' THEN 'market' ELSE 'warehouse' END AS source, l.qty_base, l.unit_price_mtk, l.settlement_mtk, l.applied_to_memo, 'app' AS origin
              FROM app.qc_entry_line l JOIN app.qc_entry e ON e.id = l.qc_entry_id ${AsWasSql.geo("g", "l.route_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")} JOIN app.app_user u ON u.id = l.user_id
              JOIN dw.dim_outlet o ON o.outlet_id = e.outlet_id ${AsWasSql.product("p", "l.sku_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")}
             WHERE ${qcScope(ctx)} AND $prod AND ${qcSourceClause(ctx, "(CASE l.fault_group WHEN 'MKT' THEN 'market' ELSE 'warehouse' END)")}
            UNION ALL
            SELECT e.business_date, r.code, u.username, NULL, NULL, p.sku_code, wl.fault_type_code, CASE e.qc_source WHEN 'market' THEN 'MKT' ELSE 'MFC' END, e.qc_source, wl.qty_base, NULL::bigint, NULL::bigint, NULL::boolean, 'web'
              FROM app.qc_summary_entry_line wl JOIN app.qc_summary_entry e ON e.client_uuid = wl.entry_client_uuid LEFT JOIN app.route r ON r.id = e.route_id JOIN app.app_user u ON u.id = e.entered_by
              ${AsWasSql.product("p", "wl.sku_id", "e.business_date", "JOIN", lo = ":from", hi = ":to")}
             WHERE ${webQcScope(ctx)} AND $prod AND ${qcSourceClause(ctx, "e.qc_source")}
            """,
            binds + ("qcs" to ctx.query.qc_source), listOf("settlement_mtk"),   // quantities of different categories (stick, piece, dozen) are never added; a web row has no settlement
        )
    }
}

/** `settlement`: QC settlements by fault type and SKU. */
object SettlementReport : ReportHandler {
    override val definition = definition(
        "settlement", "QC Settlement", "finance", "fault x SKU",
        listOf(
            col("fault_type_code", "Fault", "string"), col("fault_group", "QC type", "string"), col("sku_code", "SKU", "string"), col("sku_name", "SKU name", "string"),
            col("lines", "Lines", "integer"), col("qty_base", "Quantity", "integer"), col("settlement_mtk", "Settlement", "mtk", unit = "mtk"),
        ),
        listOf("period", "geo", "category", "product_type", "products"),
    )

    override fun spec(ctx: ReportContext): SqlSpec {
        val (prod, binds) = productClause(ctx, "p")
        return SqlSpec(
            """
            SELECT l.fault_type_code, l.fault_group, p.sku_code, p.short_name AS sku_name, count(*)::int AS lines, sum(l.qty_base)::bigint AS qty_base, sum(l.settlement_mtk)::bigint AS settlement_mtk
              FROM app.qc_entry_line l ${AsWasSql.geo("g", "l.route_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")} ${AsWasSql.product("p", "l.sku_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")}
             WHERE ${qcScope(ctx)} AND $prod GROUP BY 1, 2, 3, 4
            """,
            binds, listOf("lines", "settlement_mtk"),   // per-SKU rows; a quantity total would add sticks, pieces and dozens
        )
    }
}

/** `route-qc`: QC by route and QC type (MFC manufacturing fault, MKT market fault) for the period. */
object RouteQcReport : ReportHandler {
    override val definition = definition(
        "route-qc", "Route-wise QC", "sales", "route x QC type",
        listOf(
            col("route_code", "Route", "string"), col("route_name", "Route name", "string"), col("fault_group", "QC type", "string"),
            col("category_code", "Category", "string"), col("base_unit", "Unit", "string"), col("lines", "Lines", "integer"),
            col("qty_base", "Quantity", "integer"), col("settlement_mtk", "Settlement", "mtk", unit = "mtk"),
            col("origin", "Origin", "string"), col("web_lines", "Web lines", "integer"),
        ),
        listOf("period", "geo", "qc_source"),
    )

    /**
     * The app QC rows are as before (`lines`, `settlement_mtk`); the web QC (market per route, warehouse per zone: no route, so `route_code` is empty and `route_name` is the
     * zone's name) comes as rows of its own with `origin` = web, counted in `web_lines` (never in `lines`) and with no settlement, so no total adds web to app.
     */
    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT g.route_code, g.route_name, l.fault_group, p.category_code, p.base_unit, count(*)::int AS lines, sum(l.qty_base)::bigint AS qty_base, sum(l.settlement_mtk)::bigint AS settlement_mtk, 'app' AS origin, 0::int AS web_lines
          FROM app.qc_entry_line l ${AsWasSql.geo("g", "l.route_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")} ${AsWasSql.product("p", "l.sku_id", "l.business_date", "JOIN", lo = ":from", hi = ":to")}
         WHERE ${qcScope(ctx)} AND ${qcSourceClause(ctx, "(CASE l.fault_group WHEN 'MKT' THEN 'market' ELSE 'warehouse' END)")} GROUP BY 1, 2, 3, 4, 5
        UNION ALL
        SELECT r.code, coalesce(r.name, z.name), CASE e.qc_source WHEN 'market' THEN 'MKT' ELSE 'MFC' END, p.category_code, p.base_unit, 0::int, sum(wl.qty_base)::bigint, NULL::bigint, 'web', count(*)::int
          FROM app.qc_summary_entry_line wl JOIN app.qc_summary_entry e ON e.client_uuid = wl.entry_client_uuid JOIN app.zone z ON z.id = e.zone_id LEFT JOIN app.route r ON r.id = e.route_id
          ${AsWasSql.product("p", "wl.sku_id", "e.business_date", "JOIN", lo = ":from", hi = ":to")}
         WHERE ${webQcScope(ctx)} AND ${qcSourceClause(ctx, "e.qc_source")} GROUP BY 1, 2, 3, 4, 5
        """,
        mapOf("qcs" to ctx.query.qc_source),
        totalColumns = listOf("lines", "web_lines", "settlement_mtk"),   // one quantity row per category and unit; no cross-category total; web and app lines never share a column
    )
}
