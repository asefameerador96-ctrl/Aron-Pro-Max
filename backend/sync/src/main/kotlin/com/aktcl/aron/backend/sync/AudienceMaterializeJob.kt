package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.audience.AudienceEval
import com.aktcl.aron.backend.platform.audience.AudienceMeasures
import com.aktcl.aron.backend.platform.exitIfFatal
import kotlinx.serialization.json.Json
import org.jdbi.v3.core.Handle
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The worker job that freezes the membership of an audience version (lane audience-rules, V0338, contract 1.57.0). There is exactly ONE run per version
 * (`app.audience_run.audience_version_id` is UNIQUE) and it is written once: `complete` with its members and their evidence, or `refused` with a code. Nothing is ever
 * recomputed, so a memo of any day is always judged against the same list the phone held; refreshing an audience means publishing a new version.
 *
 * One pass takes the versions with no run, EACH IN ITS OWN TRANSACTION (one failing version is logged by class and does not stop the others; it is taken again by the next pass):
 *  1. the version's advisory lock (a second worker replica waits), then "no run yet" is checked again;
 *  2. PRECONDITION: no live `route_day_agg` dirty key inside the window (that kind is the only one that rebuilds `dw.agg_daily_outlet_sku`; a dead key is ignored). While there
 *     is one and the version is younger than [WAIT] by the injected clock, the version is left for the next pass; after that the run is refused `aggregates_not_ready`;
 *  3. the rule is evaluated under a 120 second statement timeout ([AudienceEval.evaluate], the same function the preview uses);
 *  4. the run row, then the members in batches. Mixed units and more than [maxMembers] members are refusals. A refused run is final for the version.
 * An Exception is logged and the schedule goes on; an Error ends the process through [exitIfFatal]. First pass 3 minutes after start, then 5 minutes after each pass ends.
 */
class AudienceMaterializeJob(private val db: Database, private val clock: AronClock = AronClock.SYSTEM, private val maxMembers: Int = AudienceMeasures.MAX_MEMBERS) {
    private val log = LoggerFactory.getLogger("aron.audience-materialize")

    /** What one pass did: runs written `complete`, runs written `refused`, versions left waiting for the aggregates. */
    data class Pass(val complete: Int, val refused: Int, val waiting: Int)

    private enum class Outcome { COMPLETE, REFUSED, WAITING, NOTHING }

    /** One pass. Called by one thread at a time. */
    fun runOnce(): Pass {
        val now = clock.now()
        val asOf = AudienceEval.asOfMonth(now)
        val candidates = db.jdbi.withHandle<List<Long>, Exception> { h ->
            h.createQuery("SELECT v.id FROM app.audience_def_version v WHERE NOT EXISTS (SELECT 1 FROM app.audience_run r WHERE r.audience_version_id = v.id) ORDER BY v.id")
                .mapTo(Long::class.java).list()
        }
        var complete = 0; var refused = 0; var waiting = 0
        for (vid in candidates) {
            try {
                when (db.jdbi.inTransaction<Outcome, Exception> { h -> materialize(h, vid, now, asOf) }) {
                    Outcome.COMPLETE -> complete++
                    Outcome.REFUSED -> refused++
                    Outcome.WAITING -> waiting++
                    Outcome.NOTHING -> {}
                }
            } catch (e: Exception) {
                log.error("audience version {} failed: {}", vid, e.javaClass.simpleName)
            }
        }
        return Pass(complete, refused, waiting)
    }

