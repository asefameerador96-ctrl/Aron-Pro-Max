package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.jdbi.v3.core.Handle

/**
 * GIGO Report (docs/reports/16, D-PORTAL-PARITY-12): the outlets of a month whose sales, memos, visit order, visit time or products moved away from the three months
 * before it. A flag needs a figure of those months to compare with: an outlet without history is listed with zeros and never flagged. The attendance list keeps the
 * key `gigo`.
 */
internal object Gigo {
    val ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

    /** A rise above this many per cent over the three-month average is a spike. */
    const val SPIKE_PCT = 150
    /** More than this share of the outlet's products spiking is an overstock. */
    const val OVERSTOCK_PCT = 50
    /** A visit this many places away from the outlet's average place in the route is out of sequence; the sheet lists outlets with more than [SEQUENCE_DAYS] such days. */
    const val SEQUENCE_PLACES = 10
    const val SEQUENCE_DAYS = 10
    const val TIME_MINUTES = 90

    /** Parameter, words on the Raw Data sheet, score. */
    val SCORES = listOf(
        "sales" to ("Sales spike (>150%)" to 2), "memo" to ("High order frequency" to 2), "sku" to ("SKU-level spike" to 2),
        "over" to ("Overstock (>50% SKU Spike)" to 2), "seq" to ("Visit sequence deviation" to 1), "time" to ("Visit time deviation" to 1),
    )
    val RATINGS = listOf("Rating" to "GIGO Score", "A" to "Less Than 5", "B" to "5-6", "C" to "7-8", "D" to "9-10")
    private fun score(key: String) = SCORES.first { it.first == key }.second.second

    /** The three months before are counted back from the first of a month, so the period is one calendar month. */
    fun month(ctx: ReportContext) {
        if (ctx.from.dayOfMonth != 1 || ctx.to.isAfter(ctx.from.plusMonths(1).minusDays(1))) invalidQuery("period", "one_month")
    }

    private fun spike(cur: String, avg: String) = "(coalesce($avg, 0) > 0 AND coalesce($cur, 0) > $avg * ${1 + SPIKE_PCT / 100.0})"

