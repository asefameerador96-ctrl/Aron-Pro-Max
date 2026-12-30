package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import java.time.LocalDate
import java.util.UUID

/**
 * The report rows of many route-days of ONE date in one set of statements, for the test-history load only (D-TEST-HISTORY-03). [Aggregator.rebuildRouteDay] is written for one
 * route-day that a phone just changed; a loaded wing-day has 800 of them, and one by one they cost ten minutes.
 *
 * It takes only the PLAIN route-days ([plain]): every visit and memo comes from the load's own batch, and nothing else happened on them (no Web Entry, stock movement, due
 * collection, position fix, approved exception or open risk signal). For those the rules of the per-route rebuild reduce to the statements below; every other route-day goes
 * through the per-route rebuild. TestHistoryLoadTest compares both ways row by row over every table written here.
 *
 * The origin and line triggers of the written tables do not run inside the caller's transaction (the switch ends with it) and their columns are filled here by the same rules.
 * The caller needs the administrator's right to set `session_replication_role`; the app's worker never calls this.
 */
object RouteDayBulk {
    /** The routes of [routes] whose [date] holds nothing but rows of [batch]. */
    fun plain(h: Handle, date: LocalDate, batch: UUID, routes: Collection<Long>): List<Long> = h.createQuery(
        """
        SELECT r.id FROM app.route r WHERE r.id = ANY(:rs)
           AND r.id NOT IN (SELECT route_id FROM app.visit WHERE business_date = :d AND route_id = ANY(:rs) AND first_batch_uuid IS DISTINCT FROM :b)
           AND r.id NOT IN (SELECT route_id FROM app.memo WHERE business_date = :d AND route_id = ANY(:rs) AND first_batch_uuid IS DISTINCT FROM :b)
           AND NOT EXISTS (SELECT 1 FROM app.web_entry_route_day x WHERE x.route_id = r.id AND x.business_date = :d)
           AND NOT EXISTS (SELECT 1 FROM app.stock_movement x WHERE x.route_id = r.id AND x.business_date = :d)
           AND NOT EXISTS (SELECT 1 FROM app.due_collection x WHERE x.route_id = r.id AND x.business_date = :d)
           AND NOT EXISTS (SELECT 1 FROM app.geo_fix x WHERE x.route_id = r.id AND x.business_date = :d)
           AND NOT EXISTS (SELECT 1 FROM app.day_exception e WHERE e.status = 'approved' AND e.voided_at IS NULL AND r.id = ANY (e.route_ids) AND :d BETWEEN e.from_date AND e.to_date)
           AND r.id NOT IN (SELECT v.route_id FROM app.visit v WHERE v.business_date = :d AND v.route_id = ANY(:rs)
                               AND v.user_id IN (SELECT user_id FROM app.risk_signal WHERE business_date = :d AND status IN ('open','confirmed') AND user_id IS NOT NULL))
           -- a target nobody froze is counted from the placement history: the per-route rebuild does that
           AND NOT EXISTS (SELECT 1 FROM app.route_day rd WHERE rd.route_id = r.id AND rd.business_date = :d AND rd.planned AND rd.target_outlets = 0 AND rd.target_frozen_at IS NULL)
         ORDER BY 1
        """,
    ).bindArray("rs", Long::class.javaObjectType, routes.toList()).bind("d", date).bind("b", batch).mapTo(Long::class.java).list()

    /** Refreshes only the SR Efficiency rows of [routes] on [date] from the facts already built: for days written before a rule of that sheet changed. */
    fun efficiency(h: Handle, date: LocalDate, routes: Collection<Long>): Int {
        if (routes.isEmpty()) return 0
        val wm = h.createQuery("SELECT coalesce(max(id), 0) FROM app.domain_event").mapTo(Long::class.java).one()
        fun bound(sql: String) = h.createUpdate(sql).bind("d", date).bindArray("rs", Long::class.javaObjectType, routes.toList())
        bound(SrEfficiencyDay.clearSql("= ANY(:rs)")).execute()
        return bound(SrEfficiencyDay.fillSql("= ANY(:rs)")).bind("wm", wm).execute()
    }

