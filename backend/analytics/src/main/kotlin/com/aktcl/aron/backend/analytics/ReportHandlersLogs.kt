package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role

/**
 * The vendor "Download and Upload Log" and "Final Submit Log" (docs/reports/05 and 06, D-OWNER-GAPS-01, lane reports-sr, contract 1.43.0). Both are one-date reports.
 * Our earlier `data-entry-log` (one row per SR and day, with sync batches and records) and `final-submit-log` (one row per route-day that was final-submitted, with late rows)
 * keep their keys and shapes, because a portal page and the SR app's day-control read them; they are now titled "Data Entry Log by User" and "Final Submit Log by Route".
 * No brand dimension and no personal data: the Brand User level is refused; every other level reads its own reach (zones of the token).
 */
private val LOG_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

private const val DAY_EXPR = "CAST(:from AS date)"
private fun clock(c: String) = "to_char($c AT TIME ZONE 'Asia/Dhaka', 'HH24:MI:SS')"

/**
 * `download-upload-log` (05): one row per route for the date, with the morning download (min, max, count, source) and the evening upload, Bikroy Joma or Web Entry
 * (min, max, count, source). Listed routes: every active route that is planned for the date or has an event of that date, and the dummy routes (BR and Institutional Sales,
 * one of each per zone, Web Entry only: they never download). A route planned with no event is listed with an empty download and upload: that row IS the "Not Logged In" and
 * "Not Uploaded" fact. A route with no assignment that day has no route-day, so it is not listed unless it has an event. The upload count is Sales Submit presses plus Web Entry saves,
 * not sync batches; `route_type` (SR, AMO, Manual, BR, Institutional Sales) is an extra last column.
 */