    /** `gx`: one row per active outlet of the caller's reach with its figures, its flags and its score. */
    fun cte(ctx: ReportContext): String {
        val from = "CAST(:from AS date)"
        val start = "DATE '${ctx.from.minusMonths(3)}'"
        fun scope(a: String) = "$a.business_date BETWEEN $start AND CAST(:to AS date) AND ${ctx.zoneClause("$a.zone_id")} AND ${ctx.routeClause("$a.route_id")}"
        val dhaka = "(v.opened_at AT TIME ZONE 'Asia/Dhaka')::time"
        return """
            go AS (SELECT o.outlet_id, o.outlet_code, o.outlet_name, o.route_id FROM dw.dim_outlet o
                    WHERE o.status = 'active' AND ${ctx.zoneClause("o.zone_id")} AND ${ctx.routeClause("o.route_id")}),
            gm AS (SELECT m.outlet_id, sum(m.net_mtk) FILTER (WHERE m.business_date < $from) / 3::numeric AS net0, sum(m.net_mtk) FILTER (WHERE m.business_date >= $from) AS net1,
                          count(*) FILTER (WHERE m.business_date < $from)::numeric / nullif(count(DISTINCT m.business_date) FILTER (WHERE m.business_date < $from), 0) AS freq0,
                          count(*) FILTER (WHERE m.business_date >= $from)::numeric / nullif(count(DISTINCT m.business_date) FILTER (WHERE m.business_date >= $from), 0) AS freq1
                     FROM dw.fact_memo m WHERE ${scope("m")} AND m.status = 'active' AND m.line_count > 0 GROUP BY 1),
            gs AS (SELECT m.outlet_id, l.sku_id, sum(l.qty_base) FILTER (WHERE m.business_date < $from) / 3::numeric AS q0, sum(l.qty_base) FILTER (WHERE m.business_date >= $from) AS q1
                     FROM dw.fact_memo_line l JOIN dw.fact_memo m ON m.memo_client_uuid = l.memo_client_uuid AND m.business_date = l.business_date
                    WHERE ${scope("m")} AND m.status = 'active' AND NOT l.voided AND l.line_kind = 'sale' GROUP BY 1, 2),
            gk AS (SELECT outlet_id, count(*) FILTER (WHERE ${spike("q1", "q0")}) AS spiked, count(*) FILTER (WHERE q1 > 0) AS sold FROM gs GROUP BY 1),
            gv AS (SELECT f.outlet_id, f.business_date, f.secs, row_number() OVER (PARTITION BY f.route_id, f.business_date ORDER BY f.secs, f.outlet_id) AS place
                     FROM (SELECT v.outlet_id, v.route_id, v.business_date, min(extract(epoch FROM $dhaka)) AS secs FROM dw.fact_visit v
                            WHERE ${scope("v")} AND v.visit_kind = 'sr_call' AND NOT v.voided GROUP BY 1, 2, 3) f),
            ga AS (SELECT outlet_id, avg(place) FILTER (WHERE business_date < $from) AS place0, avg(secs) FILTER (WHERE business_date < $from) AS secs0,
                          avg(secs) FILTER (WHERE business_date >= $from) AS secs1 FROM gv GROUP BY 1),
            gq AS (SELECT gv.outlet_id, count(*) AS odd FROM gv JOIN ga ON ga.outlet_id = gv.outlet_id
                    WHERE gv.business_date >= $from AND abs(gv.place - ga.place0) > $SEQUENCE_PLACES GROUP BY 1),
            gf AS (SELECT go.*, coalesce(gm.net0, 0) AS net0, coalesce(gm.net1, 0) AS net1, coalesce(gm.freq0, 0) AS freq0, coalesce(gm.freq1, 0) AS freq1,
                          coalesce(ga.place0, 0) AS place0, coalesce(gq.odd, 0) AS odd, coalesce(ga.secs0, 0) AS secs0, coalesce(ga.secs1, 0) AS secs1,
                          coalesce(abs(ga.secs1 - ga.secs0), 0) AS dev,
                          ${spike("gm.net1", "gm.net0")} AS f_sales, ${spike("gm.freq1", "gm.freq0")} AS f_memo, coalesce(gk.spiked, 0) > 0 AS f_sku,
                          coalesce(gk.spiked, 0) * 100 > coalesce(gk.sold, 0) * $OVERSTOCK_PCT AS f_over, coalesce(gq.odd, 0) > 0 AS f_odd,
                          coalesce(gq.odd, 0) > $SEQUENCE_DAYS AS f_seq, coalesce(abs(ga.secs1 - ga.secs0), 0) > ${TIME_MINUTES * 60} AS f_time
                     FROM go LEFT JOIN gm ON gm.outlet_id = go.outlet_id LEFT JOIN gk ON gk.outlet_id = go.outlet_id LEFT JOIN ga ON ga.outlet_id = go.outlet_id
                     LEFT JOIN gq ON gq.outlet_id = go.outlet_id),
            gx AS (SELECT gf.*, CASE WHEN f_sales THEN ${score("sales")} ELSE 0 END + CASE WHEN f_memo THEN ${score("memo")} ELSE 0 END + CASE WHEN f_sku THEN ${score("sku")} ELSE 0 END
                          + CASE WHEN f_over THEN ${score("over")} ELSE 0 END + CASE WHEN f_odd THEN ${score("seq")} ELSE 0 END + CASE WHEN f_time THEN ${score("time")} ELSE 0 END AS score
                     FROM gf)
        """.trimIndent()
    }

    fun clock(secs: String) = "to_char(make_interval(secs => round($secs)::double precision), 'HH24:MI:SS')"

