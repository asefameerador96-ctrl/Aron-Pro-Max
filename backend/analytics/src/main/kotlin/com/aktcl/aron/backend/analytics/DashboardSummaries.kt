package com.aktcl.aron.backend.analytics

import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.LocalDate

/**
 * The national dashboard's summary tables (docs/34 s2, docs/ui-reference/web/dashboard-brief.md s6, request
 * docs/requests/db-backend-reports-dashboard-summaries.md). They are filled by the same route-day and zone-day rebuilds as
 * the rest of `dw`, so they are idempotent, rebuildable and follow the outbox within one worker pass.
 *
 * The db lane owns the DDL. Until its migration is on a database, [ready] is false and every function here does nothing,
 * so the older aggregates keep working on any schema.
 */
internal object DashboardSummaries {
    private val columns = mapOf(
        "dim_geo" to listOf("route_class", "house_id", "house_name"),
        "dim_product" to listOf("segment_code", "brand_code", "variant_code"),
        "agg_daily_route" to listOf("downloaded_at", "completed_calls", "completed_geo_valid_calls", "first_sale_at", "last_sale_at"),
        "agg_daily_zone" to listOf("final_submitted_at", "auto_submitted"),
        "fact_visit" to listOf("radius_m", "outlet_lat", "outlet_lng", "fix_lat", "fix_lng", "force_photo_uuid", "completed"),
    )
    private val tables = listOf("agg_daily_outlet_sku", "agg_daily_route_variant", "route_last_position", "summary_freshness")

    /** Summary tables a card response may name in `last_updated_at`. */
    val FRESHNESS_TABLES = listOf("agg_daily_route_sku", "agg_daily_route_variant", "agg_daily_route_segment", "agg_daily_route_brand", "agg_daily_outlet_sku", "agg_daily_route", "agg_daily_zone", "route_last_position", "fact_visit")

    /**
     * True when `dw.agg_daily_route.checked_in_at` exists (db migration V0108). Probed on its own so that the worker and the cards keep working on
     * either side of that migration: without the column nothing is filled and the login card keeps the older rule (download only).
     */
    fun hasCheckedIn(h: Handle): Boolean = h.createQuery(
        "SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'dw' AND table_name = 'agg_daily_route' AND column_name = 'checked_in_at')",
    ).mapTo(Boolean::class.java).one()

    /**
     * The one meaning of "Successful Login" (owner brief s3.4, D-REPORTS-LOGIN-01): the SR logged in AND downloaded the bundle AND checked in. SQL over
     * `dw.agg_daily_route` columns, [alias] is the table alias ("" for none). Where the summary columns do not exist yet (before db's V0093 to V0108) the
     * older rule holds (any state past `not_started`), so the worker and the cards work on either side of those migrations.
     */
    fun successfulLoginSql(h: Handle, alias: String = "a"): String {
        val p = if (alias.isEmpty()) "" else "$alias."
        if (!ready(h)) return "${p}day_state <> 'not_started'"
        return "${p}logged_in_at IS NOT NULL AND ${p}downloaded_at IS NOT NULL" + if (hasCheckedIn(h)) " AND ${p}checked_in_at IS NOT NULL" else ""
    }

    /** [successfulLoginSql] as it stood at the instant bound to `:[param]`: every stamp present and at or before it (never null). */
    fun successfulLoginAtSql(h: Handle, alias: String, param: String): String {
        val stamps = if (!ready(h)) listOf("logged_in_at") else listOf("logged_in_at", "downloaded_at") + if (hasCheckedIn(h)) listOf("checked_in_at") else emptyList()
        return "coalesce(" + stamps.joinToString(" AND ") { "$alias.$it <= :$param" } + ", false)"
    }

    /** True when every table and column of the request exists. Cheap catalog query; not cached because test databases differ. */
    fun ready(h: Handle): Boolean {
        val wanted = columns.entries.flatMap { (t, cs) -> cs.map { t to it } }
        val found = h.createQuery(
            "SELECT table_name || '.' || column_name FROM information_schema.columns WHERE table_schema = 'dw' AND table_name = ANY(:t)",
        ).bindArray("t", String::class.java, columns.keys.toList()).mapTo(String::class.java).list().toSet()
        if (!wanted.all { (t, c) -> "$t.$c" in found }) return false
        // The source of the route class must exist too: without it every route would silently count as normal (checker finding 8).
        val routeClass = h.createQuery("SELECT count(*) FROM information_schema.columns WHERE table_schema = 'app' AND table_name = 'route' AND column_name = 'route_class'").mapTo(Long::class.java).one()
        if (routeClass == 0L) return false
        return h.createQuery("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'dw' AND table_name = ANY(:t)")
            .bindArray("t", String::class.java, tables).mapTo(Long::class.java).one() == tables.size.toLong()
    }

