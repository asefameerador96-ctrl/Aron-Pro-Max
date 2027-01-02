package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role

/**
 * The vendor "SR Efficiency" report (docs/reports/04-sr-efficiency.md, D-OWNER-GAPS-01, lane reports-sr): the Average Inefficiency Rate (AIR %) and grade of SRs and of the units above them.
 * The vendor workbook has 13 sheets; the report engine serves one table per report, so each sheet is one report key (`sr-air-*`), all over ONE definition of the figures:
 * the daily table `dw.agg_daily_sr_efficiency` (V0428, one row per route, SR and day, the rules of the stable view `dw.v_sr_efficiency_day`). The existing `sr-efficiency` (SR x route productivity, an earlier report of ours that happens to
 * carry the vendor's name) stays reachable under its own key; its title is now "SR Productivity by Route".
 *
 * Rules (spec "Business rules"; the open points are in DECISIONS.md D-REPORTS-SRAIR-*):
 *  - Days: every calendar day by default, as the previous system counts (lane reports-parity-2, D-REPORTS-PARITY-04); `cfg.report.air_working_days_only` = true leaves
 *    a day that is not `dw.v_working_day.working` (Fridays, national holidays) out of EVERY sheet, so every count, threshold and total still reconciles.
 *  - Five indicators: first call after 10:00 (SR), memo with one cigarette SKU (call), memo with no bidi, lighter or match (call), average call under 3 minutes (SR), more than 10 calls outside the geo-fence (SR).
 *  - The SR-basis indicators follow a setting (`cfg.report.air_flag_rule`). `min_days` (default) is the previous system's pair of rules (D-REPORTS-SRAIR-07): the SR sheet flags an SR when
 *    the issue happened on at least `cfg.report.air_flag_min_days` (14) days of the period; the Summary and the unit sheets count the SRs of an AVERAGE working day instead, per indicator
 *    (SR-days with the issue / working days of the period, a half rounded to the even number). `share_of_days` flags an SR on MORE THAN HALF of the days worked in the unit, at every level.
 *  - Unit AIR = (P2 + P3 + F) / 5 with P2 and P3 pooled over the unit (memos / successful calls) and F = (SRs counted for first call + average call + outside geo) / SRs of the unit.
 *    For one SR this is (P2 + P3 + F1 + F4 + F5) / 5; for the company it is (P1 + P2 + P3 + P4 + P5) / 5. The SR sheet has one row per SR and zone worked (flags and ratios are the SR's own days in that zone).
 *  - Memo with no BLM: `cfg.report.no_blm_rule` (V0439, D-REPORTS-SRAIR-08). `listed_territories` (default, the previous system) counts it only in the territories of
 *    `cfg.report.no_blm_territories`, every other territory reads 0 in every sheet (its calls stay in the division of P3); `all_territories`, or an empty list, counts it everywhere.
 *  - Grade: A when AIR <= 20 %, B when <= 40 %, C above (the proposed bands; the business's own text leaves the edges open).
 *  - The cut-offs and bands are settings (V0430, `cfg.report.air_first_call_cutoff`, `air_short_call_seconds`, `air_outside_geo_calls`, `air_grade_a_max_pct`, `air_grade_b_max_pct`);
 *    the numbers above are their defaults. The Summary's row names follow the settings. Every value is checked by [ReportSettings.read] before it becomes SQL text.
 *  - Web Entry, manual and dummy routes have no calls or device memos, so they never appear. A masked SR name leaves the personal column out for a caller without the pii claim; `username` identifies the SR.
 *  - People data with no brand dimension: the Brand User level is refused (it is also outside that level's route allow-list); every other level reads its own reach (zones of the token, never client ids).
 */
private val SR_AIR_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

private const val DASH = "Asia/Dhaka"

/** `hh:mm:ss` of a number of seconds (null stays null). */
private fun hms(c: String) = "CASE WHEN $c IS NULL THEN NULL ELSE lpad(floor($c::numeric / 3600)::int::text, 2, '0') || ':' || lpad(floor(($c::numeric % 3600) / 60)::int::text, 2, '0') || ':' || lpad(floor($c::numeric % 60)::int::text, 2, '0') END"