    private fun JsonElement?.number() = (this as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private fun over(key: String, limit: Int): (Map<String, JsonElement>) -> Boolean = { it[key].number() > limit }

    /** Text cells of the Summary sheet: the chosen places by name (nothing for "all"), the date and the band over the six percentages. */
    private fun summaryCells(h: Handle, ctx: ReportContext): List<Triple<Int, Int, String>> {
        fun names(table: String, ids: List<Long>?): String = if (ids.isNullOrEmpty()) "" else
            h.createQuery("SELECT string_agg(name, ', ' ORDER BY name) FROM app.$table WHERE id = ANY(:ids)").bindArray("ids", Long::class.javaObjectType, ids).mapTo(String::class.java).findOne().orElse("") ?: ""
        val g = ctx.query.geo
        val places = listOf("Territory :" to names("territory", g?.territory), "Division :" to names("division", g?.division), "Wing :" to names("wing", g?.wing), "Date :" to ctx.to.toString())
        return places.flatMapIndexed { i, (word, value) -> listOf(Triple(1 + i, 1, word), Triple(1 + i, 2, value)) } + Triple(6, 7, "Percentage of Outlets")
    }

    private fun rule(name: String, keep: (Map<String, JsonElement>) -> Boolean) = WorkbookSheet("gigo-outlets", { ReportOutputs.SheetLayout(name, 1, 1) }, keep = keep)
    private fun yes(key: String): (Map<String, JsonElement>) -> Boolean = { (it[key] as? JsonPrimitive)?.contentOrNull == "Yes" }

    /** The current portal's eight sheets. The rule sheets are the outlet rows that carry the flag. */
    val workbook = WorkbookHandler(
        "gigo-workbook", "GIGO Report", "field_force", ROLES,
        listOf(
            WorkbookSheet("gigo-summary", { ReportOutputs.SheetLayout("Summary", 7, 1, table = RATINGS.map { listOf(it.first, it.second) }) }, cells = ::summaryCells),
            rule("Sales Spike >150%", over("sales_delta_pct", SPIKE_PCT)), rule("Memo Spike >150%", over("memo_delta_pct", SPIKE_PCT)),
            rule("Overstock >50% SKU Spike", over("sku_spike_pct", OVERSTOCK_PCT)), rule("Visit Sequence Change >10", over("sequence_days", SEQUENCE_DAYS)),
            rule("Visit Time 90 Min Deviation", over("time_deviation_s", TIME_MINUTES * 60)), rule("SKU Spike", yes("sku_spike")),
            WorkbookSheet("gigo-outlets", {
                ReportOutputs.SheetLayout("Raw Data", 9, 1, listOf(Triple(1, 1, "Parameter"), Triple(1, 2, "Score")) + SCORES.flatMapIndexed { i, (_, s) -> listOf(Triple(2 + i, 1, s.first), Triple(2 + i, 2, s.second.toString())) })
            }),
        ).map { if (it.reportKey == "gigo-outlets") it.copyDropping(HELPERS) else it },
    ) { from, to -> "GIGO_Summary_Report_${from}_to_$to.xlsx" }
}

/** `gigo-outlets`: every active outlet in reach with the month against the three months before it (the Raw Data sheet of the GIGO Report). */
object GigoOutletsReport : ReportHandler {
    override val roles = Gigo.ROLES
    override val maskedColumnsStay: Boolean get() = true
    override val definition = definition(
        "gigo-outlets", "GIGO Outlets", "field_force", "outlet x month",
        listOf(
            col("business_date", "Date", "date"), col("sr_name", "SR Name", "string", pii = true), col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"),
            col("avg_sales", "Avg Monthly Sales (3M)", "decimal", unit = "BDT"), col("mtd_sales", "Current MTD Sales", "decimal", unit = "BDT"), col("sales_delta_pct", "Sales Δ %", "decimal"),
            col("avg_memo_freq", "Avg Order Memo Frequency (3M)", "decimal"), col("memo_freq", "Current Memo Frequency", "decimal"), col("avg_sequence", "Visit Seq (Avg)", "decimal"),
            col("sequence_days", "Abnormal Visit Sequence Count", "integer"), col("avg_time", "Last 3M Time Avg", "string"), col("month_time", "Current Month Time Avg", "string"),
            col("time_deviation", "Visit Time Deviation", "string"), col("sku_spike", "SKU Spike", "string"), col("score", "Anomaly Score", "integer"),
            col("memo_delta_pct", "Memo Δ %", "decimal"), col("sku_spike_pct", "SKU Spike %", "decimal"), col("time_deviation_s", "Visit Time Deviation (s)", "integer"),
        ),
        listOf("period", "geo"),
    )

    override fun check(ctx: ReportContext) = Gigo.month(ctx)

