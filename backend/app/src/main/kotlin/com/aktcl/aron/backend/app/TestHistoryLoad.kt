package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.Aggregator
import com.aktcl.aron.backend.analytics.RouteDayBulk
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import org.jdbi.v3.core.Handle
import org.postgresql.PGConnection
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlin.system.exitProcess

/**
 * Loads prepared TEST history (sales, visits, attendance and route-days of past dates) into the pre-production database, so that every report and dashboard can be
 * checked on realistic volumes before go-live (D-TEST-HISTORY-01, docs/runbooks/test-history-load.md). It is not the migration of the vendor's history
 * ([com.aktcl.aron.backend.masterdata.apsis.ApsisLoader] is, and that one never writes `app`).
 *
 * Input: one directory (or blob prefix) per set, with four gzip TSV files per business date, in OUR codes only (route code, username, outlet code, SKU short name):
 *  - `days-<date>.tsv.gz`        route, user, target outlets, visited, successful calls, submit time
 *  - `visits-<date>.tsv.gz`      route, user, outlet, time, in range (1/0), lat, lng, accuracy, distance, radius
 *  - `lines-<date>.tsv.gz`       route, user, outlet, sku, quantity in base units, price in milli-taka, time
 *  - `attendance-<date>.tsv.gz`  user, check_in|check_out, time, lat, lng
 *  - `calls-<date>.tsv.gz`       (optional) route, outlet, 1 when the phone had no internet, the zero-sale reason code; only the calls that have one of the two
 *  - `promos-<date>.tsv.gz`      (phase `promotions`) route, outlet, promotion name, cash|card|gift|product, category code, units given, value in milli-taka
 *
 * A call starts at the time of its sale and ends when the position was taken: that is how the previous system measured a call (its first call, call lengths and two-hour windows
 * come out of the same two times). A call without a sale has the one time. [retime] gives the days loaded before this rule the same times, flags and reasons.
 *
 * Every row goes through the tables' own constraints (checks, foreign keys, unique keys), and the report tables are built by the production [Aggregator], never written here.
 * The per-row STAMP triggers (zone, cluster, channel, geo class, origin, and the close-uuid probe) are written for a phone's batch and cost 1 to 3 ms a row, days for a
 * national month. The loader fills the same columns with one set-based statement by the same rules, for the visits, memos and lines only, with the triggers off for its own
 * session (`session_replication_role`, so no table is locked and several sets load side by side; every key comes from a join to its table). TestHistoryLoadTest compares both
 * ways column by column. The server's position check is written too: these calls were judged by the previous system, the re-check sweep must not take them up.
 * Row ids are derived from the set, the date and the natural key, so a date is loaded once: a date that already has rows of its batch is skipped.
 * Friday, today and future dates are refused, and so is a target that is not named twice ([AccountsTarget]). Output is counts only.
 */
class TestHistoryLoad(private val db: Database, private val set: String, private val open: (String) -> InputStream?, private val emit: (String) -> Unit, private val today: LocalDate, private val stampByTrigger: Boolean = false) {
    data class DayCount(val lines: Long, val memos: Int, val visits: Int, val routeDays: Int, val attendance: Int, val unknown: Map<String, Long>, val skipped: Boolean = false)

    init { require(SET.matches(set)) { "bad set name" } }

    /** Every table is cut into months, so planning costs far more than running: the plan of a statement is made once per connection and kept. */
    private val onePlan = "SET LOCAL plan_cache_mode = force_generic_plan"

    fun batchOf(date: LocalDate): UUID = UUID.nameUUIDFromBytes("aron-test-history|$set|$date".toByteArray())