private fun gradeExpr(ctx: ReportContext, air: String) = "CASE WHEN $air <= ${ctx.settings.airGradeAMax} THEN 'A' WHEN $air <= ${maxOf(ctx.settings.airGradeAMax, ctx.settings.airGradeBMax)} THEN 'B' ELSE 'C' END"

/**
 * The route-days of the period, placed as they were (as-was geography) and scoped to the caller's reach. Every calendar day counts, as in the previous system
 * (Fridays too); `cfg.report.air_working_days_only` narrows them to working days (D-REPORTS-PARITY-04).
 */
private fun rawFrom(ctx: ReportContext): String =
    "(SELECT e.*, coalesce(att.check_in_at, rd.logged_in_at) AS service_start_at FROM dw.agg_daily_sr_efficiency e " +
        "LEFT JOIN dw.fact_attendance att ON att.business_date = e.business_date AND att.user_id = e.user_id " +
        "LEFT JOIN dw.agg_daily_route rd ON rd.business_date = e.business_date AND rd.route_id = e.route_id) x " + (if (ctx.settings.airWorkingDaysOnly) "JOIN dw.v_working_day wd ON wd.day = x.business_date AND wd.working " else "") +
        AsWasSql.geo("g", "x.route_id", "x.business_date", "JOIN", lo = ":from", hi = ":to") + " JOIN app.app_user u ON u.id = x.user_id"

private fun rawWhere(ctx: ReportContext) = "${ctx.dateClause("x.business_date")} AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.placeClause("x.route_id")}"

private fun late(ctx: ReportContext) = "((x.first_call_at AT TIME ZONE '$DASH')::time > time '${ctx.settings.airFirstCallCutoff}')"
private fun shortAvg(ctx: ReportContext) = "(x.avg_call_s IS NOT NULL AND x.avg_call_s < ${ctx.settings.airShortCallSeconds})"
/** The no-BLM memos of a route-day that count, see the rule above. The codes are checked by [ReportSettings.read] (letters, digits, `-` and `_`) before they become SQL text. */
private fun noBlm(ctx: ReportContext): String {
    val codes = ctx.settings.noBlmTerritories
    return if (ctx.settings.noBlmRule == "all_territories" || codes.isEmpty()) "x.memo_no_blm"
    else "(CASE WHEN g.territory_id IN (SELECT nbt.id FROM app.territory nbt WHERE nbt.code IN (${codes.joinToString { "'$it'" }})) THEN x.memo_no_blm ELSE 0 END)"
}
private fun geoBad(ctx: ReportContext) = "(x.outside_geo_calls > ${ctx.settings.airOutsideGeoCalls})"

/**
 * The SR flag of one indicator over [d] (days the issue happened) and `days` (days worked): `min_days` (default, the previous system's Top SR rule: on at least
 * `cfg.report.air_flag_min_days` days of the period, 14) or `share_of_days` (on more than half of the days worked). The number is an integer the server validated.
 */
private fun flagged(ctx: ReportContext, d: String): String =
    if (ctx.settings.airFlagRule == "share_of_days") "$d * 2 > days" else "$d >= ${ctx.settings.airFlagMinDays}"

/** The previous system's count on the Summary and unit sheets (rule `min_days`); the other rule counts flagged SRs there too. */
private fun averageDay(ctx: ReportContext) = ctx.settings.airFlagRule != "share_of_days"

/** Working days of the period up to the last day with a call (a month still running is not divided by its future days); at least 1. Reads the CTE `raw`. */
private const val AIR_WORKING_DAYS =
    "wd AS (SELECT greatest(count(*), 1)::bigint AS n FROM dw.v_working_day WHERE working AND day BETWEEN :from AND least(:to, (SELECT max(business_date) FROM raw)))"

