package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * Rebuilds `dw` facts and aggregates from the transaction tables (docs/24 s6.3, s12.4). Every rebuild is a pure
 * function of the source rows of one route-day or zone-day, written with upserts and delete-then-insert inside one
 * transaction, so running it twice, or after a late batch, gives the same numbers (F-SYS-015). Source rows are
 * immutable (status flips excepted), which is what makes recompute safe. Money is bigint milli-taka, quantities
 * base units, every key the Dhaka business date.
 *
 * As-was attribution (data-architecture review High 1, D-REPORTS-ASWAS-01): a rebuilt day is attributed to the zone, product tree,
 * category, outlet class and user role AS THEY WERE on its business date, never to today's master data. The zone comes from the
 * route's zone history (`app.route_zone_on`, the history that also stamps the capture rows, V0042). One route-day is one zone, so the facts,
 * the route-day and the zone-day always agree (a move during the day is effective for the whole date); the product tree, the geography above the zone and the
 * user role come from the V0119 history (`dw.v_dim_product_history`, `app.zone_history`, `dw.v_dim_user_history`). Only a row with no
 * history at all (older than the history tables) falls back to the master's current value.
 */
object Aggregator {
    internal const val ACTIVE_MEMO = "m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL"

    /**
     * Joins the SKU's tree as of `:d` (V0119 `dw.v_dim_product_history`) beside `app.sku s`: `ph.variant_id|brand_id|segment_id|category_code`.
     * No row (a SKU older than the history) leaves `ph` null and the caller falls back to the current master with coalesce.
     */
    internal const val PRODUCT_ON = """LEFT JOIN LATERAL (SELECT x.variant_id, x.brand_id, x.segment_id, x.category_code FROM dw.v_dim_product_history x
                 WHERE x.sku_id = s.id AND (x.valid_from IS NULL OR x.valid_from <= :d) AND (x.valid_to IS NULL OR x.valid_to > :d) LIMIT 1) ph ON true"""

    /** The zone a route belonged to on [date] (`app.route_zone_history`), else its current zone; null for an unknown route. */
    fun zoneOn(h: Handle, routeId: Long, date: LocalDate): Long? =
        h.createQuery("SELECT coalesce(app.route_zone_on(r.id, :d), r.zone_id) FROM app.route r WHERE r.id = :r")
            .bind("r", routeId).bind("d", date).mapTo(Long::class.java).findOne().orElse(null)

    /** Highest outbox event id at the time of the rebuild; stamped into `last_event_id` so a row shows how fresh it is. */
    private fun watermark(h: Handle): Long =
        h.createQuery("SELECT coalesce(max(id), 0) FROM app.domain_event").mapTo(Long::class.java).one()

    /**
     * Full refresh of the four dimensions from master data; idempotent upserts. Outlets and users write only the rows that are new or differ (D-DIM-REFRESH-01): the
     * worker runs this every ten minutes, and rewriting 739,000 unchanged outlets each time kept a processor busy for two minutes and doubled the table.
     */
    fun refreshDimensions(h: Handle) {
        h.execute(
            """
            INSERT INTO dw.dim_geo (route_id, route_code, route_name, route_kind, visit_kind, zone_id, zone_name, territory_id, territory_name,
                                    division_id, division_name, wing_id, wing_name, status, updated_at)
            SELECT r.id, r.code, r.name, r.kind, r.visit_kind, z.id, z.name, t.id, t.name, d.id, d.name, w.id, w.name, r.status, now()
              FROM app.route r JOIN app.zone z ON z.id = r.zone_id JOIN app.territory t ON t.id = z.territory_id
              JOIN app.division d ON d.id = t.division_id JOIN app.wing w ON w.id = d.wing_id
            ON CONFLICT (route_id) DO UPDATE SET route_code = excluded.route_code, route_name = excluded.route_name, route_kind = excluded.route_kind,
              visit_kind = excluded.visit_kind, zone_id = excluded.zone_id, zone_name = excluded.zone_name, territory_id = excluded.territory_id,
              territory_name = excluded.territory_name, division_id = excluded.division_id, division_name = excluded.division_name,
              wing_id = excluded.wing_id, wing_name = excluded.wing_name, status = excluded.status, updated_at = now()
            """,
        )
        h.execute(
            """
            INSERT INTO dw.dim_product (sku_id, sku_code, short_name, base_unit, base_per_pack, variant_id, variant_name, brand_id, brand_name,
                                        segment_id, segment_name, category_id, category_name, category_code, updated_at)
            SELECT s.id, s.code, s.short_name, s.base_unit, s.base_per_pack, v.id, v.name, b.id, b.name, sg.id, sg.name, c.id, c.name,
                   coalesce(s.category_code, c.code, ''), now()
              FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
              JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id
            ON CONFLICT (sku_id) DO UPDATE SET sku_code = excluded.sku_code, short_name = excluded.short_name, base_unit = excluded.base_unit,
              base_per_pack = excluded.base_per_pack, variant_id = excluded.variant_id, variant_name = excluded.variant_name,
              brand_id = excluded.brand_id, brand_name = excluded.brand_name, segment_id = excluded.segment_id, segment_name = excluded.segment_name,
              category_id = excluded.category_id, category_name = excluded.category_name, category_code = excluded.category_code, updated_at = now()
            """,
        )
        h.execute(
            """
            INSERT INTO dw.dim_outlet (outlet_id, outlet_code, outlet_name, route_id, cluster_id, zone_id, channel, sub_channel_id, geo_class,
                                       outlet_kind, location_confirmed, status, updated_at)
            SELECT id, code, name, route_id, cluster_id, zone_id, channel, sub_channel_id, geo_class, outlet_kind, location_confirmed, status, now()
              FROM app.outlet o
             WHERE NOT EXISTS (SELECT 1 FROM dw.dim_outlet x WHERE x.outlet_id = o.id
               AND (x.outlet_code, x.outlet_name, x.route_id, x.cluster_id, x.zone_id, x.channel, x.sub_channel_id, x.geo_class, x.outlet_kind, x.location_confirmed, x.status)
                   IS NOT DISTINCT FROM (o.code, o.name, o.route_id, o.cluster_id, o.zone_id, o.channel, o.sub_channel_id, o.geo_class, o.outlet_kind, o.location_confirmed, o.status))
            ON CONFLICT (outlet_id) DO UPDATE SET outlet_code = excluded.outlet_code, outlet_name = excluded.outlet_name, route_id = excluded.route_id,
              cluster_id = excluded.cluster_id, zone_id = excluded.zone_id, channel = excluded.channel, sub_channel_id = excluded.sub_channel_id,
              geo_class = excluded.geo_class, outlet_kind = excluded.outlet_kind, location_confirmed = excluded.location_confirmed,
              status = excluded.status, updated_at = now()
            """,
        )
        h.execute(
            """
            INSERT INTO dw.dim_user (user_id, role, designation, home_zone_id, status, pilot, updated_at)
            SELECT id, role, designation, home_zone_id, status, pilot, now() FROM app.app_user u
             WHERE NOT EXISTS (SELECT 1 FROM dw.dim_user x WHERE x.user_id = u.id
               AND (x.role, x.designation, x.home_zone_id, x.status, x.pilot) IS NOT DISTINCT FROM (u.role, u.designation, u.home_zone_id, u.status, u.pilot))
            ON CONFLICT (user_id) DO UPDATE SET role = excluded.role, designation = excluded.designation, home_zone_id = excluded.home_zone_id,
              status = excluded.status, pilot = excluded.pilot, updated_at = now()
            """,
        )
        // Keys of recent facts written before their dimension row existed (a new outlet or user rebuilt before this refresh).
        for (t in listOf("fact_memo", "fact_visit")) h.execute(
            "UPDATE dw.$t SET geo_key = dw.geo_key_on(route_id, business_date), outlet_key = dw.outlet_key_on(outlet_id, business_date), user_key = dw.user_key_on(user_id, business_date) " +
                "WHERE business_date >= app.dhaka_date(now()) - 7 AND (geo_key IS NULL OR outlet_key IS NULL OR user_key IS NULL)",
        )
        if (DashboardSummaries.ready(h)) DashboardSummaries.refreshDimensions(h)
    }