    /** Dimension columns the filters need: route class, canonical active house, product codes. */
    fun refreshDimensions(h: Handle) {
        h.execute(
            """
            UPDATE dw.dim_geo g SET
              route_class = r.route_class,
              house_id    = (SELECT min(h2.id) FROM app.house h2 WHERE h2.territory_id = hs.territory_id AND lower(h2.name) = lower(hs.name)
                                AND coalesce(to_jsonb(h2)->>'status', 'active') = 'active'),
              house_name  = hs.name
              FROM app.route r JOIN app.zone z ON z.id = r.zone_id LEFT JOIN app.house hs ON hs.id = z.house_id
             WHERE g.route_id = r.id
               AND (g.route_class, g.house_id, g.house_name) IS DISTINCT FROM
                   (r.route_class,
                    (SELECT min(h2.id) FROM app.house h2 WHERE h2.territory_id = hs.territory_id AND lower(h2.name) = lower(hs.name)
                        AND coalesce(to_jsonb(h2)->>'status', 'active') = 'active'),
                    hs.name)
            """,
        )
        h.execute(
            """
            UPDATE dw.dim_product p SET segment_code = coalesce(sg.code, 'n' || sg.id), brand_code = coalesce(b.code, 'n' || b.id), variant_code = coalesce(v.code, 'n' || v.id)
              FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
              JOIN app.product_node sg ON sg.id = b.parent_id
             WHERE p.sku_id = s.id
               AND (p.segment_code, p.brand_code, p.variant_code) IS DISTINCT FROM (coalesce(sg.code, 'n' || sg.id), coalesce(b.code, 'n' || b.id), coalesce(v.code, 'n' || v.id))
            """,
        )
    }

    private const val ACTIVE_MEMO = "m.status = 'active' AND m.line_count > 0 AND m.voided_at IS NULL"