    /** Rebuilds the route-days of [routes] (all [plain]) on [date]; returns the zones whose zone-day must follow. */
    fun rebuild(h: Handle, date: LocalDate, routes: Collection<Long>): Set<Long> {
        if (routes.isEmpty()) return emptySet()
        // The triggers are off for this transaction only and without a lock on the tables, so several dates can be built side by side.
        h.execute("SET LOCAL session_replication_role = 'replica'")
        h.execute(WHOLE_DAY)
        val wm = h.createQuery("SELECT coalesce(max(id), 0) FROM app.domain_event").mapTo(Long::class.java).one()
        fun run(sql: String) = h.createUpdate(sql).also {
            if (":d" in sql) it.bind("d", date)
            if (":wm" in sql) it.bind("wm", wm)
            if (":rs" in sql) it.bindArray("rs", Long::class.javaObjectType, routes.toList())
        }.execute()
        STAGE.forEach { run(it) }
        val zones = h.createQuery("SELECT zone_id FROM bk_r WHERE zone_id IS NOT NULL UNION SELECT a.zone_id FROM dw.agg_daily_route a JOIN bk_r r ON r.route_id = a.route_id WHERE a.business_date = :d")
            .bind("d", date).mapTo(Long::class.java).set()
        // Looking for the fact rows of 28,000 calls one by one costs more than writing them. A route-day without its own report row was never built and has none.
        val built = h.createQuery("SELECT EXISTS (SELECT 1 FROM dw.agg_daily_route a JOIN bk_r r ON r.route_id = a.route_id WHERE a.business_date = :d)").bind("d", date).mapTo(Boolean::class.java).one()
        (if (built) CLEAR_FACTS + CLEAR else CLEAR).forEach { run(it) }
        FILL.forEach { run(it) }
        run(SrEfficiencyDay.clearSql("= ANY(:rs)")); run(SrEfficiencyDay.fillSql("= ANY(:rs)"))
        run(RouteCategoryDay.clearSql("= ANY(:rs)")); run(RouteCategoryDay.fillSql("= ANY(:rs)")); run(RouteCategoryDay.callsSql("= ANY(:rs)"))
        h.execute("SET LOCAL session_replication_role = 'origin'")
        run(Aggregator.attendanceSql("= ANY(:rs)"))
        listOf("bk_r", "bk_v", "bk_m", "bk_l", "bk_s", "bk_o", "bk_u").forEach { h.execute("DROP TABLE $it") }
        return zones
    }

    /**
     * A date the statistics have not seen yet is estimated at one row, and a row-by-row join over the 300,000 calls of a day then runs for half an hour instead of seconds
     * (seen on pre-prod, 2026-12-30). Whole days are always joined by hash or merge.
     */
    const val WHOLE_DAY = "SET LOCAL enable_nestloop = off"

    private const val ACTIVE = "(m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL)"
    private const val DONE = "(v.visit_kind = 'sr_call' AND v.voided_at IS NULL AND v.outcome_code IS NOT NULL AND v.outcome_code NOT IN ('abandoned', 'not_reached'))"