    /**
     * Facts, then the route-day aggregates (route, sku, brand, segment, outlet). Returns the zones whose zone-day must be rebuilt: the
     * route's zone on [date] and, when the day was counted in another zone before, that zone. Empty for an unknown route.
     */
    fun rebuildRouteDay(h: Handle, routeId: Long, date: LocalDate, suspiciousThreshold: Int = DEFAULT_SUSPICIOUS_THRESHOLD): Set<Long> {
        val zoneId = zoneOn(h, routeId, date) ?: return emptySet()
        val previous = h.createQuery("SELECT zone_id FROM dw.agg_daily_route WHERE route_id = :r AND business_date = :d").bind("r", routeId).bind("d", date)
            .mapTo(Long::class.java).findOne().orElse(null)
        val wm = watermark(h)
        rebuildFacts(h, routeId, zoneId, date, wm)
        rebuildAggRoute(h, routeId, zoneId, date, wm, suspiciousThreshold)
        rebuildAggRouteSku(h, routeId, date, wm)
        rebuildAggRouteBrand(h, routeId, date, wm)
        rebuildAggRouteSegment(h, routeId, date, wm)
        rebuildAggOutlet(h, routeId, date, wm)
        rebuildAttendance(h, routeId, date, wm)
        rebuildGeoFixes(h, routeId, date, wm)
        if (DashboardSummaries.ready(h)) DashboardSummaries.rebuildRouteDay(h, routeId, date, wm)
        SrEfficiencyDay.rebuild(h, routeId, date, wm)   // after the summaries: they mark the completed calls
        RouteCategoryDay.rebuild(h, routeId, date, wm)
        // The phones of this route-day's users also changed their device-day (batches, rows, rejects).
        h.createUpdate(
            """
            SELECT app.mark_dirty('device_day_agg', d.device_id, :d, 'route_day_rebuilt')
              FROM (SELECT DISTINCT sb.device_id FROM app.sync_batch sb
                     WHERE (sb.received_at AT TIME ZONE 'Asia/Dhaka')::date = :d
                       AND sb.user_id IN (SELECT coalesce(rd.acting_user_id, rd.assigned_user_id) FROM app.route_day rd WHERE rd.route_id = :r AND rd.business_date = :d)) d
            """,
        ).bind("r", routeId).bind("d", date).execute()
        return setOfNotNull(zoneId, previous)
    }

    /** cfg.geo.suspicious_score_threshold default (docs/24 s9.5, s11.4). */
    const val DEFAULT_SUSPICIOUS_THRESHOLD = 50