    /** Route-day part: outlet × SKU sales, the route's latest position, call counts, sale times, download time, visit geometry. */
    fun rebuildRouteDay(h: Handle, routeId: Long, date: LocalDate, wm: Long) {
        // A voided fix leaves the map path and the distance (the generic fact rebuild only upserts).
        h.createUpdate(
            """
            DELETE FROM dw.fact_geo_fix f WHERE f.route_id = :r AND f.business_date = :d
               AND NOT EXISTS (SELECT 1 FROM app.geo_fix g WHERE g.source_client_uuid = f.source_client_uuid AND g.slot = f.slot
                                  AND g.business_date = f.business_date AND g.voided_at IS NULL)
            """,
        ).bind("r", routeId).bind("d", date).execute()
        // Target outlets are frozen at the first bundle. A route-day nobody downloaded counts the outlets that were active AND on the route ON THAT DAY (vendor rule,
        // D-OWNER-FOLLOW-APSIS-01, reconcile row 15), read from the placement and class histories, and only on a scheduled (planned) day; an unplanned day stays 0.
        // An outlet with no history row at all reads its current route and status; one whose history starts after the day was not yet there.
        h.createUpdate(
            """
            UPDATE dw.agg_daily_route a SET target_outlets = (
                SELECT count(*) FROM app.outlet o
                 WHERE o.id IN (SELECT c.id FROM app.outlet c WHERE c.route_id = :r
                                UNION SELECT pl.outlet_id FROM app.outlet_placement_history pl WHERE pl.route_id = :r AND pl.valid_from <= :d)
                   AND CASE WHEN EXISTS (SELECT 1 FROM app.outlet_placement_history x WHERE x.outlet_id = o.id)
                            THEN (SELECT pl.route_id FROM app.outlet_placement_history pl WHERE pl.outlet_id = o.id AND pl.valid_from <= :d AND (pl.valid_to IS NULL OR pl.valid_to > :d))
                            ELSE o.route_id END = :r
                   AND CASE WHEN EXISTS (SELECT 1 FROM app.outlet_class_history x WHERE x.outlet_id = o.id)
                            THEN (SELECT ch.status FROM app.outlet_class_history ch WHERE ch.outlet_id = o.id AND (ch.valid_from IS NULL OR ch.valid_from <= :d) AND (ch.valid_to IS NULL OR ch.valid_to > :d))
                            ELSE o.status END = 'active')
             WHERE a.route_id = :r AND a.business_date = :d AND a.target_outlets = 0 AND a.planned
               AND NOT EXISTS (SELECT 1 FROM app.route_day rd WHERE rd.route_id = :r AND rd.business_date = :d AND rd.target_frozen_at IS NOT NULL)
            """,
        ).bind("r", routeId).bind("d", date).execute()
        h.createUpdate("DELETE FROM dw.agg_daily_outlet_sku WHERE route_id = :r AND business_date = :d").bind("r", routeId).bind("d", date).execute()
        h.createUpdate(
            """
            INSERT INTO dw.agg_daily_outlet_sku (business_date, route_id, outlet_id, sku_id, sold_qty_base, memo_count, last_event_id, updated_at)
            SELECT :d, :r, m.outlet_id, ml.sku_id, coalesce(sum(ml.qty_base), 0), count(DISTINCT m.client_uuid), :wm, now()
              FROM app.memo_line ml JOIN app.memo m ON m.client_uuid = ml.memo_client_uuid AND m.business_date = ml.business_date
             WHERE m.route_id = :r AND m.business_date = :d AND $ACTIVE_MEMO AND ml.voided_at IS NULL AND ml.line_kind = 'sale'
             GROUP BY m.outlet_id, ml.sku_id
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()

        // The variant rollup includes the Web Entry under the overlap rule, from the one shared view (V0218), like the brand and segment rollups.
        Aggregator.rebuildRollup(h, "agg_daily_route_variant", "variant_id", "coalesce(ph.variant_id, s.variant_id)", false, routeId, date, wm)

        h.createUpdate("DELETE FROM dw.route_last_position WHERE route_id = :r AND business_date = :d").bind("r", routeId).bind("d", date).execute()
        h.createUpdate(
            """
            INSERT INTO dw.route_last_position (business_date, route_id, user_id, lat, lng, captured_at, last_event_id, updated_at)
            SELECT :d, :r, user_id, lat, lng, captured_at, :wm, now()
              FROM app.geo_fix WHERE route_id = :r AND business_date = :d AND lat IS NOT NULL AND voided_at IS NULL
             ORDER BY captured_at DESC, id DESC LIMIT 1
            """,
        ).bind("r", routeId).bind("d", date).bind("wm", wm).execute()

        h.createUpdate(
            """
            WITH done AS (SELECT * FROM app.visit v WHERE v.route_id = :r AND v.business_date = :d AND v.visit_kind = 'sr_call' AND v.voided_at IS NULL
                             AND v.outcome_code IS NOT NULL AND v.outcome_code NOT IN ('abandoned', 'not_reached')),
            memo AS (SELECT min(m.committed_at) AS f, max(m.committed_at) AS l FROM app.memo m WHERE m.route_id = :r AND m.business_date = :d AND $ACTIVE_MEMO),
            rd AS (SELECT CASE WHEN bundle_count > 0 THEN coalesce(target_frozen_at, last_bundle_at) END AS dl FROM app.route_day WHERE route_id = :r AND business_date = :d)
            UPDATE dw.agg_daily_route a SET
              completed_calls = (SELECT count(*) FROM done),
              completed_geo_valid_calls = (SELECT count(*) FROM done WHERE coalesce(server_verdict, verdict) = 'in_range'),
              first_sale_at = (SELECT f FROM memo), last_sale_at = (SELECT l FROM memo), downloaded_at = (SELECT dl FROM rd)
             WHERE a.route_id = :r AND a.business_date = :d
            """,
        ).bind("r", routeId).bind("d", date).execute()

        // The first non-voided attendance check-in of the route's SR that day: the event's own route, else (no route on the event) a user assigned
        // to the route that day, or the route-day's acting (stand-in) SR. A superset of the V0108 backfill rule (which lacks the stand-in).
        if (hasCheckedIn(h)) h.createUpdate(
            """
            WITH ci AS (SELECT min(e.captured_at) AS at FROM app.attendance_event e
                         WHERE e.kind = 'check_in' AND e.voided_at IS NULL AND e.business_date = :d
                           AND (e.route_id = :r OR (e.route_id IS NULL AND e.user_id IN (
                                  SELECT ra.user_id FROM app.route_assignment ra
                                   WHERE ra.route_id = :r AND ra.valid_from <= :d AND (ra.valid_to IS NULL OR ra.valid_to > :d)
                                   UNION SELECT rd.acting_user_id FROM app.route_day rd WHERE rd.route_id = :r AND rd.business_date = :d AND rd.acting_user_id IS NOT NULL))))
            UPDATE dw.agg_daily_route a SET checked_in_at = (SELECT at FROM ci) WHERE a.route_id = :r AND a.business_date = :d
            """,
        ).bind("r", routeId).bind("d", date).execute()

        // V0151 (contract 1.5) adds force_sale_reason; probed on its own so the rest of the summaries keep working on either side of it.
        val forceReason = h.createQuery("SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'dw' AND table_name = 'fact_visit' AND column_name = 'force_sale_reason')").mapTo(Boolean::class.java).one()
        // V0175 (contract 1.8) adds zero_sale_reason_code and call_photo_uuid; probed the same way.
        val srCols = h.createQuery("SELECT count(*) = 2 FROM information_schema.columns WHERE table_schema = 'dw' AND table_name = 'fact_visit' AND column_name IN ('zero_sale_reason_code', 'call_photo_uuid')").mapTo(Boolean::class.java).one()
        // D-SCALE-03 (scale audit finding 3): only a visit fact whose copied columns differ from its visit is written; this statement used to rewrite every visit of the route-day at every rebuild.
        val completed = "(v.visit_kind = 'sr_call' AND v.voided_at IS NULL AND v.outcome_code IS NOT NULL AND v.outcome_code NOT IN ('abandoned', 'not_reached'))"
        val copied = buildList {
            add("radius_m" to "v.radius_m_used"); add("outlet_lat" to "v.outlet_lat"); add("outlet_lng" to "v.outlet_lng"); add("fix_lat" to "v.fix_lat")
            add("fix_lng" to "v.fix_lng"); add("force_photo_uuid" to "v.force_photo_uuid")
            if (forceReason) add("force_sale_reason" to "v.force_sale_reason")
            if (srCols) { add("zero_sale_reason_code" to "v.zero_sale_reason_code"); add("call_photo_uuid" to "v.call_photo_uuid") }
            add("completed" to completed)
        }
        h.createUpdate(
            """
            UPDATE dw.fact_visit f SET ${copied.joinToString(", ") { (c, e) -> "$c = $e" }}
              FROM app.visit v
             WHERE f.visit_client_uuid = v.client_uuid AND f.business_date = v.business_date AND v.route_id = :r AND v.business_date = :d
               AND (${copied.joinToString(", ") { (c, _) -> "f.$c" }}) IS DISTINCT FROM (${copied.joinToString(", ") { (_, e) -> e }})
            """,
        ).bind("r", routeId).bind("d", date).execute()
    }

    /**
     * Zone-day part: the Final Submit time, the first live `app.final_submit` row of the zone-day (a reopened one no longer
     * counts). The midnight job writes its own `app.final_submit` row (`via = 'job'`, D-TSO-MAN-30), so there is no dw-only
     * auto-submit stamp any more: `auto_submitted` stays false and every final-submit figure reads the live rows.
     */
    fun rebuildZoneDay(h: Handle, zoneId: Long, date: LocalDate) {
        h.createUpdate(
            """
            UPDATE dw.agg_daily_zone z SET
              final_submitted_at = (SELECT min(f.submitted_at) FROM app.final_submit f WHERE f.zone_id = :z AND f.business_date = :d AND f.reopened_at IS NULL),
              auto_submitted = false
             WHERE z.zone_id = :z AND z.business_date = :d
            """,
        ).bind("z", zoneId).bind("d", date).execute()
    }

    /**
     * Route-days the outbox does not announce: planned ones of the last 7 days and today with no aggregate row yet (nobody opened the app; the planner catches the closed days up, vendor target-outlets rule) and ones whose positions
     * or check-ins arrived since [since] (neither emits an event). Marks them dirty; the next drain rebuilds them.
     */
    fun dirtyStale(h: Handle, since: Instant, today: LocalDate): Int = h.createQuery(
        """
        SELECT DISTINCT route_id, business_date FROM (
          SELECT rd.route_id, rd.business_date FROM app.route_day rd
           WHERE rd.business_date BETWEEN :today - 7 AND :today AND rd.planned
             AND NOT EXISTS (SELECT 1 FROM dw.agg_daily_route a WHERE a.route_id = rd.route_id AND a.business_date = rd.business_date)
          UNION ALL
          SELECT g.route_id, g.business_date FROM app.geo_fix g WHERE g.received_at > :since AND g.route_id IS NOT NULL AND g.business_date >= :today - 1
          UNION ALL
          -- A check-in emits no event either: the route it names, else the routes its user is assigned to that day (the V0108 rule); a late sync can land days after the date, so the last 7 days.
          SELECT e.route_id, e.business_date FROM app.attendance_event e
           WHERE e.received_at > :since AND e.kind = 'check_in' AND e.route_id IS NOT NULL AND e.business_date >= :today - 7
          UNION ALL
          SELECT ra.route_id, e.business_date FROM app.attendance_event e
            JOIN app.route_assignment ra ON ra.user_id = e.user_id AND ra.valid_from <= e.business_date AND (ra.valid_to IS NULL OR ra.valid_to > e.business_date)
           WHERE e.received_at > :since AND e.kind = 'check_in' AND e.route_id IS NULL AND e.business_date >= :today - 7
          UNION ALL
          SELECT rd.route_id, rd.business_date FROM app.attendance_event e
            JOIN app.route_day rd ON rd.acting_user_id = e.user_id AND rd.business_date = e.business_date
           WHERE e.received_at > :since AND e.kind = 'check_in' AND e.route_id IS NULL AND e.business_date >= :today - 7
        ) s
        """,
    ).bind("today", today).bind("since", since).map { rs, _ -> rs.getLong(1) to rs.getObject(2, LocalDate::class.java) }.list()
        .onEach { (r, d) ->
            // A key queued by an audited rebuild or a reconcile keeps that reason (the restatement log reads it), and a key that is backed off or dead keeps
            // its back-off: re-marking it would reset the attempts (mark_dirty) and retry a failing key every pass for ever.
            h.execute(
                "SELECT app.mark_dirty('route_day_agg', ?, ?, 'stale_scan') WHERE NOT EXISTS (SELECT 1 FROM app.dirty_key k WHERE k.kind = 'route_day_agg' " +
                    "AND k.subject_id = ? AND k.business_date = ? AND (k.reason LIKE 'rebuild%' OR k.reason = 'reconcile' OR k.dead_at IS NOT NULL OR k.not_before IS NOT NULL " +
                    // A key already waiting in the queue is rebuilt from the current rows anyway: re-marking it on every pass moved it to the back, reset its
                    // dirty count under a running rebuild and overwrote an event's reason, so a busy queue never finished it (pre-prod, 2026-12-06).
                    "OR k.claimed_at IS NULL))", r, d, r, d,
            )
        }.size

    /** The summary tables are current as of the time given: see [touchFreshness]. */
    fun touchFreshness(h: Handle, now: Instant) {
        // Current as of now, or as of the oldest change still waiting (or stuck) in the rebuild queue: the page never claims more than is true.
        val pending = h.createQuery("SELECT min(last_dirtied_at) FROM app.dirty_key WHERE kind IN ('route_day_agg', 'zone_day_agg')")
            .map { rs, _ -> rs.getTimestamp(1)?.toInstant() }.one()
        val at = if (pending != null && pending.isBefore(now)) pending else now
        val wm = h.createQuery("SELECT coalesce(max(id), 0) FROM app.domain_event").mapTo(Long::class.java).one()
        for (t in FRESHNESS_TABLES) {
            h.createUpdate(
                "INSERT INTO dw.summary_freshness (table_name, last_updated_at, last_event_id) VALUES (:t, :at, :wm) " +
                    "ON CONFLICT (table_name) DO UPDATE SET last_updated_at = excluded.last_updated_at, last_event_id = excluded.last_event_id",
            ).bind("t", t).bind("at", at).bind("wm", wm).execute()
        }
    }
}