    private fun materialize(h: Handle, vid: Long, now: Instant, asOf: LocalDate): Outcome {
        h.createQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))) x").bind("k", "audience-run:$vid").mapTo(Int::class.java).one()
        if (h.createQuery("SELECT EXISTS (SELECT 1 FROM app.audience_run WHERE audience_version_id = :v)").bind("v", vid).mapTo(Boolean::class.java).one()) return Outcome.NOTHING
        val (treeText, lookback, createdAt) = h.createQuery("SELECT tree::text, lookback_months, created_at FROM app.audience_def_version WHERE id = :v").bind("v", vid)
            .map { rs, _ -> Triple(rs.getString(1), rs.getInt(2), rs.getTimestamp(3).toInstant()) }.one()
        val from = AudienceEval.windowFrom(asOf, lookback)
        val pending = h.createQuery(
            "SELECT EXISTS (SELECT 1 FROM app.dirty_key WHERE kind = 'route_day_agg' AND dead_at IS NULL AND business_date >= :wf AND business_date < :wt)",
        ).bind("wf", from).bind("wt", asOf).mapTo(Boolean::class.java).one()
        if (pending) {
            if (Duration.between(createdAt, now) < WAIT) return Outcome.WAITING
            insertRun(h, vid, asOf, from, "refused", AudienceMeasures.AGGREGATES_NOT_READY, 0, activeOutlets(h), AudienceEval.sha256OfIds(emptyList()))
            return Outcome.REFUSED
        }
        val tree = AudienceMeasures.parseTree(Json.parseToJsonElement(treeText), "tree")
        h.execute("SET LOCAL statement_timeout = '120s'")
        val r = AudienceEval.evaluate(h, tree, lookback, asOf, maxMembers + 1)
        val refusal = when {
            r.mixedUnits -> AudienceMeasures.MIXED_UNITS
            r.memberCount > maxMembers -> AudienceMeasures.TOO_MANY_MEMBERS
            else -> null
        }
        if (refusal != null) {
            insertRun(h, vid, asOf, from, "refused", refusal, 0, r.evaluated, AudienceEval.sha256OfIds(emptyList()))
            return Outcome.REFUSED
        }
        val runId = insertRun(h, vid, asOf, from, "complete", null, r.members.size, r.evaluated, r.membersSha) ?: return Outcome.NOTHING
        r.members.chunked(BATCH).forEach { chunk ->
            val b = h.prepareBatch("INSERT INTO app.audience_member (run_id, outlet_id, evidence) VALUES (:r, :o, CAST(:e AS jsonb)) ON CONFLICT DO NOTHING")
            chunk.forEach { m -> b.bind("r", runId).bind("o", m.outletId).bind("e", m.evidence.toString()).add() }
            b.execute()
        }
        return Outcome.COMPLETE
    }

    private fun activeOutlets(h: Handle): Int = h.createQuery("SELECT count(*) FROM app.outlet WHERE status = 'active'").mapTo(Int::class.java).one()

    /** Writes the one run row of the version; null when another writer got there first. The watermark is read in the same statement (null when the projector never wrote the row). */
    private fun insertRun(h: Handle, vid: Long, asOf: LocalDate, from: LocalDate, status: String, refusal: String?, members: Int, evaluated: Int, sha: ByteArray): Long? =
        h.createQuery(
            "INSERT INTO app.audience_run (audience_version_id, as_of_month, window_from, window_to, status, refusal_code, member_count, evaluated_outlets, members_sha256, watermark_at) " +
                "VALUES (:v, :asof, :wf, :wt, :st, :rc, :mc, :ev, :sha, (SELECT last_updated_at FROM dw.summary_freshness WHERE table_name = 'agg_daily_outlet_sku')) " +
                "ON CONFLICT (audience_version_id) DO NOTHING RETURNING id",
        ).bind("v", vid).bind("asof", asOf).bind("wf", from).bind("wt", asOf).bind("st", status).bind("rc", refusal).bind("mc", members).bind("ev", evaluated).bind("sha", sha)
            .mapTo(Long::class.java).findOne().orElse(null)

    fun start() {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "audience-materialize").apply { isDaemon = true } }.scheduleWithFixedDelay({
            runCatching { runOnce() }.onSuccess { p -> if (p.complete > 0 || p.refused > 0 || p.waiting > 0) log.info("audience materialise: {} complete, {} refused, {} waiting", p.complete, p.refused, p.waiting) }
                .onFailure { it.exitIfFatal(log, "audience materialise"); log.error("audience materialise pass failed: {}", it.javaClass.simpleName) }
        }, 3, 5, TimeUnit.MINUTES)
    }

    companion object {
        /** How long a version waits for the aggregates of its window before its run is refused. */
        val WAIT: Duration = Duration.ofHours(6)
        private const val BATCH = 1_000
    }
}