/** SR-days [d] / working days, a half rounded to the even number (27 of 26 days = 1, 13 = 0, 39 = 2): whole numbers only, so no rounding error. */
private fun perDay(d: String, days: String = "(SELECT n FROM wd)"): String =
    "(($d)::bigint / $days + CASE WHEN 2 * (($d)::bigint % $days) > $days OR (2 * (($d)::bigint % $days) = $days AND (($d)::bigint / $days) % 2 = 1) THEN 1 ELSE 0 END)"

// ---------------- Raw Data and the seven exception sheets ----------------

private val RAW_COLUMNS = listOf(
    col("business_date", "Date", "date"),
    col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division_Code", "string"), col("division", "Division", "string"),
    col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("house_code", "House_Code", "string"), col("house", "House", "string"),
    col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
    col("username", "Username", "string"), col("sr_name", "Sr_Name", "string", pii = true),
    col("service_start_time", "Service_Start_Time", "string"), col("first_call_time", "First_Call_Time", "string"),
    col("min_call_duration", "Min_Call_Duration", "string"), col("max_call_duration", "Max_Call_Duration", "string"), col("avg_call_duration", "Avg_Call_Duration", "string"),
    col("successful_call", "Successfull_Call", "integer", unit = "calls"),
    col("memo_with_1_sku_cigarette", "Memo_With_1_Sku(Cigarette)", "integer", unit = "memos"), col("memo_with_2_sku_cigarette", "Memo_With_2_Sku(Cigarette)", "integer", unit = "memos"),
    col("memo_with_no_blm", "Memo_With_No_Blm", "integer", unit = "memos"), col("memo_with_no_internet", "Memo_With_No_Internet", "integer", unit = "memos"),
    col("call_done_under_1_min", "Call_Done_Under_1_Min", "integer", unit = "calls"),
    col("memo_9_11_am", "Memo_9_11_Am", "integer", unit = "memos"), col("memo_11_01_pm", "Memo_11_01_Pm", "integer", unit = "memos"),
    col("memo_01_03_pm", "Memo_01_03_Pm", "integer", unit = "memos"), col("memo_03_05_pm", "Memo_03_05_Pm", "integer", unit = "memos"),
    col("sr_inactive_more_than_2_hour", "Sr_Inactive_More_Than_2_Hour", "string"), col("outside_geo_sales", "Outside_Geo_Sales", "integer", unit = "calls"),
)