    /**
     * The visit and memo facts of the route-day. D-SCALE-03 (scale audit finding 3): an existing fact row is written only when one of its
     * columns differs from the source (or its origin differs from its source row's, which the fact's origin trigger copies on a write). A rebuild
     * used to rewrite every visit and memo of the route-day, changed or not: a dead row and a WAL record each, many times a day, on the server
     * the phones write to. `last_event_id` and `updated_at` therefore say when the row last CHANGED, not when its route-day was last rebuilt.
     * A memo fact is also written when its lines differ from `dw.fact_memo_line` (a line that arrived after its memo, a voided line): the
     * line facts follow their memo through the fact's AFTER trigger (V0121), which only runs on a write of the memo fact.
     */
    private fun rebuildFacts(h: Handle, routeId: Long, zoneId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(
            """
            INSERT INTO dw.fact_visit AS f (business_date, visit_client_uuid, user_id, route_id, zone_id, outlet_id, visit_kind, opened_at, ended_at, outcome_code,
                                       call_declined, device_verdict, server_verdict, geo_action, distance_m, is_mock, planned, voided, entry_source, entered_by_user_id, last_event_id, updated_at,
                                       geo_key, outlet_key, user_key)
            SELECT v.business_date, v.client_uuid, v.user_id, v.route_id, :z, v.outlet_id, v.visit_kind, v.opened_at, v.ended_at, v.outcome_code,
                   v.call_declined, v.verdict, v.server_verdict, v.geo_action, v.distance_m, (v.fix_is_mock IS TRUE OR v.verdict = 'mocked'),
                   v.planned, v.voided_at IS NOT NULL, v.entry_source, v.entered_by_user_id, :wm, now(),
                   dw.geo_key_on(v.route_id, v.business_date), dw.outlet_key_on(v.outlet_id, v.business_date), dw.user_key_on(v.user_id, v.business_date)
              FROM app.visit v WHERE v.route_id = :r AND v.business_date = :d
            ON CONFLICT (visit_client_uuid, business_date) DO UPDATE SET user_id = excluded.user_id, route_id = excluded.route_id, zone_id = excluded.zone_id,
              outlet_id = excluded.outlet_id, visit_kind = excluded.visit_kind, opened_at = excluded.opened_at, ended_at = excluded.ended_at,
              outcome_code = excluded.outcome_code, call_declined = excluded.call_declined, device_verdict = excluded.device_verdict,
              server_verdict = excluded.server_verdict, geo_action = excluded.geo_action, distance_m = excluded.distance_m, is_mock = excluded.is_mock,
              planned = excluded.planned, voided = excluded.voided, entry_source = excluded.entry_source, entered_by_user_id = excluded.entered_by_user_id, last_event_id = excluded.last_event_id, updated_at = now(),
              geo_key = excluded.geo_key, outlet_key = excluded.outlet_key, user_key = excluded.user_key
            WHERE (f.user_id, f.route_id, f.zone_id, f.outlet_id, f.visit_kind, f.opened_at, f.ended_at, f.outcome_code, f.call_declined, f.device_verdict,
                   f.server_verdict, f.geo_action, f.distance_m, f.is_mock, f.planned, f.voided, f.entry_source, f.entered_by_user_id, f.geo_key, f.outlet_key, f.user_key)
                  IS DISTINCT FROM
                  (excluded.user_id, excluded.route_id, excluded.zone_id, excluded.outlet_id, excluded.visit_kind, excluded.opened_at, excluded.ended_at, excluded.outcome_code, excluded.call_declined, excluded.device_verdict,
                   excluded.server_verdict, excluded.geo_action, excluded.distance_m, excluded.is_mock, excluded.planned, excluded.voided, excluded.entry_source, excluded.entered_by_user_id, excluded.geo_key, excluded.outlet_key, excluded.user_key)
               OR f.data_origin IS DISTINCT FROM (SELECT s.data_origin FROM app.visit s WHERE s.client_uuid = excluded.visit_client_uuid AND s.business_date = excluded.business_date)
            """,
        ).bind("r", routeId).bind("z", zoneId).bind("d", date).bind("wm", wm).execute()
        h.createUpdate(
            """
            INSERT INTO dw.fact_memo AS f (business_date, memo_client_uuid, memo_no, user_id, route_id, zone_id, outlet_id, status, committed_at, line_count,
                                      gross_mtk, offer_discount_mtk, drp_discount_mtk, qc_deduction_mtk, net_mtk, paid_mtk, due_mtk, is_credit,
                                      captured_offline, received_at, entry_source, entered_by_user_id, last_event_id, updated_at, geo_key, outlet_key, user_key)
            SELECT m.business_date, m.client_uuid, m.memo_no, m.user_id, m.route_id, :z, m.outlet_id,
                   CASE WHEN m.voided_at IS NOT NULL THEN 'voided' ELSE m.status END, m.committed_at, m.line_count,
                   m.gross_mtk, m.offer_discount_mtk, m.drp_discount_mtk, m.qc_deduction_mtk, m.net_mtk, m.paid_mtk, m.due_mtk, m.is_credit,
                   m.captured_offline, m.received_at, m.entry_source, m.entered_by_user_id, :wm, now(),
                   dw.geo_key_on(m.route_id, m.business_date), dw.outlet_key_on(m.outlet_id, m.business_date), dw.user_key_on(m.user_id, m.business_date)
              FROM app.memo m WHERE m.route_id = :r AND m.business_date = :d
            ON CONFLICT (memo_client_uuid, business_date) DO UPDATE SET memo_no = excluded.memo_no, user_id = excluded.user_id, route_id = excluded.route_id,
              zone_id = excluded.zone_id, outlet_id = excluded.outlet_id, status = excluded.status, committed_at = excluded.committed_at,
              line_count = excluded.line_count, gross_mtk = excluded.gross_mtk, offer_discount_mtk = excluded.offer_discount_mtk,
              drp_discount_mtk = excluded.drp_discount_mtk, qc_deduction_mtk = excluded.qc_deduction_mtk, net_mtk = excluded.net_mtk,
              paid_mtk = excluded.paid_mtk, due_mtk = excluded.due_mtk, is_credit = excluded.is_credit, captured_offline = excluded.captured_offline,
              received_at = excluded.received_at, entry_source = excluded.entry_source, entered_by_user_id = excluded.entered_by_user_id, last_event_id = excluded.last_event_id, updated_at = now(),
              geo_key = excluded.geo_key, outlet_key = excluded.outlet_key, user_key = excluded.user_key
            WHERE (f.memo_no, f.user_id, f.route_id, f.zone_id, f.outlet_id, f.status, f.committed_at, f.line_count, f.gross_mtk, f.offer_discount_mtk, f.drp_discount_mtk,
                   f.qc_deduction_mtk, f.net_mtk, f.paid_mtk, f.due_mtk, f.is_credit, f.captured_offline, f.received_at, f.entry_source, f.entered_by_user_id, f.geo_key, f.outlet_key, f.user_key)
                  IS DISTINCT FROM
                  (excluded.memo_no, excluded.user_id, excluded.route_id, excluded.zone_id, excluded.outlet_id, excluded.status, excluded.committed_at, excluded.line_count, excluded.gross_mtk, excluded.offer_discount_mtk, excluded.drp_discount_mtk,
                   excluded.qc_deduction_mtk, excluded.net_mtk, excluded.paid_mtk, excluded.due_mtk, excluded.is_credit, excluded.captured_offline, excluded.received_at, excluded.entry_source, excluded.entered_by_user_id, excluded.geo_key, excluded.outlet_key, excluded.user_key)
               OR f.data_origin IS DISTINCT FROM (SELECT s.data_origin FROM app.memo s WHERE s.client_uuid = excluded.memo_client_uuid AND s.business_date = excluded.business_date)
               -- a source line with no identical line fact (new or changed), or a line fact whose source line is gone, makes the memo fact a write, so its trigger brings the lines in step
               OR EXISTS (SELECT 1 FROM app.memo_line l
                           WHERE l.memo_client_uuid = excluded.memo_client_uuid AND l.business_date = excluded.business_date
                             AND NOT EXISTS (SELECT 1 FROM dw.fact_memo_line x
                                              WHERE x.line_client_uuid = l.client_uuid AND x.business_date = l.business_date
                                                AND (x.memo_client_uuid, x.line_no, x.sku_id, x.line_kind, x.qty_entered, x.unit_entered, x.pack_factor, x.qty_base, x.price_type,
                                                     x.base_price_mtk, x.price_per_qty, x.gross_mtk, x.offer_id, x.voided, x.data_origin)
                                                    IS NOT DISTINCT FROM
                                                    (l.memo_client_uuid, l.line_no, l.sku_id, l.line_kind, l.qty_entered, l.unit_entered, l.pack_factor, l.qty_base, l.price_type,
                                                     l.base_price_mtk, l.price_per_qty, l.gross_mtk, l.offer_id, l.voided_at IS NOT NULL, l.data_origin)))
               OR EXISTS (SELECT 1 FROM dw.fact_memo_line x
                           WHERE x.memo_client_uuid = excluded.memo_client_uuid AND x.business_date = excluded.business_date
                             AND NOT EXISTS (SELECT 1 FROM app.memo_line l WHERE l.client_uuid = x.line_client_uuid AND l.business_date = x.business_date
                                                AND l.memo_client_uuid = excluded.memo_client_uuid))
            """,
        ).bind("r", routeId).bind("z", zoneId).bind("d", date).bind("wm", wm).execute()
    }