    private val STAGE = listOf(
        """CREATE TEMP TABLE bk_v ON COMMIT DROP AS SELECT v.* FROM app.visit v WHERE v.business_date = :d AND v.route_id = ANY(:rs)""",
        """CREATE TEMP TABLE bk_m ON COMMIT DROP AS SELECT m.*, $ACTIVE AS live FROM app.memo m WHERE m.business_date = :d AND m.route_id = ANY(:rs)""",
        "ANALYZE bk_v", "ANALYZE bk_m",
        """CREATE TEMP TABLE bk_l ON COMMIT DROP AS
           SELECT l.*, m.route_id AS m_route, m.outlet_id AS m_outlet, m.user_id AS m_user, m.live, CASE WHEN m.voided_at IS NOT NULL THEN 'voided' ELSE m.status END AS m_status
             FROM bk_m m JOIN app.memo_line l ON l.memo_client_uuid = m.client_uuid AND l.business_date = m.business_date AND l.business_date = :d""",
        "ANALYZE bk_l",
        // the origin of a route-day row: its route and every memo and visit of the route-day (dw.stamp_agg_origin; the other sources are empty on a plain route-day)
        """CREATE TEMP TABLE bk_r ON COMMIT DROP AS
           SELECT r.id AS route_id, coalesce(app.route_zone_on(r.id, :d), r.zone_id) AS zone_id, dw.geo_key_on(r.id, :d) AS geo_key,
                  coalesce(GREATEST(r.data_origin, (SELECT max(m.data_origin) FROM bk_m m WHERE m.route_id = r.id), (SELECT max(v.data_origin) FROM bk_v v WHERE v.route_id = r.id)), 'production') AS origin
             FROM app.route r WHERE r.id = ANY(:rs)""",
        """CREATE TEMP TABLE bk_s ON COMMIT DROP AS
           SELECT s.id AS sku_id, coalesce(ph.variant_id, s.variant_id) AS variant_id, coalesce(ph.brand_id, b.id) AS brand_id, coalesce(ph.segment_id, b.parent_id) AS segment_id,
                  coalesce(ph.category_code, s.category_code) AS category
             FROM app.sku s LEFT JOIN app.product_node v ON v.id = s.variant_id LEFT JOIN app.product_node b ON b.id = v.parent_id
             ${Aggregator.PRODUCT_ON}""",
        """CREATE TEMP TABLE bk_o ON COMMIT DROP AS
           SELECT o.id AS outlet_id, o.route_id, o.data_origin AS outlet_origin, r.data_origin AS route_origin, dw.outlet_key_on(o.id, :d) AS outlet_key
             FROM (SELECT outlet_id FROM bk_v UNION SELECT outlet_id FROM bk_m) k JOIN app.outlet o ON o.id = k.outlet_id LEFT JOIN app.route r ON r.id = o.route_id""",
        """CREATE TEMP TABLE bk_u ON COMMIT DROP AS SELECT k.user_id, dw.user_key_on(k.user_id, :d) AS user_key FROM (SELECT user_id FROM bk_v UNION SELECT user_id FROM bk_m) k""",
        "ANALYZE bk_r", "ANALYZE bk_o", "ANALYZE bk_u",
    )

    private val CLEAR_FACTS = listOf(
        "DELETE FROM dw.fact_memo_line x USING bk_m m WHERE x.memo_client_uuid = m.client_uuid AND x.business_date = :d",
        "DELETE FROM dw.fact_memo x USING bk_m m WHERE x.memo_client_uuid = m.client_uuid AND x.business_date = :d",
        "DELETE FROM dw.fact_visit x USING bk_v v WHERE x.visit_client_uuid = v.client_uuid AND x.business_date = :d",
    )
    private val CLEAR = listOf(
        "DELETE FROM dw.agg_daily_outlet x USING bk_o o WHERE x.outlet_id = o.outlet_id AND x.business_date = :d",
    ) + listOf("agg_daily_route", "agg_daily_route_sku", "agg_daily_route_brand", "agg_daily_route_segment", "agg_daily_route_variant", "agg_daily_outlet_sku", "route_last_position")
        .map { "DELETE FROM dw.$it x USING bk_r r WHERE x.route_id = r.route_id AND x.business_date = :d" }

    private fun rollup(table: String, key: String, gross: Boolean) = """
        INSERT INTO dw.$table (business_date, route_id, $key, memo_count, sold_qty_base${if (gross) ", gross_mtk" else ""}, last_event_id, updated_at, data_origin)
        SELECT :d, l.m_route, s.$key, count(DISTINCT l.memo_client_uuid), coalesce(sum(l.qty_base), 0)${if (gross) ", coalesce(sum(l.gross_mtk), 0)" else ""}, :wm, now(), r.origin
          FROM bk_l l JOIN bk_s s ON s.sku_id = l.sku_id JOIN bk_r r ON r.route_id = l.m_route
         WHERE l.live AND l.voided_at IS NULL AND l.line_kind = 'sale' AND s.$key IS NOT NULL
         GROUP BY l.m_route, s.$key, r.origin"""