object DownloadUploadLogReport : ReportHandler {
    override val roles = LOG_ROLES
    override val definition = definition(
        "download-upload-log", "Download and Upload Log", "ops", "route",
        listOf(
            col("wing_code", "WING CODE", "string"), col("wing", "WING", "string"), col("division_code", "DIVISION CODE", "string"), col("division", "DIVISION", "string"),
            col("territory_code", "TERRITORY CODE", "string"), col("territory", "TERRITORY", "string"), col("house_code", "HOUSE CODE", "string"), col("house", "HOUSE", "string"),
            col("zone_code", "ZONE CODE", "string"), col("zone", "ZONE", "string"), col("route_code", "ROUTE CODE", "string"), col("route", "ROUTE", "string"),
            col("download_max", "DOWNLOAD MAX", "string"), col("download_min", "DOWNLOAD MIN", "string"), col("download_count", "DOWNLOAD COUNT", "integer", unit = "events"), col("download_source", "DOWNLOAD SOURCE", "string"),
            col("upload_max", "UPLOAD MAX", "string"), col("upload_min", "UPLOAD MIN", "string"), col("upload_count", "UPLOAD COUNT", "integer", unit = "events"), col("upload_source", "UPLOAD SOURCE", "string"),
            col("route_type", "ROUTE TYPE", "string"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT wc.code AS wing_code, g.wing_name AS wing, dc.code AS division_code, g.division_name AS division, tc.code AS territory_code, g.territory_name AS territory,
               hc.code AS house_code, g.house_name AS house, zc.code AS zone_code, g.zone_name AS zone, g.route_code, g.route_name AS route,
               ${clock("s.download_last_at")} AS download_max, ${clock("s.download_first_at")} AS download_min, coalesce(s.download_count, 0) AS download_count,
               CASE WHEN s.download_count > 0 THEN 'app' END AS download_source,
               ${clock("s.upload_last_at")} AS upload_max, ${clock("s.upload_first_at")} AS upload_min, coalesce(s.upload_count, 0) AS upload_count,
               CASE WHEN s.upload_app_count > 0 AND s.upload_web_count > 0 THEN 'app, webentry' WHEN s.upload_app_count > 0 THEN 'app' WHEN s.upload_web_count > 0 THEN 'webentry' END AS upload_source,
               CASE g.route_class WHEN 'manual' THEN 'Manual' WHEN 'dummy_br' THEN 'BR' WHEN 'dummy_institutional' THEN 'Institutional Sales'
                    ELSE CASE g.route_kind WHEN 'amo' THEN 'AMO' ELSE 'SR' END END AS route_type
          FROM app.route r ${AsWasSql.geo("g", "r.id", DAY_EXPR, "JOIN", lo = ":from", hi = ":to")}
          JOIN app.zone zc ON zc.id = g.zone_id JOIN app.territory tc ON tc.id = g.territory_id JOIN app.division dc ON dc.id = g.division_id JOIN app.wing wc ON wc.id = g.wing_id
          LEFT JOIN app.house hc ON hc.id = g.house_id
          LEFT JOIN app.route_day rd ON rd.route_id = r.id AND rd.business_date = $DAY_EXPR
          LEFT JOIN dw.v_route_sync_day s ON s.route_id = r.id AND s.business_date = $DAY_EXPR
         WHERE r.status = 'active' AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.routeClause("r.id")}
           AND (coalesce(rd.planned, false) OR s.route_id IS NOT NULL OR g.route_class IN ('dummy_br', 'dummy_institutional'))
        """,
    )
}

/**
 * `final-submit-zone-log` (06): one row per ACTIVE zone for the date (a zone with no SR route, only AMO, BR and Institutional Sales, is listed too), with Done or Not Done, the time of
 * the last and the first Final Submit and their count, and the extra `submit_type`: Manual, Auto (the midnight job), Re-opened and resubmitted (more than one Final Submit), or
 * Re-opened (every Final Submit of the zone-day was re-opened, so the zone is Not Done again). Done = a live Final Submit stands. The `submit_status` filter (all, done, not_done) is applied here.
 * Geography is the zone's current place in the hierarchy.
 */
object FinalSubmitZoneLogReport : ReportHandler {
    override val roles = LOG_ROLES
    override val definition = definition(
        "final-submit-zone-log", "Final Submit Log", "day_control", "zone",
        listOf(
            col("wing_code", "WING CODE", "string"), col("wing", "WING", "string"), col("division_code", "DIVISION CODE", "string"), col("division", "DIVISION", "string"),
            col("territory_code", "TERRITORY CODE", "string"), col("territory", "TERRITORY", "string"), col("house_code", "HOUSE CODE", "string"), col("house", "HOUSE", "string"),
            col("zone_code", "ZONE CODE", "string"), col("zone", "ZONE", "string"), col("submit_status", "SUBMIT STATUS", "string"),
            col("max_time", "MAX TIME", "string"), col("min_time", "MIN TIME", "string"), col("submit_count", "COUNT", "integer", unit = "events"), col("submit_type", "SUBMIT TYPE", "string"),
        ),
        listOf("period", "geo", "submit_status"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT w.code AS wing_code, w.name AS wing, d.code AS division_code, d.name AS division, t.code AS territory_code, t.name AS territory, h.code AS house_code, h.name AS house,
               z.code AS zone_code, z.name AS zone, CASE WHEN coalesce(f.is_effective, false) THEN 'Done' ELSE 'Not Done' END AS submit_status,
               ${clock("f.last_submitted_at")} AS max_time, ${clock("f.first_submitted_at")} AS min_time, coalesce(f.submits, 0)::int AS submit_count,
               CASE WHEN f.zone_id IS NULL THEN NULL WHEN f.reopened_now THEN 'Re-opened' WHEN f.submits > 1 THEN 'Re-opened and resubmitted'
                    WHEN f.first_via = 'job' THEN 'Auto' ELSE 'Manual' END AS submit_type
          FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id
          LEFT JOIN app.house h ON h.id = z.house_id
          LEFT JOIN dw.v_final_submit_log f ON f.zone_id = z.id AND f.business_date = $DAY_EXPR
         WHERE z.status = 'active' AND ${ctx.zoneClause("z.id")}
           AND (:ss = 'all' OR (:ss = 'done' AND coalesce(f.is_effective, false)) OR (:ss = 'not_done' AND NOT coalesce(f.is_effective, false)))
        """,
        mapOf("ss" to ctx.query.submit_status),
    )
}

internal object LogReports {
    val all: List<ReportHandler> = listOf(DownloadUploadLogReport, FinalSubmitZoneLogReport)
}