/** One sheet over the raw rows: Raw Data (no condition) or an exception sheet (a condition on the raw columns). */
private class SrAirRawSheet(key: String, title: String, private val condition: ((ReportContext) -> String)?) : ReportHandler {
    override val roles = SR_AIR_ROLES
    override val definition = definition(key, title, "field_force", "route x SR x day", RAW_COLUMNS, listOf("period", "geo"))
    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT x.business_date, wc.code AS wing_code, g.wing_name AS wing, dc.code AS division_code, g.division_name AS division, tc.code AS territory_code, g.territory_name AS territory,
               hc.code AS house_code, g.house_name AS house, zc.code AS zone_code, g.zone_name AS zone, g.route_code, g.route_name AS route, u.username, u.full_name AS sr_name,
               to_char(x.service_start_at AT TIME ZONE '$DASH', 'HH12:MI AM') AS service_start_time, to_char(x.first_call_at AT TIME ZONE '$DASH', 'HH12:MI AM') AS first_call_time,
               ${hms("x.min_call_s")} AS min_call_duration, ${hms("x.max_call_s")} AS max_call_duration, ${hms("x.avg_call_s")} AS avg_call_duration,
               x.successful_calls AS successful_call, x.memo_1_sku_cigarette AS memo_with_1_sku_cigarette, x.memo_2_sku_cigarette AS memo_with_2_sku_cigarette,
               ${noBlm(ctx)} AS memo_with_no_blm, x.memo_no_internet AS memo_with_no_internet, x.calls_under_1_min AS call_done_under_1_min,
               x.memo_9_11 AS memo_9_11_am, x.memo_11_13 AS memo_11_01_pm, x.memo_13_15 AS memo_01_03_pm, x.memo_15_17 AS memo_03_05_pm,
               CASE WHEN x.inactive_over_2h THEN 'Yes' ELSE 'No' END AS sr_inactive_more_than_2_hour, x.outside_geo_calls AS outside_geo_sales
          FROM ${rawFrom(ctx)}
          JOIN app.zone zc ON zc.id = g.zone_id JOIN app.territory tc ON tc.id = g.territory_id JOIN app.division dc ON dc.id = g.division_id JOIN app.wing wc ON wc.id = g.wing_id
          LEFT JOIN app.house hc ON hc.id = g.house_id
         WHERE ${rawWhere(ctx)}${if (condition != null) " AND ${condition.invoke(ctx)}" else ""}
        """,
    )
}

// ---------------- Ranking sheets and Summary ----------------

private val AIR_PCT = col("air_pct", "AIR %", "pct", unit = "%")

/** Per-SR-and-unit ratios and flags, then the unit's AIR; [unit] are the grouping columns of the unit, [extra] adds the SR to the grain (Top SR). */
private class SrAirRank(
    key: String, title: String, columns: List<ReportColumn>, private val select: String, private val unit: String, private val sr: Boolean,
) : ReportHandler {
    override val roles = SR_AIR_ROLES
    override val definition = definition(key, title, "field_force", if (sr) "SR x zone" else "unit", columns, listOf("period", "geo"))
    override val defaultSort = listOf("air_pct" to "asc")
    override fun spec(ctx: ReportContext): SqlSpec {
        val keys = if (sr) "$unit, user_id, username, sr_name" else unit
        val issues = if (sr || !averageDay(ctx)) "sum(f1) + sum(f4) + sum(f5)" else "${perDay("sum(d1)")} + ${perDay("sum(d4)")} + ${perDay("sum(d5)")}"
        return SqlSpec(
            """
            WITH raw AS (
              SELECT x.business_date, g.wing_id, g.wing_name, g.division_id, g.division_name, g.territory_id, g.territory_name, g.zone_id, g.zone_name, x.user_id, u.username, u.full_name AS sr_name,
                     x.successful_calls, x.memo_1_sku_cigarette AS m1, ${noBlm(ctx)} AS nb, ${late(ctx)} AS late, ${shortAvg(ctx)} AS short_avg, ${geoBad(ctx)} AS geo_bad
                FROM ${rawFrom(ctx)} WHERE ${rawWhere(ctx)}),
            $AIR_WORKING_DAYS,
            srd AS (
              SELECT $unit, user_id, username, sr_name, sum(successful_calls)::bigint AS succ, sum(m1)::bigint AS m1, sum(nb)::bigint AS nb, count(*) AS days,
                     count(*) FILTER (WHERE late) AS d1, count(*) FILTER (WHERE short_avg) AS d4, count(*) FILTER (WHERE geo_bad) AS d5
                FROM raw GROUP BY $unit, user_id, username, sr_name),
            srf AS (
              SELECT *, CASE WHEN ${flagged(ctx, "d1")} THEN 1 ELSE 0 END AS f1, CASE WHEN ${flagged(ctx, "d4")} THEN 1 ELSE 0 END AS f4, CASE WHEN ${flagged(ctx, "d5")} THEN 1 ELSE 0 END AS f5 FROM srd)
            SELECT $select,
                   round(100.0 * ((CASE WHEN sum(succ) > 0 THEN sum(m1)::numeric / sum(succ) ELSE 0 END) + (CASE WHEN sum(succ) > 0 THEN sum(nb)::numeric / sum(succ) ELSE 0 END)
                                  + ($issues)::numeric / count(*)) / 5, 2) AS air_pct${if (sr) ", username" else ""}
              FROM srf GROUP BY $keys
            """,
        )
    }
}

private val WING = col("wing", "Wing", "string")
private val DIVISION = col("division", "Division", "string")
private val TERRITORY = col("territory", "Territory Name", "string")
private val ZONE = col("zone", "Zone", "string")

private const val SEL_DIV = "wing_name AS wing, division_name AS division"
private const val SEL_TERR = "$SEL_DIV, territory_name AS territory"
private const val SEL_ZONE = "$SEL_TERR, zone_name AS zone"
private const val UNIT_DIV = "wing_id, wing_name, division_id, division_name"
private const val UNIT_TERR = "$UNIT_DIV, territory_id, territory_name"
private const val UNIT_ZONE = "$UNIT_TERR, zone_id, zone_name"

/** The Summary's SR count of one indicator: the SRs of an average working day, or the flagged SRs under `share_of_days`. */
private fun issueSrs(ctx: ReportContext, d: String): String =
    if (averageDay(ctx)) perDay("coalesce(sum($d), 0)") else "(count(*) FILTER (WHERE ${flagged(ctx, d)}))::bigint"

/** Company totals: SRs, calls, the five indicator percentages, AIR % and grade, plus the three information-only counts (not in AIR). */
object SrAirSummaryReport : ReportHandler {
    override val roles = SR_AIR_ROLES
    override val definition = definition(
        "sr-air-summary", "SR Efficiency: Summary", "field_force", "indicator",
        listOf(col("no", "No", "integer"), col("head", "Head", "string"), col("sr", "SR", "integer", unit = "SRs"), col("call_number", "Call Number", "integer", unit = "calls"), col("pct", "%", "pct", unit = "%"), col("grade", "Grade", "string")),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH raw AS (
          SELECT x.business_date, x.user_id, x.successful_calls AS succ, x.memo_1_sku_cigarette AS m1, x.memo_2_sku_cigarette AS m2, ${noBlm(ctx)} AS nb, x.memo_no_internet AS ni, x.calls_under_1_min AS u1,
                 ${late(ctx)} AS late, ${shortAvg(ctx)} AS short_avg, ${geoBad(ctx)} AS geo_bad
            FROM ${rawFrom(ctx)} WHERE ${rawWhere(ctx)}),
        $AIR_WORKING_DAYS,
        sr AS (
          SELECT user_id, count(*) AS days, sum(succ) AS succ, sum(m1) AS m1, sum(m2) AS m2, sum(nb) AS nb, sum(ni) AS ni, sum(u1) AS u1,
                 count(*) FILTER (WHERE late) AS d1, count(*) FILTER (WHERE short_avg) AS d4, count(*) FILTER (WHERE geo_bad) AS d5
            FROM raw GROUP BY user_id),
        t AS (
          SELECT count(*)::bigint AS n, coalesce(sum(succ), 0)::bigint AS succ, coalesce(sum(m1), 0)::bigint AS m1, coalesce(sum(m2), 0)::bigint AS m2, coalesce(sum(nb), 0)::bigint AS nb,
                 coalesce(sum(ni), 0)::bigint AS ni, coalesce(sum(u1), 0)::bigint AS u1,
                 ${issueSrs(ctx, "d1")} AS n1, ${issueSrs(ctx, "d4")} AS n4, ${issueSrs(ctx, "d5")} AS n5 FROM sr),
        p AS (
          SELECT t.*, CASE WHEN n > 0 THEN n1::numeric / n ELSE 0 END AS p1, CASE WHEN succ > 0 THEN m1::numeric / succ ELSE 0 END AS p2, CASE WHEN succ > 0 THEN nb::numeric / succ ELSE 0 END AS p3,
                 CASE WHEN n > 0 THEN n4::numeric / n ELSE 0 END AS p4, CASE WHEN n > 0 THEN n5::numeric / n ELSE 0 END AS p5 FROM t),
        a AS (SELECT p.*, round(100.0 * (p1 + p2 + p3 + p4 + p5) / 5, 2) AS air FROM p)
        SELECT 1 AS no, 'Total SR' AS head, n AS sr, NULL::bigint AS call_number, NULL::numeric AS pct, NULL::text AS grade FROM a
        UNION ALL SELECT 2, 'Total Successful Call', NULL, succ, NULL, NULL FROM a
        UNION ALL SELECT 3, 'First Call After ${ctx.settings.cutoffLabel}', n1, NULL, round(100.0 * p1, 2), NULL FROM a
        UNION ALL SELECT 4, 'Memo With 1 SKU (Cigarette)', NULL, m1, round(100.0 * p2, 2), NULL FROM a
        UNION ALL SELECT 5, 'Memo With No BLM', NULL, nb, round(100.0 * p3, 2), NULL FROM a
        UNION ALL SELECT 6, 'Avg Call < ${ctx.settings.shortCallLabel}', n4, NULL, round(100.0 * p4, 2), NULL FROM a
        UNION ALL SELECT 7, 'Outside Geo > ${ctx.settings.airOutsideGeoCalls} Calls', n5, NULL, round(100.0 * p5, 2), NULL FROM a
        UNION ALL SELECT 8, 'AIR %', NULL, NULL, air, ${gradeExpr(ctx, "air")} FROM a
        UNION ALL SELECT 9, 'Memo With 2 SKU (Cigarette), not in AIR', NULL, m2, CASE WHEN succ > 0 THEN round(100.0 * m2 / succ, 2) END, NULL FROM a
        UNION ALL SELECT 10, 'Memo With No Internet, not in AIR', NULL, ni, CASE WHEN succ > 0 THEN round(100.0 * ni / succ, 2) END, NULL FROM a
        UNION ALL SELECT 11, 'Call Under 1 Min, not in AIR', NULL, u1, CASE WHEN succ > 0 THEN round(100.0 * u1 / succ, 2) END, NULL FROM a
        """,
    )
}

