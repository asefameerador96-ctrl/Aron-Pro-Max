package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.exitIfFatal
import org.jdbi.v3.core.Handle
import org.slf4j.LoggerFactory
import kotlinx.datetime.toJavaLocalDate
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The aggregation worker (F-SYS-015, docs/24 s6.3, s12.4). Two steps, both safe to run in any number of replicas:
 *  1. [project]: reads `app.domain_event` after the consumer's position and marks the affected route-days dirty
 *     (a late, voided or resolved record dirties its own business date, never today's).
 *  2. [drain]: claims dirty keys with FOR UPDATE SKIP LOCKED, rebuilds the route-day (then dirties its zone-day),
 *     and deletes a key only when its dirty_count is unchanged since the claim, so a key dirtied again meanwhile stays queued.
 * A claim older than [lease] is taken over, which covers a crashed worker.
 */
class AggregationWorker(
    private val db: Database,
    private val clock: AronClock = AronClock.SYSTEM,
    private val workerId: String = "worker-" + java.util.UUID.randomUUID().toString().take(8),
    private val lease: Duration = Duration.ofMinutes(2),
    private val config: com.aktcl.aron.backend.platform.ServerConfig? = null,
    private val gapGrace: Duration = Duration.ofSeconds(60),
) {
    /** Test seam: runs inside the rebuild transaction, just before the key is released. */
    internal var beforeRelease: (kind: String, subject: Long, date: LocalDate) -> Unit = { _, _, _ -> }
    private val log = LoggerFactory.getLogger("aron.analytics.worker")

    /**
     * Outbox ids are taken before commit, so a transaction that took id 6 can commit after one that took id 7. Reading `id > position`
     * and moving the position to the highest id seen would lose id 6 for ever. Instead the worker remembers the ids it has not seen
     * ([missing], with the time it noticed the gap), re-reads them each pass, and moves the durable position only up to the first
     * id still missing. A gap older than [gapGrace] is a rolled-back transaction (ids are never reused) and is dropped.
     */
    private val missing = java.util.TreeMap<Long, Instant>()
    private var scanned = 0L

    /** Reads up to [limit] new outbox events (and any previously missing ids that have since committed) and dirties route-days. */
    fun project(limit: Int = 1000): Int = db.jdbi.inTransaction<Int, Exception> { h ->
        h.execute("INSERT INTO app.event_consumer (consumer) VALUES (?) ON CONFLICT DO NOTHING", CONSUMER)
        val pos = h.createQuery("SELECT last_event_id FROM app.event_consumer WHERE consumer = :c FOR UPDATE").bind("c", CONSUMER).mapTo(Long::class.java).one()
        if (scanned < pos) { scanned = pos; missing.headMap(pos, true).clear() }
        val now = clock.now()
        val fresh = h.createQuery(
            "SELECT id, event_type, aggregate_id, business_date, payload->>'route_id' AS route_id, payload->>'user_id' AS user_id, source_client_uuid FROM app.domain_event WHERE id > :p ORDER BY id LIMIT :l",
        ).bind("p", scanned).bind("l", limit).map(::event).list()
        val holes = if (missing.isEmpty()) emptyList() else h.createQuery(
            "SELECT id, event_type, aggregate_id, business_date, payload->>'route_id' AS route_id, payload->>'user_id' AS user_id, source_client_uuid FROM app.domain_event WHERE id = ANY(:ids) ORDER BY id",
        ).bindArray("ids", Long::class.javaObjectType, missing.keys.toList()).map(::event).list()
        for (e in holes + fresh) {
            for (route in routesOf(h, e)) h.execute("SELECT app.mark_dirty('route_day_agg', ?, ?, ?)", route, e.date, e.type)
            for ((route, date) in earlierMemoDays(h, e)) h.execute("SELECT app.mark_dirty('route_day_agg', ?, ?, ?)", route, date, e.type)
        }
        holes.forEach { missing.remove(it.id) }
        var prev = scanned
        for (e in fresh) {
            if (e.id - prev in 2..MAX_TRACKED_GAP) for (g in prev + 1 until e.id) missing[g] = now
            prev = e.id
        }
        scanned = prev
        missing.entries.removeIf { Duration.between(it.value, now) >= gapGrace }
        val safe = if (missing.isEmpty()) scanned else missing.firstKey() - 1
        if (safe > pos) h.createUpdate("UPDATE app.event_consumer SET last_event_id = :i, updated_at = now() WHERE consumer = :c").bind("i", safe).bind("c", CONSUMER).execute()
        holes.size + fresh.size
    }

    private fun event(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") n: org.jdbi.v3.core.statement.StatementContext) =
        Ev(rs.getLong("id"), rs.getString("event_type"), rs.getString("aggregate_id"), rs.getObject("business_date", LocalDate::class.java),
            rs.getString("route_id")?.toLongOrNull(), rs.getString("user_id")?.toLongOrNull(), rs.getObject("source_client_uuid", java.util.UUID::class.java))

    private data class Ev(val id: Long, val type: String, val aggregateId: String, val date: LocalDate, val routeId: Long?, val userId: Long?, val source: java.util.UUID?)

    /**
     * The route-days an event touches: the payload's route; else the route of the record named by `source_client_uuid` (the record
     * itself, or the memo/visit a void, close or payment record points at); else, for a user-level event (risk signal reviewed),
     * every route that user visited that day.
     */
    private fun routesOf(h: Handle, e: Ev): List<Long> {
        e.routeId?.let { return listOf(it) }
        e.source?.let { src ->
            val sql = """
                SELECT route_id FROM app.memo WHERE business_date = :d AND route_id IS NOT NULL AND (client_uuid = :u OR voided_by_client_uuid = :u OR superseded_by_client_uuid = :u)
                UNION SELECT route_id FROM app.visit WHERE business_date = :d AND route_id IS NOT NULL AND (client_uuid = :u OR close_client_uuid = :u)
                UNION SELECT route_id FROM app.due_collection WHERE business_date = :d AND route_id IS NOT NULL AND client_uuid = :u
                UNION SELECT route_id FROM app.stock_movement WHERE business_date = :d AND route_id IS NOT NULL AND client_uuid = :u
            """
            val r = h.createQuery(sql).bind("u", src).bind("d", e.date).mapTo(Long::class.java).list()
            if (r.isNotEmpty()) return r
        }
        if (e.type.startsWith("route_day.")) e.aggregateId.toLongOrNull()?.let { id ->
            return h.createQuery("SELECT route_id FROM app.route_day WHERE id = :i").bind("i", id).mapTo(Long::class.java).list()
        }
        e.userId?.let { u ->
            return h.createQuery("SELECT DISTINCT route_id FROM app.visit WHERE user_id = :u AND business_date = :d AND route_id IS NOT NULL").bind("u", u).bind("d", e.date).mapTo(Long::class.java).list()
        }
        return emptyList()
    }

    /**
     * Data-architecture review finding 6: a void or an edit also dirties the route-day of the memo it ends, whatever the
     * event's own date and route (a void after midnight, an edit of an earlier day's memo, a void sent from another
     * route), so the sale's day is never left overstated. Indexed lookups only (`UNIQUE (client_uuid, business_date)`):
     * `memo.voided` names the voided memo in `aggregate_id`; `memo.created` of an editing memo reaches the edited one
     * through its `supersedes_client_uuid`. Other events cost nothing here. A repeated dirty is harmless.
     */
    private fun earlierMemoDays(h: Handle, e: Ev): List<Pair<Long, LocalDate>> {
        val id = runCatching { java.util.UUID.fromString(e.aggregateId) }.getOrNull() ?: return emptyList()
        // Each statement binds exactly the names it uses (never rely on Jdbi's unused-binding default).
        val q = when (e.type) {
            "memo.voided" -> h.createQuery("SELECT route_id, business_date FROM app.memo WHERE client_uuid = :id AND route_id IS NOT NULL")
                .bind("id", id)
            "memo.created" -> h.createQuery(
                "SELECT o.route_id, o.business_date FROM app.memo n JOIN app.memo o ON o.client_uuid = n.supersedes_client_uuid " +
                    "WHERE n.client_uuid = :id AND n.business_date = :d AND n.supersedes_client_uuid IS NOT NULL AND o.route_id IS NOT NULL",
            ).bind("id", id).bind("d", e.date)
            else -> return emptyList()
        }
        return q.map { rs, _ -> rs.getLong(1) to rs.getObject(2, LocalDate::class.java) }.list()
    }

    /**
     * Processes up to [limit] claimed keys of one pass. Returns the number rebuilt. A key whose rebuild throws is backed off (5 s, doubling to 15 min)
     * and, after [MAX_ATTEMPTS] failures, goes dead (`dead_at`) and is no longer claimed until [redrive] or new data (`mark_dirty`) revives it.
     * A rebuild that changes the figures of a closed business date appends to `dw.agg_restatement_log` ([Restatements]).
     */
    fun drain(limit: Int = 200): Int {
        var done = 0
        val today = com.aktcl.aron.rules.BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
        for (kind in listOf("route_day_agg", "device_day_agg", "zone_day_agg")) {
            val claimed = claim(kind, limit)
            for (k in claimed) {
                try {
                    db.jdbi.useTransaction<Exception> { h ->
                        when (kind) {
                            "route_day_agg" -> Restatements.around(h, "route", k.subject, k.date, today, k.reason) { Aggregator.rebuildRouteDay(h, k.subject, k.date, threshold()) }
                                .forEach { z -> h.execute("SELECT app.mark_dirty('zone_day_agg', ?, ?, ?)", z, k.date, k.reason ?: "route_day_rebuilt") }
                            "device_day_agg" -> Aggregator.rebuildDeviceDay(h, k.subject, k.date)
                            else -> Restatements.around(h, "zone", k.subject, k.date, today, k.reason) { Aggregator.rebuildZoneDay(h, k.subject, k.date, threshold()) }
                        }
                        beforeRelease(kind, k.subject, k.date)
                        h.createUpdate("DELETE FROM app.dirty_key WHERE kind = :k AND subject_id = :s AND business_date = :d AND dirty_count = :c")
                            .bind("k", kind).bind("s", k.subject).bind("d", k.date).bind("c", k.count).execute()
                    }
                    done++
                } catch (e: Exception) {
                    log.error("aggregation of {} {} {} failed; backing the key off", kind, k.subject, k.date, e)
                    runCatching { backOff(kind, k, e) }
                }
            }
        }
        return done
    }

    /** Releases the claim of a failed key with the next attempt later (exponential, capped), or dead after [MAX_ATTEMPTS]. */
    private fun backOff(kind: String, k: Key, e: Exception) = db.jdbi.useHandle<Exception> { h ->
        h.createUpdate(
            """
            UPDATE app.dirty_key SET claimed_at = NULL, claimed_by = NULL, attempts = attempts + 1,
                   last_error = :err, not_before = CAST(:now AS timestamptz) + make_interval(secs => least(CAST(:base AS int) * power(2, attempts), CAST(:cap AS int))),
                   dead_at = CASE WHEN attempts + 1 >= CAST(:max AS int) THEN CAST(:now AS timestamptz) END
             WHERE kind = :k AND subject_id = :s AND business_date = :d AND claimed_by = :w
            """,
        ).bind("err", (e.javaClass.simpleName + ": " + (e.message ?: "")).replace("\u0000", " ").take(500)).bind("now", clock.now())
            .bind("base", BACKOFF_BASE_SECONDS).bind("cap", BACKOFF_CAP_SECONDS).bind("max", MAX_ATTEMPTS)
            .bind("k", kind).bind("s", k.subject).bind("d", k.date).bind("w", workerId).execute()
    }

    /** Gives dead keys (optionally one kind, subject, date) another chance: clears the dead mark, the attempts and the back-off. Returns the keys revived. */
    fun redrive(kind: String? = null, subject: Long? = null, date: LocalDate? = null): Int = db.jdbi.inTransaction<Int, Exception> { h ->
        h.createUpdate(
            """
            UPDATE app.dirty_key SET dead_at = NULL, attempts = 0, not_before = NULL, claimed_at = NULL, claimed_by = NULL
             WHERE dead_at IS NOT NULL AND (CAST(:k AS text) IS NULL OR kind = :k) AND (CAST(:s AS bigint) IS NULL OR subject_id = :s)
               AND (CAST(:d AS date) IS NULL OR business_date = :d)
            """,
        ).bind("k", kind).bind("s", subject).bind("d", date).execute()
    }

    private data class Key(val subject: Long, val date: LocalDate, val count: Int, val reason: String?)

    private fun claim(kind: String, limit: Int): List<Key> = db.jdbi.inTransaction<List<Key>, Exception> { h ->
        h.createQuery(
            """
            UPDATE app.dirty_key d SET claimed_at = :now, claimed_by = :w
             WHERE (d.kind, d.subject_id, d.business_date) IN (
               SELECT kind, subject_id, business_date FROM app.dirty_key
                WHERE kind = :k AND (claimed_at IS NULL OR claimed_at < :stale) AND dead_at IS NULL AND (not_before IS NULL OR not_before <= :now)
                ORDER BY (kind = 'route_day_agg' AND EXISTS (SELECT 1 FROM app.route_day rd WHERE rd.route_id = dirty_key.subject_id
                                 AND rd.business_date = dirty_key.business_date AND rd.logged_in_at IS NOT NULL)) DESC,
                         business_date DESC, last_dirtied_at LIMIT :l FOR UPDATE SKIP LOCKED)
            RETURNING d.subject_id, d.business_date, d.dirty_count, d.reason
            """,
        ).bind("now", clock.now()).bind("w", workerId).bind("k", kind).bind("stale", clock.now().minus(lease)).bind("l", limit)
            .map { rs, _ -> Key(rs.getLong(1), rs.getObject(2, LocalDate::class.java), rs.getInt(3), rs.getString(4)) }.list()
    }

    /** Runs project and drain until both are idle: the synchronous form tests and the nightly rebuild use. */
    fun runUntilIdle(): Int {
        scanStale()
        var total = 0
        while (true) {
            val p = project()
            val d = drain()
            total += d
            if (p == 0 && d == 0) { markFresh(); return total }
        }
    }

    private var staleScanAt: Instant = clock.now().minus(Duration.ofMinutes(10))

    /** Route-days the outbox does not announce (no row yet, new positions): see [DashboardSummaries.dirtyStale]. */
    private fun scanStale() {
        val from = staleScanAt
        staleScanAt = clock.now()
        runCatching {
            db.jdbi.useHandle<Exception> { h ->
                if (DashboardSummaries.ready(h)) DashboardSummaries.dirtyStale(h, from, com.aktcl.aron.rules.BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate())
            }
        }.onFailure { log.error("stale route-day scan failed", it) }
    }

    /** Nothing is left to project or rebuild: the national dashboard's summary tables are current as of now. */
    private fun markFresh() = db.jdbi.useHandle<Exception> { h ->
        if (DashboardSummaries.ready(h)) {
            // tso-manual B2: the dw-only midnight auto-submit stamp is removed (D-TSO-MAN-30); AutoFinalSubmitJob (B3) writes app.final_submit.
            DashboardSummaries.touchFreshness(h, clock.now())
        }
    }

    /** Queues a full rebuild of one business date (every route that has a route-day or any record that day): the repair tool. */
    fun requestRebuild(date: LocalDate): Int = db.jdbi.inTransaction<Int, Exception> { h ->
        h.createQuery(
            """
            SELECT route_id FROM app.route_day WHERE business_date = :d
            UNION SELECT route_id FROM app.visit WHERE business_date = :d AND route_id IS NOT NULL
            UNION SELECT route_id FROM app.memo WHERE business_date = :d AND route_id IS NOT NULL
            UNION SELECT route_id FROM app.due_collection WHERE business_date = :d AND route_id IS NOT NULL
            UNION SELECT route_id FROM app.web_entry_route_day WHERE business_date = :d
            """,
        ).bind("d", date).mapTo(Long::class.java).list().onEach { h.execute("SELECT app.mark_dirty('route_day_agg', ?, ?, 'rebuild')", it, date) }.size
            .also {
                h.createQuery("SELECT DISTINCT device_id FROM app.sync_batch WHERE (received_at AT TIME ZONE 'Asia/Dhaka')::date = :d").bind("d", date).mapTo(Long::class.java).list()
                    .forEach { dev -> h.execute("SELECT app.mark_dirty('device_day_agg', ?, ?, 'rebuild')", dev, date) }
            }
    }

    /**
     * Runs once per [marker] (a row in `app.event_consumer`, so every replica and restart agrees): marks dirty every route-day with a
     * record in the last [maxDays] days, so the worker rebuilds them with the current rules. Used after a rule change that attributes
     * old days differently (D-REPORTS-ASWAS-01: the as-was zone, product tree and role); the range rebuild service is for everything else.
     * Returns the number of route-days queued; 0 when the marker already exists.
     */
    fun rebuildOnce(marker: String, maxDays: Int = 120): Int = db.jdbi.inTransaction<Int, Exception> { h ->
        if (h.createUpdate("INSERT INTO app.event_consumer (consumer, last_event_id) VALUES (:c, 0) ON CONFLICT DO NOTHING").bind("c", marker).execute() == 0) return@inTransaction 0
        val today = com.aktcl.aron.rules.BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
        h.createQuery(
            """
            SELECT count(*) FROM (SELECT app.mark_dirty('route_day_agg', k.route_id, k.business_date, 'rebuild_once') FROM (
              SELECT route_id, business_date FROM app.route_day WHERE business_date >= :from
              UNION SELECT route_id, business_date FROM app.visit WHERE business_date >= :from AND route_id IS NOT NULL
              UNION SELECT route_id, business_date FROM app.memo WHERE business_date >= :from AND route_id IS NOT NULL
              UNION SELECT route_id, business_date FROM app.due_collection WHERE business_date >= :from AND route_id IS NOT NULL
              UNION SELECT route_id, business_date FROM app.web_entry_route_day WHERE business_date >= :from) k) q
            """,
        ).bind("from", today.minusDays(maxDays.toLong())).mapTo(Int::class.java).one()
    }

    private val firstPassLogged = java.util.concurrent.atomic.AtomicBoolean(false)
    private val lastInterruptLogNanos = java.util.concurrent.atomic.AtomicLong(0L)

    /** Test seam: the pass body. */
    internal var passBody: () -> Unit = { rebuildOnce(ASWAS_MARKER); refreshDimensionsIfDue(); runUntilIdle(); reconcileIfDue() }

    /**
     * One loop pass. A failure is logged at ERROR with what a diagnosis needs and nothing that can carry data: the exception class, the classes of
     * the cause chain, the SQLState of an SQLException (a code), and the stack frames (class, method, file, line), never an exception message.
     * An Exception is logged and the loop goes on; an Error is logged once and ends the process ([exitIfFatal]), so the platform restarts the revision (a worker that is alive but no longer aggregates is the worst state); an interrupt restores the flag and logs a WARN with the class only, at most once a minute; the first successful pass of the process logs one INFO with its duration.
     */
    internal fun pass() {
        val started = System.nanoTime()
        try {
            passBody()
            if (firstPassLogged.compareAndSet(false, true)) log.info("first aggregation pass completed in {} ms", (System.nanoTime() - started) / 1_000_000)   // a deploy log shows positively that the worker aggregates
        }
        catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            // Not silent: the class only (never a message), at most once a minute.
            val now = System.nanoTime(); val last = lastInterruptLogNanos.get()
            if ((last == 0L || now - last >= 60_000_000_000L) && lastInterruptLogNanos.compareAndSet(last, now)) log.warn("aggregation pass interrupted: {}", e.javaClass.name)
        }
        catch (e: Exception) { log.error("aggregation pass failed: {}", scrubbed(e)) }
        catch (e: Error) { e.exitIfFatal(log, "aggregation pass") }
    }

    /** Background loop for the `worker` role: poll every [interval] (default 5 s keeps the 60 s freshness goal with room). */
    fun start(interval: Duration = Duration.ofSeconds(5)): ScheduledExecutorService {
        val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "aggregation-worker").apply { isDaemon = true } }
        ex.scheduleWithFixedDelay({ pass() }, 0, interval.toMillis(), TimeUnit.MILLISECONDS)
        return ex
    }

    /**
     * The nightly reconcile ([Reconciler]) runs once per Dhaka business date, from 01:00 Dhaka: the replica that moves the `dw-reconcile` consumer's
     * `updated_at` past the start of the date wins, so any number of replicas and restarts run it once. Returns the result, or null when not due / lost.
     */
    fun reconcileIfDue(): Reconciler.Result? {
        val now = clock.now()
        val dhaka = now.atZone(java.time.ZoneId.of("Asia/Dhaka"))
        if (dhaka.hour < 1) return null
        val dayStart = dhaka.toLocalDate().atStartOfDay(java.time.ZoneId.of("Asia/Dhaka")).toInstant()
        val won = db.jdbi.inTransaction<Boolean, Exception> { h ->
            h.execute("INSERT INTO app.event_consumer (consumer, last_event_id, updated_at) VALUES (?, 0, ?) ON CONFLICT DO NOTHING", RECONCILE_CONSUMER, dayStart.minusSeconds(1))
            h.createUpdate("UPDATE app.event_consumer SET updated_at = :now WHERE consumer = :c AND updated_at < :start").bind("now", now).bind("c", RECONCILE_CONSUMER).bind("start", dayStart).execute() == 1
        }
        if (!won) return null
        return runCatching { Reconciler(db, clock).run() }.onFailure { log.error("nightly reconcile failed", it) }.getOrNull()
    }

    private var dimsAt = java.time.Instant.EPOCH

    /** Dimensions change rarely: refreshed at start and then every ten minutes, not on every poll. */
    private fun refreshDimensionsIfDue() {
        if (clock.now().isBefore(dimsAt.plus(Duration.ofMinutes(10)))) return
        db.jdbi.useHandle<Exception> { Aggregator.refreshDimensions(it) }
        dimsAt = clock.now()
    }

    private fun threshold(): Int = runCatching { config?.int("cfg.geo.suspicious_score_threshold") }.getOrNull() ?: Aggregator.DEFAULT_SUSPICIOUS_THRESHOLD

    companion object { const val CONSUMER = "dw-projector"; const val RECONCILE_CONSUMER = "dw-reconcile"; const val MAX_ATTEMPTS = 8; private const val BACKOFF_BASE_SECONDS = 5; private const val BACKOFF_CAP_SECONDS = 900; const val ASWAS_MARKER = "dw-rebuild-aswas-1"; private const val MAX_TRACKED_GAP = 10_000L }
}

/** Class names, SQLStates and stack frames of [t] and its cause chain: no message, so nothing a row could have put into one. */
internal fun scrubbed(t: Throwable): String {
    val chain = generateSequence(t) { it.cause }.take(8).toList()
    val states = chain.mapNotNull { (it as? java.sql.SQLException)?.sqlState }
    val frames = chain.last().stackTrace.take(12).joinToString(" <- ")
    return "class=${t.javaClass.name} causes=${chain.drop(1).joinToString(">") { it.javaClass.name }.ifEmpty { "none" }} sqlstate=${states.firstOrNull() ?: "none"} frames=$frames"
}
