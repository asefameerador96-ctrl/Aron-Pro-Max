package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.exitIfFatal
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.rules.BusinessDate
import kotlinx.datetime.toJavaLocalDate
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * F-SYS-063 (D-23, D-131, D-132; docs/16 s13.1, V0001 + V0051): the worker's partition and retention job.
 *
 * 1. `app.ensure_partitions()` creates the monthly RANGE partitions of every registered parent through
 *    `partition_policy.ahead_months` (3) ahead, and its DEFAULT partition; idempotent.
 * 2. `app.default_partition_rows()`: a row in a `<parent>_default` partition means a month was missing when it was
 *    written; logged as an error (the alert), never moved by this job.
 * 3. `app.archive_candidates(today)`: partitions past their class's hot window get one `planned` row in
 *    `app.archive_manifest`. This build never exports and never drops a partition: export, verification and the drop
 *    (only after a verified upload) are the archive job of a later release (before month 12). Photo tiering is Blob
 *    lifecycle policy (infra).
 * 4. `app.client_error` rows past the telemetry keep window are deleted.
 * 5. `app.prune_ingest_registry()` (db V0120): registry rows last seen more than `cfg.retention.ingest_registry_days`
 *    ago are deleted in chunks of [registryChunk], each in its own transaction under a 60 s statement timeout, until a
 *    chunk comes back short, one fails, or [registryBudgetMs] is spent; tombstones, rows under review and matched memo
 *    uuids are kept (V0120 header). Idempotent: a second run deletes nothing new.
 * 6. `app.sync_batch` (D-SCALE-05, scale audit finding 6): the replay store had a DELETE grant "for expiry" since V0014 and no code that deleted.
 *    Rows whose replay window (`expires_at`) ended before the telemetry keep window (`app.retention_policy`, class `telemetry`, 12 months: the
 *    class V0051 names for this table) are deleted in chunks of [batchChunk], each in its own transaction under a 60 s statement timeout, at most
 *    [batchMaxChunks] chunks a run. The window is the policy's and not a few days, because the sync log report and the device-day facts count
 *    uploads from these rows by day: a shorter window would change the figures of past days. A row ingest can still replay is never touched
 *    (`expires_at` is far in the past), so ingest behaves as before. Safe with several worker replicas: a chunk runs under a transaction-level
 *    advisory lock taken without waiting, so one replica purges at a time and the others skip the step. Idempotent.
 *
 * 7. `app.analyze_partitioned()` (V0436): the statistics of every partitioned table of `app` and `dw`, which autovacuum never takes: at once when a table has none, else once a
 *    day between 00:00 and 06:00 Dhaka. Each table in its own transaction.
 *
 * Needs `jobs_rw` (EXECUTE on ensure_partitions, the manifest INSERT): the worker's `app_jobs` login when infra turns on
 * per-app logins (`dbPerAppLogins`, infra/sql/runtime-logins.sql); until then the worker runs as the admin login, which
 * holds those rights too. Each step in its own short transaction (`RetentionJobTest` runs it as `jobs_rw`).
 */