    override fun spec(ctx: ReportContext): SqlSpec {
        fun delta(cur: String, avg: String) = "CASE WHEN $avg > 0 THEN round(($cur - $avg) * 100 / $avg, 2) ELSE 0 END"
        return SqlSpec(
            """
            WITH ${Gigo.cte(ctx)}
            SELECT CAST(:to AS date) AS business_date, coalesce(sr.full_name, 'Vacant') AS sr_name, x.outlet_code, x.outlet_name, round(x.net0 / 1000, 2) AS avg_sales, round(x.net1 / 1000, 2) AS mtd_sales,
                   ${delta("x.net1", "x.net0")} AS sales_delta_pct, round(x.freq0, 2) AS avg_memo_freq, round(x.freq1, 2) AS memo_freq, round(x.place0, 2) AS avg_sequence, x.odd AS sequence_days,
                   ${Gigo.clock("x.secs0")} AS avg_time, ${Gigo.clock("x.secs1")} AS month_time, ${Gigo.clock("x.dev")} AS time_deviation, CASE WHEN x.f_sku THEN 'Yes' ELSE 'No' END AS sku_spike,
                   x.score, ${delta("x.freq1", "x.freq0")} AS memo_delta_pct, round(coalesce(k.spiked * 100.0 / nullif(k.sold, 0), 0), 2) AS sku_spike_pct, round(x.dev)::bigint AS time_deviation_s
              FROM gx x LEFT JOIN gk k ON k.outlet_id = x.outlet_id
              LEFT JOIN LATERAL (SELECT u.full_name FROM app.route_assignment ra JOIN app.app_user u ON u.id = ra.user_id WHERE ra.route_id = x.route_id AND ra.kind = 'primary'
                    AND ra.valid_from <= CAST(:to AS date) AND (ra.valid_to IS NULL OR ra.valid_to > CAST(:to AS date)) ORDER BY ra.valid_from DESC LIMIT 1) sr ON true
            """.trimIndent(),
        )
    }
}

/** `gigo-summary`: per division the average score, its rating and the share of the outlets that carry each flag. */
object GigoSummaryReport : ReportHandler {
    override val roles = Gigo.ROLES
    override val definition = definition(
        "gigo-summary", "GIGO Summary", "field_force", "division x month",
        listOf(col("wing", "Wing", "string"), col("division", "Division", "string"), col("score", "GIGO Score", "decimal"), col("rating", "Rating", "string"), col("outlets", "Total Outlets", "integer")) +
            FLAGS.map { (key, label, _) -> col(key, label, "string") },
        listOf("period", "geo"),
    )

    override fun check(ctx: ReportContext) = Gigo.month(ctx)

    override fun spec(ctx: ReportContext): SqlSpec = SqlSpec(
        """
        WITH ${Gigo.cte(ctx)}
        SELECT g.wing_name AS wing, g.division_name AS division, round(avg(x.score), 2) AS score,
               CASE WHEN avg(x.score) < 5 THEN 'A' WHEN avg(x.score) < 7 THEN 'B' WHEN avg(x.score) < 9 THEN 'C' ELSE 'D' END AS rating, count(*) AS outlets,
               ${FLAGS.joinToString { (key, _, flag) -> "round(count(*) FILTER (WHERE x.$flag) * 100.0 / count(*), 2)::text || '%' AS $key" }}
          FROM gx x LEFT JOIN dw.dim_geo g ON g.route_id = x.route_id
         GROUP BY g.wing_id, g.wing_name, g.division_id, g.division_name
        """.trimIndent(),
    )
}

/** Figures the sheets are filtered by; the workbook leaves them out. Top level: the two objects above use each other while they start. */
private val HELPERS = setOf("memo_delta_pct", "sku_spike_pct", "time_deviation_s")

/** Column, heading and flag of the six percentages, in the current portal's order. */
private val FLAGS = listOf(
    Triple("sales_spike", "Sales Spike", "f_sales"), Triple("memo_spike", "Memo Spike", "f_memo"), Triple("sequence", "Visit sequence Deviation", "f_seq"),
    Triple("visit_time", "Visit time Deviation", "f_time"), Triple("sku_level", "SKU-Level Spike", "f_sku"), Triple("overstock", "Overstock", "f_over"),
)