    /** Loads one date in one transaction. */
    fun load(date: LocalDate): DayCount {
        require(date.isBefore(today)) { "a test date must be in the past" }
        require(date.dayOfWeek != java.time.DayOfWeek.FRIDAY) { "Friday has no sales" }
        val batch = batchOf(date)
        return db.jdbi.inTransaction<DayCount, Exception> { h ->
            val there = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.visit WHERE business_date = :d AND first_batch_uuid = :b)").bind("d", date).bind("b", batch).mapTo(Boolean::class.java).one()
            if (there) return@inTransaction DayCount(0, 0, 0, 0, 0, emptyMap(), skipped = true)
            val unknown = stage(h, date)
            h.execute(RouteDayBulk.WHOLE_DAY)
            fun run(sql: String) = h.createUpdate(sql).bind("d", date).bind("b", batch).bind("s", "$set|$date").execute()
            val routeDays = run(ROUTE_DAY)
            if (!stampByTrigger) h.execute("SET LOCAL session_replication_role = 'replica'")
            val visits = run(VISIT)
            val memos = run(MEMO)
            val lines = run(LINE).toLong()
            if (!stampByTrigger) h.execute("SET LOCAL session_replication_role = 'origin'")
            val att = run(ATTENDANCE)
            run(FINAL_SUBMIT)
            DROP.forEach { h.execute(it) }
            DayCount(lines, memos, visits, routeDays, att, unknown)
        }
    }

    /** The day's files as temporary tables, resolved to our ids (th_l the lines, th_v the calls). Returns the rows whose code is unknown. */
    private fun stage(h: Handle, date: LocalDate): Map<String, Long> {
        STAGE.forEach { h.execute(it) }
        copy(h, "th_days", "days-$date"); copy(h, "th_visits", "visits-$date"); copy(h, "th_lines", "lines-$date"); copy(h, "th_att", "attendance-$date")
        copy(h, "th_calls", "calls-$date", optional = true)
        for (t in listOf("th_days", "th_visits", "th_lines", "th_calls")) h.execute("ANALYZE $t")
        val unknown = linkedMapOf<String, Long>()
        for ((k, sql) in UNKNOWN) h.createQuery(sql).mapTo(Long::class.java).one().let { if (it > 0) unknown[k] = it }
        CORE.forEach { q -> h.createUpdate(q).also { if (":d" in q) it.bind("d", date) }.execute() }
        return unknown
    }

    /**
     * The routes of the shops back to [from]: an outlet's first placement starts on the day it was imported, so a report of an earlier date (Geo Fencing Progression, By Outlet Geo
     * Capture) finds no shop on any route. Only a first placement that starts later is moved. Returns the placements changed.
     */
    fun placementsFrom(from: LocalDate): Int = db.jdbi.withHandle<Int, Exception> { h ->
        h.createUpdate(
            """UPDATE app.outlet_placement_history p SET valid_from = :f WHERE p.valid_from > :f
                 AND NOT EXISTS (SELECT 1 FROM app.outlet_placement_history q WHERE q.outlet_id = p.outlet_id AND q.valid_from < p.valid_from)""",
        ).bind("f", from).execute()
    }

    /**
     * The call times, the no-internet flag and the zero-sale reason of a date loaded before the files carried them. Only rows of this load's own batch are touched; the guard that
     * keeps a phone's record unchanged stays in force for every other row and session. Returns the calls and memos changed.
     */
    fun retime(date: LocalDate): Pair<Int, Int> = db.jdbi.inTransaction<Pair<Int, Int>, Exception> { h ->
        stage(h, date)
        h.execute("SET LOCAL session_replication_role = 'replica'")
        fun run(sql: String) = h.createUpdate(sql).bind("d", date).bind("b", batchOf(date)).bind("s", "$set|$date").execute()
        val done = run(RETIME_VISIT) to run(RETIME_MEMO)
        h.execute("SET LOCAL session_replication_role = 'origin'")
        DROP.forEach { h.execute(it) }
        done
    }

    /**
     * The promotions the memos of a loaded date were given, as `app.memo_discount` rows. Each promotion of the files becomes one offer, INACTIVE from the start, so no phone ever
     * gets it. The amounts are a record of what the previous system paid: the memo's own money stays as loaded, because the source's price is the price before the incentive
     * (D-ASTHA-VALUE-01). A date is done once. Returns the rows written and the file rows without a memo.
     */
    fun promotions(date: LocalDate): Pair<Int, Long> = db.jdbi.inTransaction<Pair<Int, Long>, Exception> { h ->
        val done = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.memo_discount WHERE business_date = :d AND first_batch_uuid = :b)").bind("d", date).bind("b", batchOf(date)).mapTo(Boolean::class.java).one()
        if (done) return@inTransaction 0 to 0L
        h.execute("CREATE TEMP TABLE th_promos (route text, outlet text, title text, kind text, category text, qty bigint, value bigint) ON COMMIT DROP")
        copy(h, "th_promos", "promos-$date")
        // Several sets run side by side; the offers are made by one of them.
        h.execute("SELECT pg_advisory_xact_lock(hashtext('aron-test-history-offers'))")
        PROMO_OFFERS.forEach { h.execute(it) }
        PROMO_STAGE.forEach { q -> h.createUpdate(q).also { if (":d" in q) it.bind("d", date).bind("b", batchOf(date)) }.execute() }
        h.execute("SET LOCAL session_replication_role = 'replica'")
        val rows = h.createUpdate(PROMO).bind("d", date).bind("b", batchOf(date)).bind("s", "$set|$date").execute()
        h.execute("SET LOCAL session_replication_role = 'origin'")
        val lost = h.createQuery("SELECT count(*) FROM th_p WHERE memo_uuid IS NULL").mapTo(Long::class.java).one()
        for (t in listOf("th_promos", "th_p")) h.execute("DROP TABLE $t")
        rows to lost
    }

    /**
     * True when the day's calls carry the server's check ([retime] or a load since then wrote it) and the report rows were built from them, so a run that was cut off goes on where it
     * stopped. The first value: the calls are right; the second: so are the report rows.
     */
    fun state(date: LocalDate): Pair<Boolean, Boolean> = db.jdbi.withHandle<Pair<Boolean, Boolean>, Exception> { h ->
        val timed = h.createQuery(
            """SELECT EXISTS (SELECT 1 FROM app.visit WHERE business_date = :d AND first_batch_uuid = :b)
                  AND NOT EXISTS (SELECT 1 FROM app.visit WHERE business_date = :d AND first_batch_uuid = :b AND server_checked_at IS NULL)""",
        ).bind("d", date).bind("b", batchOf(date)).mapTo(Boolean::class.java).one()
        timed to (timed && h.createQuery(
            """SELECT NOT EXISTS (SELECT 1 FROM app.visit v WHERE v.business_date = :d AND v.first_batch_uuid = :b
                    AND NOT EXISTS (SELECT 1 FROM dw.fact_visit f WHERE f.business_date = :d AND f.visit_client_uuid = v.client_uuid AND f.server_verdict IS NOT NULL))""",
        ).bind("d", date).bind("b", batchOf(date)).mapTo(Boolean::class.java).one())
    }

    /** The route-days of this load on [date]. */
    private fun routesOf(date: LocalDate): List<Long> = db.jdbi.withHandle<List<Long>, Exception> { h ->
        h.createQuery(
            """SELECT DISTINCT route_id FROM app.route_day WHERE business_date = :d AND route_id IN (
                 SELECT route_id FROM app.visit WHERE business_date = :d AND first_batch_uuid = :b)
               UNION SELECT route_id FROM app.route_day WHERE business_date = :d AND exception_reason = :m ORDER BY 1""",
        ).bind("d", date).bind("b", batchOf(date)).bind("m", "test-history:$set").mapTo(Long::class.java).list()
    }

    /** Refreshes only the SR Efficiency rows of a day that is built already (a rule of that sheet changed); returns the rows written. */
    fun efficiency(date: LocalDate): Int = routesOf(date).let { rs -> db.jdbi.inTransaction<Int, Exception> { h -> RouteDayBulk.efficiency(h, date, rs) } }

    /** Milliseconds of each step of the last [aggregate], for the operator's log. */
    val timing = LinkedHashMap<String, Long>()
    private fun <T> timed(step: String, block: () -> T): T { val t = System.nanoTime(); return block().also { timing[step] = (System.nanoTime() - t) / 1_000_000 } }

    /**
     * The report tables of the loaded dates: the route-days first, then the zone-days. Route-days that hold nothing but this load's rows are built together ([RouteDayBulk]), the
     * others one by one by the production aggregator. Returns the route-days built.
     */
    fun aggregate(date: LocalDate, threads: Int, limit: Int = Int.MAX_VALUE, bulk: Boolean = true): Int {
        val routes = routesOf(date).take(limit)
        timing.clear()
        // Without statistics the planner reads the whole month for every route. They are taken again only when a table grew by a fifth: ANALYZE reads much and waits for a load that runs beside it.
        timed("statistics") {
            db.jdbi.useHandle<Exception> { h ->
                val month = "_y${date.year}m${"%02d".format(date.monthValue)}"
                h.createQuery("SELECT relname FROM pg_stat_user_tables WHERE schemaname = 'app' AND relname IN (<t>) AND (last_analyze IS NULL AND last_autoanalyze IS NULL OR n_mod_since_analyze > 0.2 * n_live_tup) ORDER BY 1")
                    .bindList("t", listOf("memo$month", "memo_line$month", "visit$month", "route_day")).mapTo(String::class.java).list().forEach { h.execute("ANALYZE app.$it") }
            }
        }
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val plain = if (!bulk) emptyList() else timed("plain") { db.jdbi.withHandle<List<Long>, Exception> { h -> RouteDayBulk.plain(h, date, batchOf(date), routes) } }
            val built = timed("bulk") { db.jdbi.inTransaction<Set<Long>, Exception> { h -> RouteDayBulk.rebuild(h, date, plain) } }
            val zones = built + timed("routes") { pool.invokeAll((routes - plain.toSet()).map { r -> Callable { db.jdbi.inTransaction<Set<Long>, Exception> { h -> h.execute(onePlan); Aggregator.rebuildRouteDay(h, r, date) } } }).flatMap { it.get() }.toSet() }
            timed("zones") { pool.invokeAll(zones.map { z -> Callable { db.jdbi.useTransaction<Exception> { h -> h.execute(onePlan); Aggregator.rebuildZoneDay(h, z, date) } } }).forEach { it.get() } }
        } finally { pool.shutdown() }
        return routes.size
    }

    private fun copy(h: Handle, table: String, name: String, optional: Boolean = false) {
        val raw = open("$name.tsv.gz") ?: if (optional) return else throw IllegalStateException("missing input")
        GZIPInputStream(raw, 1 shl 16).use { h.connection.unwrap(PGConnection::class.java).copyAPI.copyIn("COPY $table FROM STDIN WITH (FORMAT text, NULL '')", it) }
    }

    companion object {
        private val SET = Regex("^[a-z0-9]{1,20}$")

        private val STAGE = listOf(
            "CREATE TEMP TABLE th_days (route text, usr text, target int, visited int, sold int, at time) ON COMMIT DROP",
            "CREATE TEMP TABLE th_visits (route text, usr text, outlet text, at time, ok int, lat double precision, lng double precision, acc double precision, dist double precision, radius double precision) ON COMMIT DROP",
            "CREATE TEMP TABLE th_lines (route text, usr text, outlet text, sku text, qty bigint, price bigint, at time) ON COMMIT DROP",
            "CREATE TEMP TABLE th_calls (route text, outlet text, offline int, reason text) ON COMMIT DROP",
            "CREATE TEMP TABLE th_att (usr text, kind text, at time, lat double precision, lng double precision) ON COMMIT DROP",
        )
        private val DROP = listOf("th_days", "th_visits", "th_lines", "th_calls", "th_att", "th_l", "th_v").map { "DROP TABLE $it" }

        private val UNKNOWN = mapOf(
            "line_route" to "SELECT count(*) FROM th_lines x WHERE NOT EXISTS (SELECT 1 FROM app.route r WHERE r.code = x.route)",
            "line_outlet" to "SELECT count(*) FROM th_lines x WHERE x.outlet IS NULL OR NOT EXISTS (SELECT 1 FROM app.outlet o WHERE o.code = x.outlet)",
            "line_sku" to "SELECT count(*) FROM th_lines x WHERE NOT EXISTS (SELECT 1 FROM app.sku s WHERE s.short_name = x.sku)",
            "line_user" to "SELECT count(*) FROM th_lines x WHERE x.usr IS NULL OR NOT EXISTS (SELECT 1 FROM app.app_user u WHERE u.username = x.usr)",
            "visit_outlet" to "SELECT count(*) FROM th_visits x WHERE x.outlet IS NULL OR NOT EXISTS (SELECT 1 FROM app.outlet o WHERE o.code = x.outlet)",
        )

        /** The user of a row: the named account, else the route's primary assignee (an account that has left since). One visit per route, user and outlet; one line per SKU. */
        private const val WHO = "coalesce(u.id, (SELECT a.user_id FROM app.route_assignment a WHERE a.route_id = r.id AND a.kind = 'primary' ORDER BY a.valid_from DESC LIMIT 1))"
        private val CORE = listOf(
            """CREATE TEMP TABLE th_l ON COMMIT DROP AS
               SELECT route_id, user_id, outlet_id, sku_id, sum(qty)::int AS qty, max(price) AS price, min(at) AS at
                 FROM (SELECT r.id AS route_id, $WHO AS user_id, o.id AS outlet_id, s.id AS sku_id, x.qty, x.price, x.at
                         FROM th_lines x JOIN app.route r ON r.code = x.route JOIN app.outlet o ON o.code = x.outlet JOIN app.sku s ON s.short_name = x.sku
                         LEFT JOIN app.app_user u ON u.username = x.usr) q WHERE user_id IS NOT NULL GROUP BY 1, 2, 3, 4""",
            """CREATE TEMP TABLE th_v ON COMMIT DROP AS
               WITH v AS (SELECT DISTINCT ON (r.id, o.id) r.id AS route_id, $WHO AS user_id, o.id AS outlet_id, x.at, x.ok, x.lat, x.lng, x.acc, x.dist, x.radius
                            FROM th_visits x JOIN app.route r ON r.code = x.route JOIN app.outlet o ON o.code = x.outlet LEFT JOIN app.app_user u ON u.username = x.usr
                           ORDER BY r.id, o.id, x.at),
               l AS (SELECT route_id, user_id, outlet_id, min(at) AS at FROM th_l GROUP BY 1, 2, 3),
               m AS (SELECT coalesce(l.route_id, v.route_id) AS route_id, coalesce(l.user_id, v.user_id) AS user_id, coalesce(l.outlet_id, v.outlet_id) AS outlet_id,
                            coalesce(l.at, v.at) AS at, greatest(coalesce(v.at, l.at), l.at) AS done, v.ok, v.lat, v.lng, v.acc, v.dist, v.radius, l.outlet_id IS NOT NULL AS sold
                       FROM v FULL JOIN l ON l.route_id = v.route_id AND l.outlet_id = v.outlet_id)
               SELECT m.*, coalesce(c.offline = 1, false) AS offline, CASE WHEN NOT m.sold THEN c.reason END AS reason, zr.zone_id, coalesce(pl.cluster_id, o.cluster_id) AS cluster_id, o.channel, o.geo_class, GREATEST(wu.data_origin, o.data_origin, zr.data_origin) AS origin,
                      row_number() OVER (PARTITION BY m.user_id ORDER BY m.at, m.outlet_id, m.route_id) AS n,
                      count(*) FILTER (WHERE sold) OVER (PARTITION BY m.user_id ORDER BY m.at, m.outlet_id, m.route_id ROWS UNBOUNDED PRECEDING) AS memo_n
                 FROM m JOIN (SELECT r.id, r.data_origin, coalesce(app.route_zone_on(r.id, :d), r.zone_id) AS zone_id FROM app.route r WHERE r.code IN (SELECT route FROM th_days UNION SELECT route FROM th_visits UNION SELECT route FROM th_lines)) zr ON zr.id = m.route_id
                 JOIN app.outlet o ON o.id = m.outlet_id JOIN app.app_user wu ON wu.id = m.user_id
                 LEFT JOIN (SELECT r.id AS route_id, o.id AS outlet_id, max(x.offline) AS offline, max(x.reason) AS reason FROM th_calls x JOIN app.route r ON r.code = x.route
                              JOIN app.outlet o ON o.code = x.outlet GROUP BY 1, 2) c ON c.route_id = m.route_id AND c.outlet_id = m.outlet_id
                 LEFT JOIN app.outlet_placement_history pl ON pl.outlet_id = m.outlet_id AND pl.valid_from <= :d AND (pl.valid_to IS NULL OR pl.valid_to > :d)""",
            "ANALYZE th_l", "ANALYZE th_v",
        )
        private fun at(col: String) = "((CAST(:d AS date) + $col) AT TIME ZONE 'Asia/Dhaka')"
        private fun id(kind: String, more: String = "") = "md5(:s || '|$kind|' || v.route_id || '|' || v.user_id || '|' || v.outlet_id$more)::uuid"

        private val ROUTE_DAY = """
            INSERT INTO app.route_day AS t (route_id, business_date, planned, assigned_user_id, acting_user_id, state, target_outlets, target_frozen_at, logged_in_at, in_field_at,
                                            last_batch_at, synced_at, submit_received_at, sales_submitted_at, final_submitted_at, bundle_count, last_bundle_at, exception_reason)
            SELECT r.id, :d, true, $WHO, $WHO, 'final_submitted', x.target, ${at("time '08:30'")}, ${at("time '08:30'")}, ${at("time '08:45'")}, ${at("x.at")}, ${at("x.at")}, ${at("x.at")}, ${at("x.at")},
                   ${at("greatest(x.at, time '20:00')")}, 1, ${at("time '08:30'")}, 'test-history:' || split_part(:s, '|', 1)
              FROM (SELECT DISTINCT ON (route) * FROM th_days ORDER BY route, sold DESC) x JOIN app.route r ON r.code = x.route LEFT JOIN app.app_user u ON u.username = x.usr
             WHERE :b IS NOT NULL
            ON CONFLICT (route_id, business_date) DO UPDATE SET planned = true, assigned_user_id = excluded.assigned_user_id, acting_user_id = excluded.acting_user_id, state = excluded.state,
              target_outlets = excluded.target_outlets, target_frozen_at = excluded.target_frozen_at, logged_in_at = excluded.logged_in_at, in_field_at = excluded.in_field_at,
              last_batch_at = excluded.last_batch_at, synced_at = excluded.synced_at, submit_received_at = excluded.submit_received_at, sales_submitted_at = excluded.sales_submitted_at,
              final_submitted_at = excluded.final_submitted_at, bundle_count = 1, last_bundle_at = excluded.last_bundle_at, exception_reason = excluded.exception_reason
             WHERE NOT EXISTS (SELECT 1 FROM app.memo m WHERE m.route_id = t.route_id AND m.business_date = t.business_date)"""

        private val VISIT = """
            INSERT INTO app.visit (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, first_batch_uuid, received_at, visit_kind, outlet_id, opened_at, sequence_no,
                                   planned, fix_status, fix_lat, fix_lng, fix_accuracy_m, fix_is_mock, verdict, distance_m, radius_m_used, max_accuracy_m_used, location_basis, geo_action,
                                   close_client_uuid, close_received_at, close_captured_at, outcome_code, call_started_at, ended_at, is_zero_sale, captured_offline, zero_sale_reason_code, call_connection, zone_id, cluster_id, outlet_channel, outlet_geo_class, data_origin,
                                   server_verdict, server_distance_m, server_radius_m, server_max_accuracy_m, server_checked_at)
            SELECT ${id("v")}, ${id("v")}, :d, v.user_id, v.route_id, ${at("v.at")}, 1, :b, ${at("v.at")} + interval '10 minutes', 'sr_call', v.outlet_id, ${at("v.at")}, least(v.n, 1000),
                   true, CASE WHEN v.lat BETWEEN -90 AND 90 AND v.lng BETWEEN -180 AND 180 THEN 'ok' ELSE 'timeout' END,
                   CASE WHEN v.lat BETWEEN -90 AND 90 AND v.lng BETWEEN -180 AND 180 THEN v.lat END, CASE WHEN v.lat BETWEEN -90 AND 90 AND v.lng BETWEEN -180 AND 180 THEN v.lng END,
                   greatest(v.acc, 0), false, $VERDICT, greatest(v.dist, 0),
                   $RADIUS, 50, 'master', CASE WHEN v.ok = 1 THEN 'sale_allowed' ELSE 'force_sale' END,
                   ${id("c")}, ${at("v.done")} + interval '10 minutes', ${at("v.done")}, $OUTCOME, ${at("v.at")},
                   ${at("v.done")}, NOT v.sold, v.offline, v.reason, $CONNECTION, v.zone_id, v.cluster_id, v.channel, v.geo_class, v.origin,
                   $VERDICT, greatest(v.dist, 0), $RADIUS, 50, ${at("v.at")} + interval '10 minutes'
              FROM th_v v ORDER BY v.route_id, v.n"""

        /** The outcome a zero-sale reason stands for (`app.code_list_item`, attrs.outcome_hint of the list zero_sale_reason). */
        private const val OUTCOME = "CASE WHEN v.sold THEN 'sold' WHEN v.reason = 'outlet_closed_during_visit' THEN 'closed' WHEN v.reason = 'absence_of_owner' THEN 'owner_absent' ELSE 'zero_sale_stock_ok' END"
        private const val VERDICT = "CASE WHEN v.ok = 1 THEN 'in_range' WHEN v.lat IS NULL OR v.ok IS NULL THEN 'no_fix' ELSE 'out_of_range' END"
        private const val RADIUS = "least(greatest(coalesce(v.radius, 100), 10), 5000)::int"
        private const val CONNECTION = """CASE WHEN v.offline THEN '{"net_type":"none","online":false}'::jsonb END"""

        private val RETIME_VISIT = """
            UPDATE app.visit t SET opened_at = ${at("v.at")}, captured_at = ${at("v.at")}, call_started_at = ${at("v.at")}, ended_at = ${at("v.done")}, close_captured_at = ${at("v.done")},
                   outcome_code = $OUTCOME, captured_offline = v.offline, zero_sale_reason_code = v.reason, call_connection = $CONNECTION,
                   server_verdict = coalesce(t.server_verdict, t.verdict), server_distance_m = coalesce(t.server_distance_m, t.distance_m), server_radius_m = coalesce(t.server_radius_m, t.radius_m_used),
                   server_max_accuracy_m = coalesce(t.server_max_accuracy_m, t.max_accuracy_m_used), server_checked_at = coalesce(t.server_checked_at, t.received_at)
              FROM th_v v WHERE t.business_date = :d AND t.first_batch_uuid = :b AND t.client_uuid = ${id("v")}"""

        private val RETIME_MEMO = """
            UPDATE app.memo t SET committed_at = ${at("v.at")}, captured_at = ${at("v.at")}, captured_offline = v.offline
              FROM th_v v WHERE v.sold AND t.business_date = :d AND t.first_batch_uuid = :b AND t.client_uuid = ${id("m")}"""

        /** The memo number continues after the numbers the user already has on the day. */
        private val MEMO = """
            WITH g AS (SELECT route_id, user_id, outlet_id, sum(qty::bigint * price)::bigint AS gross, count(*) AS n FROM th_l GROUP BY 1, 2, 3),
            had AS (SELECT user_id, max(split_part(memo_no, '-', 3)::int) AS n FROM app.memo WHERE business_date = :d GROUP BY 1)
            INSERT INTO app.memo (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, first_batch_uuid, received_at, visit_client_uuid, outlet_id, memo_no,
                                  memo_kind, committed_at, captured_offline, price_list_date, price_type, gross_mtk, offer_discount_mtk, drp_discount_mtk, qc_deduction_mtk, round_adj_mtk, net_mtk, paid_mtk, due_mtk,
                                  is_credit, line_count, discount_line_count, qc_line_count, zone_id, cluster_id, outlet_channel, outlet_geo_class, data_origin)
            SELECT ${id("m")}, ${id("v")}, :d, v.user_id, v.route_id, ${at("v.at")}, 1, :b, ${at("v.at")} + interval '10 minutes', ${id("v")}, v.outlet_id,
                   u.username || '-' || to_char(CAST(:d AS date), 'YYMMDD') || '-' || lpad((coalesce(h.n, 0) + v.memo_n)::text, greatest(3, length((coalesce(h.n, 0) + v.memo_n)::text)), '0'),
                   'sale', ${at("v.at")}, v.offline, :d, 'outlet', g.gross, 0, 0, 0, (((g.gross + 5) / 10) * 10 - g.gross)::smallint, ((g.gross + 5) / 10) * 10, ((g.gross + 5) / 10) * 10, 0,
                   false, g.n, 0, 0, v.zone_id, v.cluster_id, v.channel, v.geo_class, v.origin
              FROM th_v v JOIN g USING (route_id, user_id, outlet_id) JOIN app.app_user u ON u.id = v.user_id LEFT JOIN had h ON h.user_id = v.user_id
             WHERE v.sold ORDER BY v.route_id, v.n"""

        private val LINE = """
            INSERT INTO app.memo_line (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, first_batch_uuid, received_at, memo_client_uuid, line_no, sku_id, line_kind,
                                       qty_entered, unit_entered, pack_factor, qty_base, price_type, price_valid_from, base_price_mtk, price_per_qty, gross_mtk, data_origin)
            SELECT ${id("l", " || '|' || v.sku_id")}, ${id("v")}, :d, v.user_id, v.route_id, ${at("v.at")}, 1, :b, ${at("v.at")} + interval '10 minutes', ${id("m")},
                   row_number() OVER (PARTITION BY v.route_id, v.user_id, v.outlet_id ORDER BY v.sku_id), v.sku_id, 'sale', v.qty, s.base_unit, 1, v.qty, 'outlet', :d, v.price, 1, v.qty::bigint * v.price, t.origin
              FROM th_l v JOIN app.sku s ON s.id = v.sku_id JOIN th_v t USING (route_id, user_id, outlet_id) ORDER BY v.route_id"""

        /** One inactive offer per promotion name, kind and category. */
        private const val PROMO_CODE = "'TH_' || upper(substr(md5(x.title || '|' || x.kind || '|' || x.category), 1, 12))"
        private val PROMO_OFFERS = listOf(
            "INSERT INTO app.offer (code, group_code, status) SELECT DISTINCT $PROMO_CODE, $PROMO_CODE, 'inactive' FROM th_promos x WHERE NOT EXISTS (SELECT 1 FROM app.offer o WHERE o.code = $PROMO_CODE)",
            """INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, threshold_qty_base, discount_mtk_per_unit, reward_sku_id, reward_qty_base, stacking, rule, change_reason)
               SELECT o.id, 1, CASE WHEN x.kind IN ('cash', 'card') THEN 'amount_per_unit' ELSE 'free_qty' END, 'line', x.title, DATE '2026-10-01', DATE '2026-12-31',
                      CASE WHEN x.kind NOT IN ('cash', 'card') THEN 1 END, CASE WHEN x.kind IN ('cash', 'card') THEN 1 END,
                      CASE WHEN x.kind NOT IN ('cash', 'card') THEN (SELECT min(p.sku_id) FROM dw.v_dim_product p WHERE p.category_code = x.category) END, CASE WHEN x.kind NOT IN ('cash', 'card') THEN 1 END,
                      'stackable', '{}'::jsonb, 'test history'
                 FROM (SELECT DISTINCT title, kind, category FROM th_promos) x JOIN app.offer o ON o.code = $PROMO_CODE WHERE o.current_version_id IS NULL""",
            "UPDATE app.offer o SET current_version_id = v.id FROM app.offer_version v WHERE v.offer_id = o.id AND o.current_version_id IS NULL AND o.code LIKE 'TH\\_%'",
        )

        /** The rows of the file on the memos of this load: the line is the biggest one of the promotion's category; without one the category's first SKU carries the category. */
        private val PROMO_STAGE = listOf(
            "ANALYZE th_promos",
            """CREATE TEMP TABLE th_p ON COMMIT DROP AS
               WITH m AS MATERIALIZED (SELECT DISTINCT ON (route_id, outlet_id) route_id, outlet_id, client_uuid, user_id, captured_at, received_at, data_origin
                                         FROM app.memo WHERE business_date = :d AND first_batch_uuid = :b ORDER BY route_id, outlet_id, gross_mtk DESC),
               l AS MATERIALIZED (SELECT DISTINCT ON (l.memo_client_uuid, p.category_code) l.memo_client_uuid, p.category_code, l.line_no, l.sku_id, l.qty_base
                                    FROM app.memo_line l JOIN dw.v_dim_product p ON p.sku_id = l.sku_id WHERE l.business_date = :d AND l.first_batch_uuid = :b
                                   ORDER BY l.memo_client_uuid, p.category_code, l.gross_mtk DESC, l.line_no),
               x AS MATERIALIZED (SELECT r.id AS route_id, u.id AS outlet_id, o.id AS offer_id, o.current_version_id, x.kind, x.category, sum(x.qty)::int AS qty, sum(x.value)::bigint AS value
                                    FROM th_promos x JOIN app.route r ON r.code = x.route JOIN app.outlet u ON u.code = x.outlet JOIN app.offer o ON o.code = $PROMO_CODE GROUP BY 1, 2, 3, 4, 5, 6)
               SELECT x.*, m.client_uuid AS memo_uuid, m.user_id, m.captured_at, m.received_at, m.data_origin, l.line_no, l.qty_base AS basis,
                      coalesce(l.sku_id, (SELECT min(p.sku_id) FROM dw.v_dim_product p WHERE p.category_code = x.category)) AS sku_id
                 FROM x LEFT JOIN m ON m.route_id = x.route_id AND m.outlet_id = x.outlet_id LEFT JOIN l ON l.memo_client_uuid = m.client_uuid AND l.category_code = x.category""",
        )
        private val PROMO = """
            INSERT INTO app.memo_discount (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, first_batch_uuid, received_at, memo_client_uuid, kind, sku_id, qty_base, value_mtk,
                                           offer_id, offer_version_id, basis_qty_base, line_no, data_origin, tier_no, prize_no)
            SELECT md5(:s || '|p|' || route_id || '|' || outlet_id || '|' || offer_id)::uuid, md5(:s || '|p|' || route_id || '|' || outlet_id || '|' || offer_id)::uuid, :d, user_id, route_id, captured_at, 1, :b, received_at,
                   memo_uuid, CASE WHEN kind IN ('cash', 'card') THEN 'offer' ELSE 'free_goods' END, sku_id, qty, value, offer_id, current_version_id, basis, line_no, data_origin,
                   CASE WHEN kind IN ('card', 'product') THEN 1 END, CASE WHEN kind = 'card' THEN 1 END
              FROM th_p WHERE memo_uuid IS NOT NULL ORDER BY route_id, outlet_id"""

        private val ATTENDANCE = """
            INSERT INTO app.attendance_event (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, first_batch_uuid, received_at, kind, fix_status, fix_lat, fix_lng)
            SELECT md5(:s || '|a|' || u.id || '|' || x.kind)::uuid, md5(:s || '|a|' || u.id || '|' || x.kind)::uuid, :d, u.id,
                   (SELECT rd.route_id FROM app.route_day rd WHERE rd.business_date = :d AND rd.acting_user_id = u.id ORDER BY rd.route_id LIMIT 1),
                   ${at("x.at")}, 1, :b, ${at("x.at")}, x.kind, CASE WHEN x.lat IS NULL THEN 'timeout' ELSE 'ok' END, x.lat, x.lng
              FROM (SELECT usr, kind, CASE WHEN kind = 'check_in' THEN min(at) ELSE max(at) END AS at, max(lat) AS lat, max(lng) AS lng FROM th_att GROUP BY 1, 2) x
              JOIN app.app_user u ON u.username = x.usr
             WHERE NOT EXISTS (SELECT 1 FROM app.attendance_event e WHERE e.user_id = u.id AND e.business_date = :d AND e.kind = x.kind)"""

        private val FINAL_SUBMIT = """
            INSERT INTO app.final_submit (client_uuid, zone_id, business_date, submitted_by, submitted_at, via)
            SELECT md5(:s || '|f|' || z.zone_id)::uuid, z.zone_id, :d, z.by_user, ${at("time '20:30'")}, 'app'
              FROM (SELECT DISTINCT r.zone_id, (SELECT min(u.id) FROM app.app_user u WHERE u.role = 'AMO' AND u.home_zone_id = r.zone_id) AS by_user FROM th_days x JOIN app.route r ON r.code = x.route) z
             WHERE z.by_user IS NOT NULL AND :b IS NOT NULL
               AND NOT EXISTS (SELECT 1 FROM app.final_submit f WHERE f.zone_id = z.zone_id AND f.business_date = :d AND f.reopened_at IS NULL)"""
    }
}