    private fun rebuildAggRoute(h: Handle, routeId: Long, zoneId: Long, date: LocalDate, wm: Long, threshold: Int) {
        h.createUpdate(
            """
            WITH rd AS (SELECT * FROM app.route_day WHERE route_id = :r AND business_date = :d),
            ex AS (SELECT EXISTS (SELECT 1 FROM app.day_exception e WHERE e.status = 'approved' AND e.voided_at IS NULL
                                    AND :r = ANY (e.route_ids) AND :d BETWEEN e.from_date AND e.to_date) AS approved),
            vis AS (SELECT v.* FROM app.visit v WHERE v.route_id = :r AND v.business_date = :d AND v.visit_kind = 'sr_call' AND v.voided_at IS NULL),
            susp AS (SELECT user_id FROM app.risk_signal WHERE business_date = :d AND status IN ('open','confirmed') AND user_id IS NOT NULL
                      GROUP BY user_id HAVING sum(score) >= :thr),
            memo AS (SELECT m.* FROM app.memo m WHERE m.route_id = :r AND m.business_date = :d AND $ACTIVE_MEMO),
            -- Memo count, gross and net include the Web Entry under the overlap rule: ONE shared definition (V0218 dw.v_route_day_sales), never summed here.
            ws AS (SELECT s.memo_count, s.gross_mtk, s.net_mtk, s.overlap_rule, s.app_memo_count FROM dw.v_route_day_sales s WHERE s.route_id = :r AND s.business_date = :d),
            -- Successful calls typed on the live Web Entry count like app data (vendor rule, D-OWNER-FOLLOW-APSIS-01, row 62): the greater of the app calls and the entry's,
            -- never the sum, as the cpr-bsr-by-route report does; under cfg.web.entry_sales_overlap = app_wins an app memo on the route-day shadows the entry.
            wc AS (SELECT w.successful_calls FROM app.web_entry_route_day w WHERE w.route_id = :r AND w.business_date = :d AND w.replaced_at IS NULL AND w.voided_at IS NULL),
            dues AS (SELECT coalesce(sum(amount_mtk), 0) AS amt FROM app.due_collection WHERE route_id = :r AND business_date = :d AND voided_at IS NULL)
            INSERT INTO dw.agg_daily_route (business_date, route_id, zone_id, planned, exception_approved, day_state, logged_in_at, sales_submitted_at,
                final_submitted_at, target_outlets, visited_outlets, successful_calls, visits, geo_valid_visits, force_sale_visits, mock_visits,
                suspicious_visits, active_memo_count, gross_mtk, offer_discount_mtk, drp_discount_mtk, qc_deduction_mtk, net_mtk, paid_mtk, due_mtk,
                dues_collected_mtk, late_rows_after_final, last_event_id, updated_at)
            SELECT :d, :r, :z, coalesce((SELECT planned FROM rd), false), (SELECT approved FROM ex), coalesce((SELECT state FROM rd), 'not_started'),
                   (SELECT logged_in_at FROM rd), (SELECT sales_submitted_at FROM rd), (SELECT final_submitted_at FROM rd),
                   coalesce((SELECT target_outlets FROM rd), 0),
                   (SELECT count(DISTINCT outlet_id) FROM vis WHERE outcome_code IS DISTINCT FROM 'abandoned'),
                   greatest((SELECT count(DISTINCT outlet_id) FROM memo),
                            CASE WHEN coalesce((SELECT overlap_rule FROM ws), 'vendor_per_sku') = 'app_wins' AND coalesce((SELECT app_memo_count FROM ws), 0) > 0 THEN 0
                                 ELSE coalesce((SELECT successful_calls FROM wc), 0) END),
                   (SELECT count(*) FROM vis),
                   (SELECT count(*) FROM vis WHERE coalesce(server_verdict, verdict) = 'in_range'),
                   (SELECT count(*) FROM vis WHERE geo_action = 'force_sale'),
                   (SELECT count(*) FROM vis WHERE fix_is_mock IS TRUE OR verdict = 'mocked'),
                   (SELECT count(*) FROM vis WHERE user_id IN (SELECT user_id FROM susp)),
                   coalesce((SELECT memo_count FROM ws), 0),
                   coalesce((SELECT gross_mtk FROM ws), 0), (SELECT coalesce(sum(offer_discount_mtk), 0) FROM memo),
                   (SELECT coalesce(sum(drp_discount_mtk), 0) FROM memo), (SELECT coalesce(sum(qc_deduction_mtk), 0) FROM memo),
                   coalesce((SELECT net_mtk FROM ws), 0), (SELECT coalesce(sum(paid_mtk), 0) FROM memo), (SELECT coalesce(sum(due_mtk), 0) FROM memo),
                   (SELECT amt FROM dues), coalesce((SELECT late_rows_after_final FROM rd), 0), :wm, now()
            ON CONFLICT (business_date, route_id) DO UPDATE SET zone_id = excluded.zone_id, planned = excluded.planned,
              exception_approved = excluded.exception_approved, day_state = excluded.day_state, logged_in_at = excluded.logged_in_at,
              sales_submitted_at = excluded.sales_submitted_at, final_submitted_at = excluded.final_submitted_at, target_outlets = excluded.target_outlets,
              visited_outlets = excluded.visited_outlets, successful_calls = excluded.successful_calls, visits = excluded.visits,
              geo_valid_visits = excluded.geo_valid_visits, force_sale_visits = excluded.force_sale_visits, mock_visits = excluded.mock_visits,
              suspicious_visits = excluded.suspicious_visits, active_memo_count = excluded.active_memo_count, gross_mtk = excluded.gross_mtk,
              offer_discount_mtk = excluded.offer_discount_mtk, drp_discount_mtk = excluded.drp_discount_mtk, qc_deduction_mtk = excluded.qc_deduction_mtk,
              net_mtk = excluded.net_mtk, paid_mtk = excluded.paid_mtk, due_mtk = excluded.due_mtk, dues_collected_mtk = excluded.dues_collected_mtk,
              late_rows_after_final = excluded.late_rows_after_final, last_event_id = excluded.last_event_id, updated_at = now()
            """,
        ).bind("r", routeId).bind("z", zoneId).bind("d", date).bind("wm", wm).bind("thr", threshold).execute()
    }