class RetentionJob(
    private val db: Database,
    private val clock: AronClock = AronClock.SYSTEM,
    private val everyHours: Long = 6,
    private val registryChunk: Int = 1000,
    private val registryBudgetMs: Long = 10 * 60 * 1000,
    private val batchChunk: Int = 10_000,
    private val batchMaxChunks: Int = 50,
) {
    private val log = LoggerFactory.getLogger("aron.retention")

    data class Report(
        val partitionsCreated: Int, val failedParents: Map<String, String>, val defaultRows: Map<String, Long>, val manifestsPlanned: Int,
        val clientErrorsDeleted: Int = 0,
        val registryRowsPruned: Long = 0,
        val syncBatchesPurged: Long = 0,
        val tablesAnalyzed: List<String> = emptyList(),
    )

    /** Each step on its own: a failure in one is logged and never skips the others. */
    fun tick(): Report {
        val today: LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
        val created = step("ensure partitions", 0) {
            db.jdbi.inTransaction<Int, Exception> { h ->
                // CREATE ... PARTITION OF takes an ACCESS EXCLUSIVE lock on the parent: never queue behind a long read
                // (and make every ingest insert queue behind us). The function's per-parent handler records a timeout in
                // partition_policy.last_error; the next run retries, with three months of slack.
                h.execute("SET LOCAL lock_timeout = '2s'")
                h.createQuery("SELECT app.ensure_partitions()").mapTo(Int::class.java).one()
            }
        }
        // ensure_partitions turns a parent's failure into last_error and a WARNING only: surface it as the alert.
        val failed = step("partition errors", emptyMap()) {
            db.jdbi.withHandle<Map<String, String>, Exception> { h ->
                h.createQuery("SELECT parent, last_error FROM app.partition_policy WHERE last_error IS NOT NULL").map { rs, _ -> rs.getString(1) to rs.getString(2) }.list().toMap()
            }
        }
        failed.forEach { (parent, err) -> log.error("retention: partitions of {} not created: {}", parent, err) }
        val defaults = step("default partition rows", emptyMap()) {
            db.jdbi.withHandle<Map<String, Long>, Exception> { h ->
                h.createQuery("SELECT parent, row_count FROM app.default_partition_rows()").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
            }
        }
        defaults.forEach { (parent, n) -> log.error("retention: {} row(s) in {}_default (a monthly partition was missing when they were written)", n, parent) }
        val planned = step("archive manifests", 0) {
            db.jdbi.inTransaction<Int, Exception> { h ->
                h.createUpdate(
                    """
                    INSERT INTO app.archive_manifest (parent, partition_name, month)
                    SELECT c.parent, c.partition_name, c.month FROM app.archive_candidates(:today) c
                    ON CONFLICT (partition_name) DO NOTHING
                    """.trimIndent(),
                ).bind("today", today).execute()
            }
        }
        // 4. Web error reports (app.client_error, db V0069, retention class telemetry): not partitioned and never archived,
        // so rows past the class's keep window are deleted, at most 10 000 per run. A no-op while the table is missing.
        // (app.app_error refuses DELETE by trigger since V0007: its retention waits on the archive job.)
        val clientErrors = step("client errors", 0) {
            db.jdbi.inTransaction<Int, Exception> { h ->
                val exists = h.createQuery("SELECT to_regclass('app.client_error') IS NOT NULL").mapTo(Boolean::class.java).one()
                if (!exists) return@inTransaction 0
                val keep = h.createQuery("SELECT keep_months FROM app.retention_policy WHERE retention_class = 'telemetry'").mapTo(Int::class.javaObjectType).findOne().orElse(null)
                    ?: return@inTransaction 0
                h.createUpdate(
                    "DELETE FROM app.client_error WHERE id IN (SELECT id FROM app.client_error WHERE business_date < :cutoff ORDER BY id LIMIT 10000)",
                ).bind("cutoff", today.minusMonths(keep.toLong())).execute()
            }
        }
        if (clientErrors > 0) log.info("retention: {} client error report(s) past the telemetry window deleted", clientErrors)
        // A failed chunk ends the loop but keeps the count of the chunks already committed.
        var pruned = 0L
        val started = System.nanoTime()
        while (true) {
            val n = step("ingest registry", -1) {
                db.jdbi.inTransaction<Int, Exception> { h ->
                    h.execute("SET LOCAL statement_timeout = '60s'")
                    h.createQuery("SELECT app.prune_ingest_registry(:now, :limit)")
                        .bind("now", java.time.OffsetDateTime.ofInstant(clock.now(), java.time.ZoneOffset.UTC)).bind("limit", registryChunk)
                        .mapTo(Int::class.java).one()
                }
            }
            if (n < 0) break
            pruned += n
            if (n < registryChunk || (System.nanoTime() - started) / 1_000_000 > registryBudgetMs) break
        }
        if (pruned > 0) log.info("retention: {} ingest registry row(s) past cfg.retention.ingest_registry_days pruned", pruned)
        // 6. The batch replay store. -1 = the step failed, -2 = another replica holds the purge; both end this run's loop.
        var batches = 0L
        for (i in 1..batchMaxChunks) {
            val n = step("sync batches", -1) {
                db.jdbi.inTransaction<Int, Exception> { h ->
                    val keep = h.createQuery("SELECT keep_months FROM app.retention_policy WHERE retention_class = 'telemetry'").mapTo(Int::class.javaObjectType).findOne().orElse(null)
                        ?: return@inTransaction 0
                    if (!h.createQuery("SELECT pg_try_advisory_xact_lock(:k)").bind("k", SYNC_BATCH_PURGE_LOCK).mapTo(Boolean::class.java).one()) return@inTransaction -2
                    h.execute("SET LOCAL statement_timeout = '60s'")
                    h.createUpdate(
                        """
                        DELETE FROM app.sync_batch
                         WHERE (device_id, batch_uuid) IN (SELECT device_id, batch_uuid FROM app.sync_batch WHERE expires_at < :cutoff ORDER BY expires_at LIMIT :limit)
                           AND expires_at < :cutoff
                        """.trimIndent(),
                    ).bind("cutoff", today.minusMonths(keep.toLong())).bind("limit", batchChunk).execute()
                }
            }
            if (n < 0) break
            batches += n
            if (n < batchChunk) break
        }
        if (batches > 0) log.info("retention: {} sync batch row(s) past the telemetry keep window deleted", batches)
        // 7. Statistics of the partitioned tables. A table without any is done now; the daily renewal waits for the night, because it reads a sample of every month.
        val hour = clock.now().atZone(java.time.ZoneId.of("Asia/Dhaka")).hour
        val due = step("statistics due", emptyList()) {
            db.jdbi.withHandle<List<String>, Exception> { h ->
                h.createQuery(
                    """
                    SELECT n.nspname || '.' || c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE c.relkind = 'p' AND n.nspname IN ('app', 'dw')
                       AND (pg_stat_get_last_analyze_time(c.oid) IS NULL OR :night AND pg_stat_get_last_analyze_time(c.oid) < now() - interval '18 hours') ORDER BY 1
                    """.trimIndent(),
                ).bind("night", hour < 6).mapTo(String::class.java).list()
            }
        }
        val analyzed = due.filter { table ->
            step("statistics of $table", false) {
                db.jdbi.inTransaction<Boolean, Exception> { h ->
                    h.execute("SET LOCAL statement_timeout = '15min'")
                    h.execute("SET LOCAL lock_timeout = '5s'")
                    h.createQuery("SELECT app.analyze_partitioned(:t)").bind("t", table).mapTo(Boolean::class.java).one()
                }
            }
        }
        if (analyzed.isNotEmpty()) log.info("retention: statistics taken of {}", analyzed)
        return Report(created, failed, defaults, planned, clientErrors, pruned, batches, analyzed)
    }

    private fun <T> step(name: String, fallback: T, body: () -> T): T = runCatching(body).getOrElse { e ->
        log.error("retention step '{}' failed", name, e)
        fallback
    }

    private companion object {
        /** The advisory lock of the sync batch purge (one purger at a time across replicas); an arbitrary constant, used nowhere else. */
        const val SYNC_BATCH_PURGE_LOCK = 0x41726F6E_5342_0006L
    }

    fun start() {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "retention").apply { isDaemon = true } }.scheduleWithFixedDelay({
            runCatching { tick() }.onSuccess { r ->
                if (r.partitionsCreated > 0 || r.manifestsPlanned > 0) log.info("retention: {} partition(s) created, {} archive manifest(s) planned", r.partitionsCreated, r.manifestsPlanned)
            }.onFailure { it.exitIfFatal(log, "retention"); log.error("retention job failed", it) }
        }, 1, everyHours * 60, TimeUnit.MINUTES)
    }
}