/**
 * `ARON_TEST_HISTORY=allow`, `ARON_TEST_HISTORY_SETS=w2,w3`, `..._FROM`, `..._TO`, `..._THREADS`, `..._PHASES=load,aggregate`; the files come from the input container
 * (`<prefix>/<set>/<name>`) or, for a local rehearsal, from `ARON_TEST_HISTORY_DIR`. The target is checked like every operator command.
 */
fun main() {
    val env = System.getenv()
    fun line(s: String) { println("ops: $s"); System.out.flush() }
    val code = try {
        if (env["ARON_TEST_HISTORY"] != "allow") throw IllegalStateException("not_allowed")
        val target = AccountsTarget.resolve(env["ARON_OPS_EXPECT_ENV"], env["ARON_OPS_EXPECT_DB_HOST"], env["ARON_OPS_ALLOW_PROD"] == "true", env["ARON_OPS_SYNTHETIC_REHEARSAL"] == "true", env)
        val threads = (env["ARON_TEST_HISTORY_THREADS"]?.toInt() ?: 3).coerceIn(1, 12)
        val from = LocalDate.parse(env.getValue("ARON_TEST_HISTORY_FROM")); val to = LocalDate.parse(env.getValue("ARON_TEST_HISTORY_TO"))
        val phases = (env["ARON_TEST_HISTORY_PHASES"] ?: "load,aggregate").split(',').toSet()
        val dir = env["ARON_TEST_HISTORY_DIR"]?.let { Path.of(it) }
        val blobs = if (dir == null) AzureOpsBlobs.fromEnvironment(env) else null
        val work = Files.createTempDirectory("th")
        val ds = Database.pool(target.dbUrl, env["ARON_DB_USER"], env["ARON_DB_PASSWORD"]?.takeIf { it.isNotBlank() }?.let(::Secret), threads + 1, "aron-test-history", connectionTimeoutMs = 60_000)
        ds.use {
            val db = Database(it)
            db.jdbi.useTransaction<Exception> { h -> Aggregator.refreshDimensions(h) }
            if ("placements" in phases) line("placements from=$from rows=${TestHistoryLoad(db, "all", { null }, ::line, LocalDate.now(java.time.ZoneId.of("Asia/Dhaka"))).placementsFrom(from)}")
            for (set in env.getValue("ARON_TEST_HISTORY_SETS").split(',')) {
                val open: (String) -> InputStream? = { n ->
                    if (dir != null) dir.resolve(set).resolve(n).takeIf(Files::exists)?.let(Files::newInputStream)
                    else work.resolve(n).let { f -> Files.deleteIfExists(f); blobs!!.download("test-history/$set/$n", f, 200_000_000); Files.newInputStream(f, java.nio.file.StandardOpenOption.DELETE_ON_CLOSE) }
                }
                val load = TestHistoryLoad(db, set, open, ::line, LocalDate.now(java.time.ZoneId.of("Asia/Dhaka")))
                for (d in generateSequence(from) { x -> x.plusDays(1).takeIf { y -> !y.isAfter(to) } }.filter { x -> x.dayOfWeek != java.time.DayOfWeek.FRIDAY }) {
                    val t0 = System.nanoTime()
                    if ("load" in phases) load.load(d).let { c -> line("load set=$set date=$d skipped=${c.skipped} lines=${c.lines} memos=${c.memos} visits=${c.visits} route_days=${c.routeDays} attendance=${c.attendance} unknown=${c.unknown} ms=${(System.nanoTime() - t0) / 1_000_000}") }
                    val t1 = System.nanoTime()
                    if ("promotions" in phases) { line("promotions set=$set date=$d ${load.promotions(d).let { c -> "rows=${c.first} no_memo=${c.second}" }} ms=${(System.nanoTime() - t1) / 1_000_000}"); continue }
                    if ("efficiency" in phases) { line("efficiency set=$set date=$d rows=${load.efficiency(d)} ms=${(System.nanoTime() - t1) / 1_000_000}"); continue }
                    val (right, built) = if ("redo" in phases || "load" !in phases && "retime" !in phases) false to false else load.state(d)
                    if (right && built) { line("day set=$set date=$d done already"); continue }
                    if ("retime" in phases && !right) line("retime set=$set date=$d ${load.retime(d).let { c -> "visits=${c.first} memos=${c.second}" }} ms=${(System.nanoTime() - t1) / 1_000_000}")
                    if ("aggregate" in phases) line("aggregate set=$set date=$d route_days=${load.aggregate(d, threads)} ms=${(System.nanoTime() - t1) / 1_000_000} steps=${load.timing}")
                }
            }
        }
        0
    } catch (e: Throwable) {
        // Never the message: a driver message can carry a value of the file. The SQLSTATE and the constraint name are ours.
        val sql = generateSequence(e as Throwable?) { it.cause }.filterIsInstance<org.postgresql.util.PSQLException>().firstOrNull()
        line("failed class=${e.javaClass.simpleName} state=${sql?.sqlState} constraint=${sql?.serverErrorMessage?.constraint} table=${sql?.serverErrorMessage?.table}" + if (e is IllegalStateException) " code=${e.message?.take(40)}" else "")
        if (env["ARON_TEST_HISTORY_DIR"] != null) e.printStackTrace()
        1
    }
    exitProcess(code)
}