    private val FILL = listOf(
        """INSERT INTO dw.fact_visit (business_date, visit_client_uuid, user_id, route_id, zone_id, outlet_id, visit_kind, opened_at, ended_at, outcome_code, call_declined, device_verdict,
                  server_verdict, geo_action, distance_m, is_mock, planned, voided, entry_source, entered_by_user_id, last_event_id, updated_at, geo_key, outlet_key, user_key, radius_m, outlet_lat,
                  outlet_lng, fix_lat, fix_lng, force_photo_uuid, force_sale_reason, zero_sale_reason_code, call_photo_uuid, completed, data_origin)
           SELECT v.business_date, v.client_uuid, v.user_id, v.route_id, r.zone_id, v.outlet_id, v.visit_kind, v.opened_at, v.ended_at, v.outcome_code, v.call_declined, v.verdict,
                  v.server_verdict, v.geo_action, v.distance_m, (v.fix_is_mock IS TRUE OR v.verdict = 'mocked'), v.planned, v.voided_at IS NOT NULL, v.entry_source, v.entered_by_user_id, :wm, now(),
                  r.geo_key, o.outlet_key, u.user_key, v.radius_m_used, v.outlet_lat, v.outlet_lng, v.fix_lat, v.fix_lng, v.force_photo_uuid, v.force_sale_reason, v.zero_sale_reason_code,
                  v.call_photo_uuid, $DONE, v.data_origin
             FROM bk_v v JOIN bk_r r ON r.route_id = v.route_id JOIN bk_o o ON o.outlet_id = v.outlet_id JOIN bk_u u ON u.user_id = v.user_id""",
        """INSERT INTO dw.fact_memo (business_date, memo_client_uuid, memo_no, user_id, route_id, zone_id, outlet_id, status, committed_at, line_count, gross_mtk, offer_discount_mtk, drp_discount_mtk,
                  qc_deduction_mtk, net_mtk, paid_mtk, due_mtk, is_credit, captured_offline, received_at, entry_source, entered_by_user_id, last_event_id, updated_at, geo_key, outlet_key, user_key, data_origin)
           SELECT m.business_date, m.client_uuid, m.memo_no, m.user_id, m.route_id, r.zone_id, m.outlet_id, CASE WHEN m.voided_at IS NOT NULL THEN 'voided' ELSE m.status END, m.committed_at, m.line_count,
                  m.gross_mtk, m.offer_discount_mtk, m.drp_discount_mtk, m.qc_deduction_mtk, m.net_mtk, m.paid_mtk, m.due_mtk, m.is_credit, m.captured_offline, m.received_at, m.entry_source,
                  m.entered_by_user_id, :wm, now(), r.geo_key, o.outlet_key, u.user_key, m.data_origin
             FROM bk_m m JOIN bk_r r ON r.route_id = m.route_id JOIN bk_o o ON o.outlet_id = m.outlet_id JOIN bk_u u ON u.user_id = m.user_id""",
        """INSERT INTO dw.fact_memo_line (business_date, line_client_uuid, memo_client_uuid, line_no, user_id, route_id, outlet_id, sku_id, line_kind, qty_entered, unit_entered, pack_factor, qty_base,
                  price_type, base_price_mtk, price_per_qty, gross_mtk, offer_id, voided, memo_status, data_origin)
           SELECT l.business_date, l.client_uuid, l.memo_client_uuid, l.line_no, l.m_user, l.m_route, l.m_outlet, l.sku_id, l.line_kind, l.qty_entered, l.unit_entered, l.pack_factor, l.qty_base,
                  l.price_type, l.base_price_mtk, l.price_per_qty, l.gross_mtk, l.offer_id, l.voided_at IS NOT NULL, l.m_status, l.data_origin FROM bk_l l""",
        """WITH vis AS (SELECT v.route_id, count(DISTINCT v.outlet_id) FILTER (WHERE v.outcome_code IS DISTINCT FROM 'abandoned') AS visited, count(*) AS n,
                               count(*) FILTER (WHERE coalesce(v.server_verdict, v.verdict) = 'in_range') AS geo, count(*) FILTER (WHERE v.geo_action = 'force_sale') AS forced,
                               count(*) FILTER (WHERE v.fix_is_mock IS TRUE OR v.verdict = 'mocked') AS mock, count(*) FILTER (WHERE $DONE) AS done,
                               count(*) FILTER (WHERE $DONE AND coalesce(v.server_verdict, v.verdict) = 'in_range') AS done_geo
                          FROM bk_v v WHERE v.visit_kind = 'sr_call' AND v.voided_at IS NULL GROUP BY v.route_id),
           mm AS (SELECT m.route_id, count(DISTINCT m.outlet_id) AS outlets, count(*) AS n, sum(m.gross_mtk) AS gross, sum(m.offer_discount_mtk) AS offer, sum(m.drp_discount_mtk) AS drp,
                         sum(m.qc_deduction_mtk) AS qc, sum(m.net_mtk) AS net, sum(m.paid_mtk) AS paid, sum(m.due_mtk) AS due, min(m.committed_at) AS f, max(m.committed_at) AS l
                    FROM bk_m m WHERE m.live GROUP BY m.route_id),
           ev AS (SELECT e.route_id, e.user_id, e.captured_at FROM app.attendance_event e WHERE e.kind = 'check_in' AND e.voided_at IS NULL AND e.business_date = :d),
           ci AS (SELECT x.route_id, min(x.captured_at) AS at FROM (
                    SELECT ev.route_id, ev.captured_at FROM ev WHERE ev.route_id IS NOT NULL
                    UNION ALL SELECT ra.route_id, ev.captured_at FROM ev JOIN app.route_assignment ra ON ra.user_id = ev.user_id AND ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d) WHERE ev.route_id IS NULL
                    UNION ALL SELECT rd.route_id, ev.captured_at FROM ev JOIN app.route_day rd ON rd.acting_user_id = ev.user_id AND rd.business_date = :d WHERE ev.route_id IS NULL) x GROUP BY x.route_id)
           INSERT INTO dw.agg_daily_route (business_date, route_id, zone_id, planned, exception_approved, day_state, logged_in_at, sales_submitted_at, final_submitted_at, target_outlets, visited_outlets,
                  successful_calls, visits, geo_valid_visits, force_sale_visits, mock_visits, suspicious_visits, active_memo_count, gross_mtk, offer_discount_mtk, drp_discount_mtk, qc_deduction_mtk,
                  net_mtk, paid_mtk, due_mtk, dues_collected_mtk, late_rows_after_final, last_event_id, updated_at, downloaded_at, completed_calls, completed_geo_valid_calls, first_sale_at, last_sale_at,
                  checked_in_at, data_origin)
           SELECT :d, r.route_id, r.zone_id, coalesce(rd.planned, false), false, coalesce(rd.state, 'not_started'), rd.logged_in_at, rd.sales_submitted_at, rd.final_submitted_at, coalesce(rd.target_outlets, 0),
                  coalesce(vis.visited, 0), coalesce(mm.outlets, 0), coalesce(vis.n, 0), coalesce(vis.geo, 0), coalesce(vis.forced, 0), coalesce(vis.mock, 0), 0, coalesce(mm.n, 0), coalesce(mm.gross, 0),
                  coalesce(mm.offer, 0), coalesce(mm.drp, 0), coalesce(mm.qc, 0), coalesce(mm.net, 0), coalesce(mm.paid, 0), coalesce(mm.due, 0), 0, coalesce(rd.late_rows_after_final, 0), :wm, now(),
                  CASE WHEN rd.bundle_count > 0 THEN coalesce(rd.target_frozen_at, rd.last_bundle_at) END, coalesce(vis.done, 0), coalesce(vis.done_geo, 0), mm.f, mm.l, ci.at, r.origin
             FROM bk_r r LEFT JOIN app.route_day rd ON rd.route_id = r.route_id AND rd.business_date = :d LEFT JOIN vis ON vis.route_id = r.route_id LEFT JOIN mm ON mm.route_id = r.route_id
             LEFT JOIN ci ON ci.route_id = r.route_id""",
        """INSERT INTO dw.agg_daily_route_sku (business_date, route_id, sku_id, sold_qty_base, free_qty_base, issued_qty_base, returned_qty_base, gross_mtk, memo_count, last_event_id, updated_at, data_origin)
           SELECT :d, l.m_route, l.sku_id, coalesce(sum(l.qty_base) FILTER (WHERE l.line_kind = 'sale'), 0), coalesce(sum(l.qty_base) FILTER (WHERE l.line_kind <> 'sale'), 0), 0, 0,
                  coalesce(sum(l.gross_mtk) FILTER (WHERE l.line_kind = 'sale'), 0), count(DISTINCT l.memo_client_uuid) FILTER (WHERE l.line_kind = 'sale'), :wm, now(), r.origin
             FROM bk_l l JOIN bk_r r ON r.route_id = l.m_route WHERE l.live AND l.voided_at IS NULL GROUP BY l.m_route, l.sku_id, r.origin""",
        rollup("agg_daily_route_brand", "brand_id", true), rollup("agg_daily_route_segment", "segment_id", true), rollup("agg_daily_route_variant", "variant_id", false),
        // one row per outlet across ALL routes of the date, like the per-route rebuild
        """WITH vis AS (SELECT v.outlet_id, bool_or(v.outcome_code IS DISTINCT FROM 'abandoned') AS visited, bool_or(coalesce(v.server_verdict, v.verdict) = 'in_range') AS geo
                          FROM app.visit v JOIN bk_o o ON o.outlet_id = v.outlet_id WHERE v.business_date = :d AND v.visit_kind = 'sr_call' AND v.voided_at IS NULL GROUP BY v.outlet_id),
           vor AS (SELECT v.outlet_id, max(v.data_origin) AS origin FROM app.visit v JOIN bk_o o ON o.outlet_id = v.outlet_id WHERE v.business_date = :d GROUP BY v.outlet_id),
           m0 AS MATERIALIZED (SELECT m.client_uuid, m.outlet_id, m.net_mtk, m.due_mtk, m.data_origin, $ACTIVE AS live FROM app.memo m JOIN bk_o o ON o.outlet_id = m.outlet_id WHERE m.business_date = :d),
           mm AS (SELECT outlet_id, count(*) FILTER (WHERE live) AS n, sum(net_mtk) FILTER (WHERE live) AS net, sum(due_mtk) FILTER (WHERE live) AS due, max(data_origin) AS origin FROM m0 GROUP BY outlet_id),
           q AS (SELECT m.outlet_id, sum(l.qty_base) FILTER (WHERE s.category = 'cigarette') AS cig, sum(l.qty_base) FILTER (WHERE s.category = 'bidi') AS bidi,
                        sum(l.qty_base) FILTER (WHERE s.category = 'lighter') AS lighter, sum(l.qty_base) FILTER (WHERE s.category = 'match') AS match
                   FROM m0 m JOIN app.memo_line l ON l.memo_client_uuid = m.client_uuid AND l.business_date = :d JOIN bk_s s ON s.sku_id = l.sku_id
                  WHERE m.live AND l.voided_at IS NULL AND l.line_kind = 'sale' GROUP BY m.outlet_id),
           dc AS (SELECT c.outlet_id, sum(c.amount_mtk) FILTER (WHERE c.voided_at IS NULL) AS amt, max(c.data_origin) AS origin FROM app.due_collection c JOIN bk_o o ON o.outlet_id = c.outlet_id WHERE c.business_date = :d GROUP BY c.outlet_id)
           INSERT INTO dw.agg_daily_outlet (business_date, outlet_id, route_id, visited, geo_valid, active_memo_count, cigarette_sold_sticks, bidi_sold_sticks, lighter_sold_pieces, match_sold_dozens, net_mtk,
                  due_mtk, dues_collected_mtk, last_event_id, updated_at, data_origin)
           SELECT :d, o.outlet_id, o.route_id, coalesce(vis.visited, false), coalesce(vis.geo, false), coalesce(mm.n, 0), coalesce(q.cig, 0), coalesce(q.bidi, 0), coalesce(q.lighter, 0), coalesce(q.match, 0),
                  coalesce(mm.net, 0), coalesce(mm.due, 0), coalesce(dc.amt, 0), :wm, now(), coalesce(GREATEST(o.outlet_origin, o.route_origin, mm.origin, vor.origin, dc.origin), 'production')
             FROM bk_o o LEFT JOIN vis USING (outlet_id) LEFT JOIN vor USING (outlet_id) LEFT JOIN mm USING (outlet_id) LEFT JOIN q USING (outlet_id) LEFT JOIN dc USING (outlet_id)""",
        // the row's own route is the selling route here, so its origin is the outlet's, that route's and those of the outlet-day's records
        """INSERT INTO dw.agg_daily_outlet_sku (business_date, route_id, outlet_id, sku_id, sold_qty_base, memo_count, last_event_id, updated_at, data_origin)
           SELECT :d, x.m_route, x.m_outlet, x.sku_id, x.q, x.n, :wm, now(), GREATEST(a.data_origin, o.outlet_origin, sr.data_origin)
             FROM (SELECT l.m_route, l.m_outlet, l.sku_id, coalesce(sum(l.qty_base), 0) AS q, count(DISTINCT l.memo_client_uuid) AS n FROM bk_l l
                    WHERE l.live AND l.voided_at IS NULL AND l.line_kind = 'sale' GROUP BY 1, 2, 3) x
             JOIN bk_o o ON o.outlet_id = x.m_outlet JOIN app.route sr ON sr.id = x.m_route JOIN dw.agg_daily_outlet a ON a.outlet_id = x.m_outlet AND a.business_date = :d""",
    )
}