    /** Per SKU from the shared view (V0218 `dw.v_route_day_sku_sales`): app sales and stock plus the Web Entry under the overlap rule. A web line the rule ignores and that has no app row makes no row; a shadowed SKU keeps its row when the app has a sold memo, a free quantity (a free-only memo counts no SKU memo since V0276), stock or a return. */
    private fun rebuildAggRouteSku(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate("DELETE FROM dw.agg_daily_route_sku WHERE route_id = :r AND business_date = :d").bind("r", routeId).bind("d", date).execute()
        h.createUpdate(
            """
            INSERT INTO dw.agg_daily_route_sku (business_date, route_id, sku_id, sold_qty_base, free_qty_base, issued_qty_base, returned_qty_base,
                                                gross_mtk, memo_count, last_event_id, updated_at)
            SELECT :d, :r, v.sku_id, v.sold_qty_base, v.app_free_qty_base, v.issued_qty_base, v.returned_qty_base, v.gross_mtk, v.memo_count, :wm, now()
              FROM dw.v_route_day_sku_sales v
             WHERE v.route_id = :r AND v.business_date = :d
               AND (v.source <> 'web_shadowed' OR v.app_memo_count > 0 OR v.app_free_qty_base <> 0 OR v.app_issued_qty_base <> 0 OR v.app_returned_qty_base <> 0)
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }

    private fun rebuildAggRouteBrand(h: Handle, routeId: Long, date: LocalDate, wm: Long) =
        rebuildRollup(h, "agg_daily_route_brand", "brand_id", "coalesce(ph.brand_id, b.id)", true, routeId, date, wm)

    /** Contract `by_segment` (TSO By Segment Value Contribution): like the brand rollup, each memo counted once per segment (segment = the brand's parent node). */
    private fun rebuildAggRouteSegment(h: Handle, routeId: Long, date: LocalDate, wm: Long) =
        rebuildRollup(h, "agg_daily_route_segment", "segment_id", "coalesce(ph.segment_id, b.parent_id)", true, routeId, date, wm)

    /**
     * A product-tree rollup of one route-day (brand, segment or variant, as-was tree): the app part is the sale lines of active memos of the SKUs the Web Entry does not replace,
     * the web part is the Web Entry lines that count under the overlap rule (V0218 `dw.v_route_day_sku_sales`, source `web` or `web_replaces_app`). Quantities and money add;
     * the memo count is the greater of the app memos (distinct) and the largest memo count of a web line (a lower bound: web lines are per SKU), never their sum.
     * [keyExpr] uses `ph` (product history, [PRODUCT_ON]), `s` (app.sku), `v` (variant node) and `b` (brand node).
     */
    internal fun rebuildRollup(h: Handle, table: String, keyCol: String, keyExpr: String, withGross: Boolean, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate("DELETE FROM dw.$table WHERE route_id = :r AND business_date = :d").bind("r", routeId).bind("d", date).execute()
        val gCol = if (withGross) ", gross_mtk" else ""
        val gSel = if (withGross) ", coalesce(a.g, 0) + coalesce(w.g, 0)" else ""
        h.createUpdate(
            """
            WITH webl AS (SELECT x.sku_id, x.sold_qty_base, x.gross_mtk, x.memo_count FROM dw.v_route_day_sku_sales x
                           WHERE x.route_id = :r AND x.business_date = :d AND x.source IN ('web', 'web_replaces_app')),
            a AS (SELECT $keyExpr AS k, count(DISTINCT m.client_uuid) AS n, coalesce(sum(ml.qty_base), 0) AS q, coalesce(sum(ml.gross_mtk), 0) AS g
                    FROM app.memo_line ml JOIN app.memo m ON m.client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
                    JOIN app.sku s ON s.id = ml.sku_id LEFT JOIN app.product_node v ON v.id = s.variant_id LEFT JOIN app.product_node b ON b.id = v.parent_id
                    $PRODUCT_ON
                   WHERE m.route_id = :r AND m.business_date = :d AND $ACTIVE_MEMO AND ml.voided_at IS NULL AND ml.line_kind = 'sale'
                     AND ml.sku_id NOT IN (SELECT sku_id FROM webl)
                   GROUP BY 1),
            w AS (SELECT $keyExpr AS k, max(x.memo_count) AS n, coalesce(sum(x.sold_qty_base), 0) AS q, coalesce(sum(x.gross_mtk), 0) AS g
                    FROM webl x JOIN app.sku s ON s.id = x.sku_id LEFT JOIN app.product_node v ON v.id = s.variant_id LEFT JOIN app.product_node b ON b.id = v.parent_id
                    $PRODUCT_ON
                   GROUP BY 1)
            INSERT INTO dw.$table (business_date, route_id, $keyCol, memo_count, sold_qty_base$gCol, last_event_id, updated_at)
            SELECT :d, :r, coalesce(a.k, w.k), greatest(coalesce(a.n, 0), coalesce(w.n, 0)), coalesce(a.q, 0) + coalesce(w.q, 0)$gSel, :wm, now()
              FROM a FULL JOIN w ON w.k = a.k
             WHERE coalesce(a.k, w.k) IS NOT NULL
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }

    /**
     * One row per (date, outlet) across ALL routes (the key has no route): the outlets touched on this route-day are recomputed
     * from every route's records, so two routes selling to one outlet never overwrite each other. `route_id` is the outlet's own route.
     * Quantities are kept per category in that category's base unit (V0109). The mixed-unit `sold_qty_base` is no longer named here: its DEFAULT 0 fills new rows until db drops the column (V0110).
     */
    private fun rebuildAggOutlet(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(
            """
            WITH keys AS (SELECT outlet_id FROM app.visit WHERE route_id = :r AND business_date = :d
                          UNION SELECT outlet_id FROM app.memo WHERE route_id = :r AND business_date = :d
                          UNION SELECT outlet_id FROM app.due_collection WHERE route_id = :r AND business_date = :d),
            vis AS (SELECT outlet_id, bool_or(outcome_code IS DISTINCT FROM 'abandoned') AS visited, bool_or(coalesce(server_verdict, verdict) = 'in_range') AS geo_valid
                      FROM app.visit WHERE business_date = :d AND visit_kind = 'sr_call' AND voided_at IS NULL AND outlet_id IN (SELECT outlet_id FROM keys) GROUP BY outlet_id),
            -- The memos first, then their lines through the memo key: joined the other way round the planner read every line of the date for one route (pre-prod, 2026-12-29: seconds, not milliseconds).
            live AS MATERIALIZED (SELECT m.client_uuid, m.outlet_id, m.net_mtk, m.due_mtk FROM app.memo m WHERE m.business_date = :d AND $ACTIVE_MEMO AND m.outlet_id IN (SELECT outlet_id FROM keys)),
            memo AS (SELECT outlet_id, count(*) AS n, coalesce(sum(net_mtk), 0) AS net, coalesce(sum(due_mtk), 0) AS due FROM live GROUP BY outlet_id),
            qty AS (SELECT m.outlet_id, sum(ml.qty_base) FILTER (WHERE coalesce(ph.category_code, s.category_code) = 'cigarette') AS cig,
                           sum(ml.qty_base) FILTER (WHERE coalesce(ph.category_code, s.category_code) = 'bidi') AS bidi,
                           sum(ml.qty_base) FILTER (WHERE coalesce(ph.category_code, s.category_code) = 'lighter') AS lighter,
                           sum(ml.qty_base) FILTER (WHERE coalesce(ph.category_code, s.category_code) = 'match') AS match
                      FROM live m CROSS JOIN LATERAL (SELECT l.sku_id, l.qty_base FROM app.memo_line l WHERE l.memo_client_uuid = m.client_uuid AND l.business_date = :d
                                                         AND l.voided_at IS NULL AND l.line_kind = 'sale' OFFSET 0) ml
                      JOIN app.sku s ON s.id = ml.sku_id
                      $PRODUCT_ON
                     GROUP BY m.outlet_id),
            dues AS (SELECT outlet_id, sum(amount_mtk) AS amt FROM app.due_collection WHERE business_date = :d AND voided_at IS NULL AND outlet_id IN (SELECT outlet_id FROM keys) GROUP BY outlet_id)
            INSERT INTO dw.agg_daily_outlet (business_date, outlet_id, route_id, visited, geo_valid, active_memo_count, cigarette_sold_sticks, bidi_sold_sticks,
                                             lighter_sold_pieces, match_sold_dozens, net_mtk, due_mtk, dues_collected_mtk, last_event_id, updated_at)
            SELECT :d, k.outlet_id, o.route_id, coalesce(v.visited, false), coalesce(v.geo_valid, false), coalesce(m.n, 0),
                   coalesce(q.cig, 0), coalesce(q.bidi, 0), coalesce(q.lighter, 0), coalesce(q.match, 0),
                   coalesce(m.net, 0), coalesce(m.due, 0), coalesce(d.amt, 0), :wm, now()
              FROM keys k JOIN app.outlet o ON o.id = k.outlet_id LEFT JOIN vis v USING (outlet_id) LEFT JOIN memo m USING (outlet_id)
              LEFT JOIN qty q USING (outlet_id) LEFT JOIN dues d USING (outlet_id)
            ON CONFLICT (business_date, outlet_id) DO UPDATE SET route_id = excluded.route_id, visited = excluded.visited, geo_valid = excluded.geo_valid,
              active_memo_count = excluded.active_memo_count, cigarette_sold_sticks = excluded.cigarette_sold_sticks, bidi_sold_sticks = excluded.bidi_sold_sticks, lighter_sold_pieces = excluded.lighter_sold_pieces,
              match_sold_dozens = excluded.match_sold_dozens, net_mtk = excluded.net_mtk, due_mtk = excluded.due_mtk,
              dues_collected_mtk = excluded.dues_collected_mtk, last_event_id = excluded.last_event_id, updated_at = now()
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }

    /** `dw.fact_attendance`: one row per user-day with the first check-in and the last check-out of the users who checked in or out on this route-day. A check-out the phone made for a forgotten day (`closed_by = 'phone'`, contract 1.19.0) is no check-out: `check_out_*` stay empty. */
    private fun rebuildAttendance(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(attendanceSql("= :r")).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }

    /**
     * [routes] is the condition on `route_id`: one route here, many in [RouteDayBulk]. The users come from an ARRAY(...) that is read once, never from a join: the
     * newest day is not in the statistics yet, the planner expects one row for it, and a join then read the whole day again for every check-in of the day
     * (16 s a route on pre-prod, 220 routes an hour; D-AGG-SPEED-01).
     */
    internal fun attendanceSql(routes: String) = """
            INSERT INTO dw.fact_attendance (business_date, user_id, role, zone_id, check_in_at, check_in_lat, check_in_lng, check_in_accuracy_m, check_in_is_mock,
                                            check_out_at, check_out_lat, check_out_lng, check_out_accuracy_m, check_out_is_mock, last_event_id, updated_at)
            SELECT e.business_date, e.user_id, coalesce(uh.role, u.role), coalesce((array_agg(coalesce(app.route_zone_on(e.route_id, e.business_date), g.zone_id) ORDER BY e.captured_at) FILTER (WHERE e.closed_by = 'rep'))[1], (array_agg(coalesce(app.route_zone_on(e.route_id, e.business_date), g.zone_id) ORDER BY e.captured_at))[1]),
                   min(e.captured_at) FILTER (WHERE e.kind = 'check_in'),
                   (array_agg(e.fix_lat ORDER BY e.captured_at) FILTER (WHERE e.kind = 'check_in'))[1], (array_agg(e.fix_lng ORDER BY e.captured_at) FILTER (WHERE e.kind = 'check_in'))[1],
                   (array_agg(e.fix_accuracy_m ORDER BY e.captured_at) FILTER (WHERE e.kind = 'check_in'))[1], (array_agg(e.fix_is_mock ORDER BY e.captured_at) FILTER (WHERE e.kind = 'check_in'))[1],
                   max(e.captured_at) FILTER (WHERE e.kind = 'check_out' AND e.closed_by = 'rep'),
                   (array_agg(e.fix_lat ORDER BY e.captured_at DESC) FILTER (WHERE e.kind = 'check_out' AND e.closed_by = 'rep'))[1], (array_agg(e.fix_lng ORDER BY e.captured_at DESC) FILTER (WHERE e.kind = 'check_out' AND e.closed_by = 'rep'))[1],
                   (array_agg(e.fix_accuracy_m ORDER BY e.captured_at DESC) FILTER (WHERE e.kind = 'check_out' AND e.closed_by = 'rep'))[1], (array_agg(e.fix_is_mock ORDER BY e.captured_at DESC) FILTER (WHERE e.kind = 'check_out' AND e.closed_by = 'rep'))[1],
                   :wm, now()
              FROM app.attendance_event e JOIN app.app_user u ON u.id = e.user_id LEFT JOIN dw.dim_geo g ON g.route_id = e.route_id
              LEFT JOIN LATERAL (SELECT x.role FROM dw.v_dim_user_history x WHERE x.user_id = e.user_id
                                    AND (x.valid_from IS NULL OR x.valid_from <= e.business_date) AND (x.valid_to IS NULL OR x.valid_to > e.business_date) LIMIT 1) uh ON true
             WHERE e.business_date = :d AND e.voided_at IS NULL
               AND e.user_id = ANY (ARRAY(SELECT x.user_id FROM app.attendance_event x WHERE x.route_id $routes AND x.business_date = :d))
             GROUP BY e.business_date, e.user_id, coalesce(uh.role, u.role)
            ON CONFLICT (business_date, user_id) DO UPDATE SET role = excluded.role, zone_id = excluded.zone_id, check_in_at = excluded.check_in_at, check_in_lat = excluded.check_in_lat,
              check_in_lng = excluded.check_in_lng, check_in_accuracy_m = excluded.check_in_accuracy_m, check_in_is_mock = excluded.check_in_is_mock, check_out_at = excluded.check_out_at,
              check_out_lat = excluded.check_out_lat, check_out_lng = excluded.check_out_lng, check_out_accuracy_m = excluded.check_out_accuracy_m, check_out_is_mock = excluded.check_out_is_mock,
              last_event_id = excluded.last_event_id, updated_at = now()
            """

    /** `dw.fact_geo_fix`: the fixes the route-day's records carried (the risk rules and the geo dashboards read them here). */
    private fun rebuildGeoFixes(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        h.createUpdate(
            """
            INSERT INTO dw.fact_geo_fix AS g (business_date, source_client_uuid, slot, user_id, route_id, purpose, captured_at, lat, lng, accuracy_m, provider, is_mock, satellites_used, last_event_id)
            SELECT f.business_date, f.source_client_uuid, f.slot, f.user_id, f.route_id, f.purpose, f.captured_at, f.lat, f.lng, f.accuracy_m, f.provider, f.is_mock, f.satellites_used, :wm
              FROM app.geo_fix f WHERE f.route_id = :r AND f.business_date = :d AND f.voided_at IS NULL
            ON CONFLICT (source_client_uuid, slot, business_date) DO UPDATE SET user_id = excluded.user_id, route_id = excluded.route_id, purpose = excluded.purpose, captured_at = excluded.captured_at,
              lat = excluded.lat, lng = excluded.lng, accuracy_m = excluded.accuracy_m, provider = excluded.provider, is_mock = excluded.is_mock, satellites_used = excluded.satellites_used,
              last_event_id = excluded.last_event_id
            -- D-SCALE-03 a fix never changes at the source, so an existing fact row is written only when a column differs (never on a plain rebuild)
            WHERE (g.user_id, g.route_id, g.purpose, g.captured_at, g.lat, g.lng, g.accuracy_m, g.provider, g.is_mock, g.satellites_used)
                  IS DISTINCT FROM
                  (excluded.user_id, excluded.route_id, excluded.purpose, excluded.captured_at, excluded.lat, excluded.lng, excluded.accuracy_m, excluded.provider, excluded.is_mock, excluded.satellites_used)
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()
    }

    /** `dw.fact_device_day`: what one phone did on one business date (batches, rows, rejects, quarantines, the most rows it held back). */
    fun rebuildDeviceDay(h: Handle, deviceId: Long, date: LocalDate) {
        val wm = watermark(h)
        h.createUpdate(
            """
            WITH b AS (SELECT sb.* FROM app.sync_batch sb WHERE sb.device_id = :dev AND (sb.received_at AT TIME ZONE 'Asia/Dhaka')::date = :d)
            INSERT INTO dw.fact_device_day (business_date, device_id, user_id, app_version, first_contact_at, last_contact_at, batches, records, rejected, quarantined, pending_rows_max, battery_pct_min, last_event_id, updated_at)
            SELECT :d, :dev, (array_agg(b.user_id ORDER BY b.received_at DESC))[1], coalesce((array_agg(b.app_version ORDER BY b.received_at DESC) FILTER (WHERE b.app_version IS NOT NULL))[1], dv.app_version),
                   min(b.received_at), max(b.received_at), count(*)::int, coalesce(sum(b.record_count), 0)::int,
                   (SELECT count(*) FROM app.sync_rejected r WHERE r.device_id = :dev AND r.business_date = :d)::int, (SELECT count(*) FROM app.sync_quarantine q WHERE q.device_id = :dev AND q.business_date = :d)::int,
                   max(b.pending_rows), NULL, :wm, now()
              FROM b CROSS JOIN app.device dv WHERE dv.id = :dev GROUP BY dv.app_version HAVING count(*) > 0
            ON CONFLICT (business_date, device_id) DO UPDATE SET user_id = excluded.user_id, app_version = excluded.app_version, first_contact_at = excluded.first_contact_at, last_contact_at = excluded.last_contact_at,
              batches = excluded.batches, records = excluded.records, rejected = excluded.rejected, quarantined = excluded.quarantined, pending_rows_max = excluded.pending_rows_max,
              last_event_id = excluded.last_event_id, updated_at = now()
            """,
        ).bind("dev", deviceId).bind("d", date).bind("wm", wm).execute()
    }

    /** Zone-day rollup from the route-day aggregates (never from the transaction log), plus the Dhaka-hour profile from the facts. */
    fun rebuildZoneDay(h: Handle, zoneId: Long, date: LocalDate, suspiciousThreshold: Int = DEFAULT_SUSPICIOUS_THRESHOLD) {
        val wm = watermark(h)
        val login = DashboardSummaries.successfulLoginSql(h, "")   // logged_in_routes = successful logins (login AND download AND check-in)
        h.createUpdate(
            """
            WITH r AS (SELECT * FROM dw.agg_daily_route WHERE zone_id = :z AND business_date = :d),
            -- Target routes and target outlets count only normal SR routes as they were on the date (vendor rule, D-OWNER-FOLLOW-APSIS-01, row 41): V0273.
            tgt AS (SELECT * FROM r WHERE planned AND NOT exception_approved AND dw.is_normal_sr_route_on(route_id, business_date)),
            -- Successful calls feed CPR with the target outlets, so they follow the same route set (normal SR routes only; the memo and sales columns keep every route).
            cls AS (SELECT * FROM r WHERE dw.is_normal_sr_route_on(route_id, business_date)),
            susp AS (SELECT count(*) AS n FROM (SELECT user_id FROM app.risk_signal WHERE business_date = :d AND status IN ('open','confirmed') AND user_id IS NOT NULL
                                                   GROUP BY user_id HAVING sum(score) >= :thr) s
                      WHERE s.user_id IN (SELECT user_id FROM dw.fact_visit WHERE zone_id = :z AND business_date = :d))
            INSERT INTO dw.agg_daily_zone (business_date, zone_id, territory_id, target_routes, logged_in_routes, sales_submitted_routes, final_submitted,
                target_outlets, visited_outlets, successful_calls, visits, geo_valid_visits, force_sale_visits, mock_visits, suspicious_visits,
                suspicious_user_days, active_memo_count, gross_mtk, net_mtk, dues_collected_mtk, completed_calls, completed_geo_valid_calls, last_event_id, updated_at)
            SELECT :d, :z, coalesce((SELECT x.territory_id FROM app.zone_history x WHERE x.zone_id = :z
                                      AND (x.valid_from IS NULL OR x.valid_from <= :d) AND (x.valid_to IS NULL OR x.valid_to > :d) LIMIT 1),
                                    (SELECT territory_id FROM app.zone WHERE id = :z)),
                   (SELECT count(*) FROM tgt),
                   (SELECT count(*) FROM tgt WHERE $login),
                   (SELECT count(*) FROM tgt WHERE day_state IN ('sales_submitted','final_submitted') AND $login),
                   (SELECT count(*) > 0 AND bool_and(day_state = 'final_submitted') FROM tgt),
                   (SELECT coalesce(sum(target_outlets), 0) FROM tgt),
                   (SELECT coalesce(sum(visited_outlets), 0) FROM r), (SELECT coalesce(sum(successful_calls), 0) FROM cls),
                   (SELECT coalesce(sum(visits), 0) FROM r), (SELECT coalesce(sum(geo_valid_visits), 0) FROM r),
                   (SELECT coalesce(sum(force_sale_visits), 0) FROM r), (SELECT coalesce(sum(mock_visits), 0) FROM r),
                   (SELECT coalesce(sum(suspicious_visits), 0) FROM r), (SELECT n FROM susp),
                   (SELECT coalesce(sum(active_memo_count), 0) FROM r), (SELECT coalesce(sum(gross_mtk), 0) FROM r),
                   (SELECT coalesce(sum(net_mtk), 0) FROM r), (SELECT coalesce(sum(dues_collected_mtk), 0) FROM r),
                   (SELECT coalesce(sum(completed_calls), 0) FROM r), (SELECT coalesce(sum(completed_geo_valid_calls), 0) FROM r), :wm, now()
            ON CONFLICT (business_date, zone_id) DO UPDATE SET territory_id = excluded.territory_id, target_routes = excluded.target_routes,
              logged_in_routes = excluded.logged_in_routes, sales_submitted_routes = excluded.sales_submitted_routes,
              final_submitted = excluded.final_submitted, target_outlets = excluded.target_outlets, visited_outlets = excluded.visited_outlets,
              successful_calls = excluded.successful_calls, visits = excluded.visits, geo_valid_visits = excluded.geo_valid_visits,
              force_sale_visits = excluded.force_sale_visits, mock_visits = excluded.mock_visits, suspicious_visits = excluded.suspicious_visits,
              suspicious_user_days = excluded.suspicious_user_days, active_memo_count = excluded.active_memo_count, gross_mtk = excluded.gross_mtk,
              net_mtk = excluded.net_mtk, dues_collected_mtk = excluded.dues_collected_mtk, completed_calls = excluded.completed_calls,
              completed_geo_valid_calls = excluded.completed_geo_valid_calls, last_event_id = excluded.last_event_id, updated_at = now()
            """,
        ).bind("z", zoneId).bind("d", date).bind("wm", wm).bind("thr", suspiciousThreshold).execute()

        if (DashboardSummaries.ready(h)) DashboardSummaries.rebuildZoneDay(h, zoneId, date)
        h.createUpdate("DELETE FROM dw.agg_hourly_zone WHERE zone_id = :z AND business_date = :d").bind("z", zoneId).bind("d", date).execute()
        h.createUpdate(
            """
            WITH vh AS (SELECT extract(hour FROM opened_at AT TIME ZONE 'Asia/Dhaka')::smallint AS hr, count(*) AS n
                          FROM dw.fact_visit WHERE zone_id = :z AND business_date = :d AND NOT voided AND visit_kind = 'sr_call' GROUP BY 1),
            mh AS (SELECT extract(hour FROM committed_at AT TIME ZONE 'Asia/Dhaka')::smallint AS hr, count(*) AS n, sum(net_mtk) AS net
                     FROM dw.fact_memo WHERE zone_id = :z AND business_date = :d AND status = 'active' AND line_count > 0 GROUP BY 1),
            rh AS (SELECT extract(hour FROM received_at AT TIME ZONE 'Asia/Dhaka')::smallint AS hr, count(*) AS n
                     FROM dw.fact_memo WHERE zone_id = :z AND business_date = :d GROUP BY 1),
            hrs AS (SELECT hr FROM vh UNION SELECT hr FROM mh UNION SELECT hr FROM rh)
            INSERT INTO dw.agg_hourly_zone (business_date, zone_id, hour_of_day, visits, active_memo_count, net_mtk, records_received, last_event_id, updated_at)
            SELECT :d, :z, hrs.hr, coalesce(vh.n, 0), coalesce(mh.n, 0), coalesce(mh.net, 0), coalesce(rh.n, 0), :wm, now()
              FROM hrs LEFT JOIN vh USING (hr) LEFT JOIN mh USING (hr) LEFT JOIN rh USING (hr)
            """,
        ).bind("z", zoneId).bind("d", date).bind("wm", wm).execute()
    }
}