/** The 13 report keys of the vendor workbook's sheets, in sheet order (Summary, four rankings, Raw Data, seven exception sheets as the spec lists them). */
internal object SrAirReports {
    val all: List<ReportHandler> = listOf(
        SrAirSummaryReport,
        SrAirRank("sr-air-top-division", "SR Efficiency: Top Division", listOf(WING, DIVISION, AIR_PCT), SEL_DIV, UNIT_DIV, false),
        SrAirRank("sr-air-top-territory", "SR Efficiency: Top Territory", listOf(WING, DIVISION, TERRITORY, AIR_PCT), SEL_TERR, UNIT_TERR, false),
        SrAirRank("sr-air-top-zone", "SR Efficiency: Top Zone", listOf(WING, DIVISION, TERRITORY, ZONE, AIR_PCT), SEL_ZONE, UNIT_ZONE, false),
        SrAirRank(
            "sr-air-top-sr", "SR Efficiency: Top SR", listOf(WING, DIVISION, TERRITORY, ZONE, col("sr_name", "SR Name", "string", pii = true), AIR_PCT, col("username", "Username", "string")),
            "$SEL_ZONE, sr_name", UNIT_ZONE, true,
        ),
        SrAirRawSheet("sr-air-raw", "SR Efficiency: Raw Data", null),
        SrAirRawSheet("sr-air-first-call", "SR Efficiency: First Call After 10am", ::late),
        SrAirRawSheet("sr-air-memo-one-sku", "SR Efficiency: Memo With 1 SKU (Cigarette)", { "x.memo_1_sku_cigarette > 0" }),
        SrAirRawSheet("sr-air-memo-two-sku", "SR Efficiency: Memo With 2 SKU (Cigarette)", { "x.memo_2_sku_cigarette > 0" }),
        SrAirRawSheet("sr-air-memo-no-blm", "SR Efficiency: Memo With No BLM", { "${noBlm(it)} > 0" }),
        SrAirRawSheet("sr-air-memo-no-internet", "SR Efficiency: Memo With No Internet", { "x.memo_no_internet > 0" }),
        SrAirRawSheet("sr-air-short-calls", "SR Efficiency: Avg Call < 3 Min", ::shortAvg),
        SrAirRawSheet("sr-air-outside-geo", "SR Efficiency: Outside Geo > 10 Calls", ::geoBad),
    )
}
