package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.contract.Role
import java.time.LocalDate

/**
 * `astha-gift-choice` (the vendor's Astha Gift Choice Report, WEB-S-46, lane money-offers-programmes D-MONEY-06): the Astha outlets with the gift their TSO or SR chose for the quarter,
 * one row per enrolled outlet and quarter. The filters are the geography and the period (the quarters the period touches, by `cfg.astha.quarter_start_month`, default 1) and the
 * Gift Status filter `gift_status` (all, yes, no): Yes is an outlet with a chosen gift, No an enrolled outlet with none yet.
 *
 * Columns: the geography codes and names down to the zone, route, outlet code and name, tier (the assignment's, else the enrolment's), quarter, gift (its English name), chosen at, locked
 * (the hand-over photo locked it). No phone number is carried (the owner's brief: the report is about gifts, not contacts).
 *
 * Source: `app.programme_enrolment` of an Astha programme overlapping the period, joined to `app.gift_assignment` of the quarter. Scope is the route's zone and route under the caller's reach
 * (server-side from the token, as for every report); not for BRAND (a programme report is not about a product) nor for SR, AMO and SUPPORT.
 */
object AsthaGiftChoiceReport : ReportHandler {
    override val roles = REPORT_ROLES - Role.BRAND
    override val definition = definition(
        "astha-gift-choice", "Astha Gift Choice", "outlet", "outlet x quarter",
        listOf(
            col("sl", "SL", "integer"), col("wing_code", "Wing Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division Code", "string"), col("division", "Division", "string"),
            col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"), col("zone_code", "Zone Code", "string"), col("zone", "Zone", "string"),
            col("route_code", "Route Code", "string"), col("route", "Route", "string"), col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"),
            col("tier", "Tier", "string"), col("quarter", "Quarter", "string"), col("gift", "Gift", "string"), col("chosen_at", "Chosen At", "timestamp"), col("locked", "Locked", "string"),
        ),
        listOf("period", "geo", "gift_status"),
        bn = "আস্থা গিফট নির্বাচন",
    )

    override val defaultSort: List<Pair<String, String>> = listOf("territory_code" to "asc", "route_code" to "asc", "outlet_code" to "asc", "quarter" to "asc")

    /** The quarter labels the period touches, month by month (a period is at most a few years: the loop is bounded). */
    internal fun quarters(from: LocalDate, to: LocalDate, startMonth: Int): List<String> {
        val out = linkedSetOf<String>()
        var m = from.withDayOfMonth(1)
        var n = 0
        while (!m.isAfter(to) && n++ < 120) { out += AsthaQuarter.of(m, startMonth).label; m = m.plusMonths(1) }
        return out.toList()
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val labels = quarters(ctx.from, ctx.to, ctx.asthaStartMonth)
        return SqlSpec(
            """
            SELECT (row_number() OVER (ORDER BY t.code, r.code, o.code, q.label))::int AS sl,
                   w.code AS wing_code, w.name AS wing, dv.code AS division_code, dv.name AS division, t.code AS territory_code, t.name AS territory, z.code AS zone_code, z.name AS zone,
                   r.code AS route_code, r.name AS route, o.code AS outlet_code, o.name AS outlet_name,
                   coalesce(a.tier_code, e.tier_code) AS tier, q.label AS quarter, g.name_en AS gift, a.chosen_at AS chosen_at,
                   CASE WHEN a.locked_at IS NOT NULL THEN 'Yes' ELSE 'No' END AS locked
              FROM app.programme p
              JOIN LATERAL (
                     SELECT DISTINCT ON (x.outlet_id) x.outlet_id, x.tier_code FROM app.programme_enrolment x
                      WHERE x.programme_id = p.id AND x.valid_from <= CAST(:to AS date) AND (x.valid_to IS NULL OR x.valid_to > CAST(:from AS date))
                      ORDER BY x.outlet_id, x.valid_from DESC) e ON true
              JOIN app.outlet o ON o.id = e.outlet_id
              JOIN app.route r ON r.id = o.route_id JOIN app.zone z ON z.id = r.zone_id
              JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id JOIN app.wing w ON w.id = dv.wing_id
              CROSS JOIN unnest(string_to_array(CAST(:quarters AS text), ',')) AS q(label)
              LEFT JOIN app.gift_assignment a ON a.programme_id = p.id AND a.outlet_id = e.outlet_id AND a.quarter = q.label
              LEFT JOIN app.gift g ON g.id = a.gift_id
             WHERE p.kind = 'astha' AND ${ctx.zoneClause("r.zone_id")} AND ${ctx.routeClause("r.id")}
               AND (:gs = 'all' OR (:gs = 'yes' AND a.gift_id IS NOT NULL) OR (:gs = 'no' AND a.id IS NULL))
            """,
            mapOf("quarters" to labels.joinToString(","), "gs" to ctx.query.gift_status), // a comma list: the engine binds only Long arrays
        )
    }
}
