package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.contract.ProblemCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.http.decodeURLPart
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong

/** What a request is worth under pressure (docs/24 s3.6: dashboards and reports are shed first, the sync batch last). */
enum class LoadClass { INGEST, READ, OTHER }

/**
 * Admission control and backpressure (N-056): a bounded, short buffer in front of the sync batch, and an immediate shed of dashboards and reports
 * whenever ingest is under pressure or the database pool has callers waiting. A refused request is `429` with `Retry-After` and jitter, answered before
 * any work or write, so an accepted batch is never half-done and a phone simply retries later (the batch is idempotent by client uuid anyway).
 *
 * @param ingestCapacity batches in flight per replica (cfg.api.inflight_batches_per_replica, default 64)
 * @param readCapacity concurrent dashboard and report requests per replica
 * @param ingestQueueWaitMs how long a batch may wait for a slot before it is refused (the buffer)
 * @param readShedAtIngestFraction reads are refused once this share of the ingest slots is busy
 * @param readQueueWaitMs how long a read may wait for a slot and for a pool without waiters (one dashboard load is nine reads at once, more than a small pool serves
 *   together); 0 refuses at once. Ingest pressure is never waited out: it refuses a read immediately, also one that is waiting.
 * @param dbWaiting callers currently waiting for a database connection (Hikari `threadsAwaitingConnection`); reads are shed when above 0
 */
class AdmissionControl(
    val ingestCapacity: Int = 64, val readCapacity: Int = 16, val ingestQueueWaitMs: Long = 750, val readShedAtIngestFraction: Double = 0.5,
    private val dbWaiting: () -> Int = { 0 }, val readQueueWaitMs: Long = 0,
) {
    private val ingest = Semaphore(ingestCapacity)
    private val reads = Semaphore(readCapacity)
    val admitted = mapOf(LoadClass.INGEST to AtomicLong(), LoadClass.READ to AtomicLong(), LoadClass.OTHER to AtomicLong())
    val shed = mapOf(LoadClass.INGEST to AtomicLong(), LoadClass.READ to AtomicLong(), LoadClass.OTHER to AtomicLong())

    /** Routing decodes percent escapes and ignores empty and `.` segments, so the class is decided on that same normal form (`/v1/sync/%62atch`, `/v1//sync/batch`). */
    internal fun normalise(raw: String): String {
        val decoded = runCatching { raw.decodeURLPart() }.getOrDefault(raw)
        val segs = decoded.split('/').filter { it.isNotEmpty() && it != "." }
        return "/" + segs.joinToString("/")
    }

    fun classify(method: String, rawPath: String): LoadClass {
        val path = normalise(rawPath)
        return when {
            method == "POST" && path == "/v1/sync/batch" -> LoadClass.INGEST
            // Reads: dashboards, report queries and exports, app home, team views. A write under them (a take-action note) is not a read and is never shed.
            (method == "GET" || method == "HEAD") && (path.startsWith("/v1/dashboards") || path.startsWith("/v1/reports") || path.startsWith("/v1/report-exports") || path == "/v1/app/home" || path.startsWith("/v1/team/")) -> LoadClass.READ
            method == "POST" && path.startsWith("/v1/reports/") -> LoadClass.READ
            // D-SCALE-04 (scale audit finding 5): the national cards are reads sent as POST (the filter is the body); as OTHER they were never shed, so a
            // dashboard storm could take the write pool from the phones. Every POST under this prefix is a read (cards, breakdown, FF Geo pins, the users list).
            method == "POST" && path.startsWith("/v1/dashboards/national/") -> LoadClass.READ
            // Lane national-tracking: the Daily Tracking grid and the Leaderboard are national-scope reads sent as POST.
            method == "POST" && (path.startsWith("/v1/dashboards/tracking/") || path.startsWith("/v1/leaderboard/")) -> LoadClass.READ
            else -> LoadClass.OTHER
        }
    }

    /** Returns a release function when admitted; throws the 429 problem when not. The buffer wait suspends (it never parks a server thread) and is cancellable. */
    suspend fun admit(cls: LoadClass): () -> Unit {
        when (cls) {
            LoadClass.OTHER -> { admitted.getValue(cls).incrementAndGet(); return {} }
            LoadClass.INGEST -> {
                val ok = ingest.tryAcquire() || (ingestQueueWaitMs > 0 && withTimeoutOrNull(ingestQueueWaitMs) { ingest.acquire(); true } == true)
                if (!ok) throw refuse(cls, 5, 60)
                admitted.getValue(cls).incrementAndGet()
                return { ingest.release() }
            }
            LoadClass.READ -> {
                val until = System.nanoTime() + readQueueWaitMs * 1_000_000
                while (true) {
                    if (ingestCapacity - ingest.availablePermits >= ingestCapacity * readShedAtIngestFraction) throw refuse(cls, 30, 60)
                    // A failing pool probe never fails a dashboard: it counts as no waiters.
                    if (runCatching { dbWaiting() }.getOrDefault(0) <= 0 && reads.tryAcquire()) break
                    if (System.nanoTime() >= until) throw refuse(cls, 30, 60)
                    delay(READ_POLL_MS)
                }
                admitted.getValue(cls).incrementAndGet()
                return { reads.release() }
            }
        }
    }

    private companion object { const val READ_POLL_MS = 25L }

    private fun refuse(cls: LoadClass, minS: Int, maxS: Int): ApiProblem {
        shed.getValue(cls).incrementAndGet()
        val retry = ThreadLocalRandom.current().nextInt(minS, maxS + 1)   // jitter: phones and browsers that were refused together do not return together
        return ApiProblem(ProblemCode.ERR_RATE_LIMITED, "the service is busy; retry after $retry s", retryAfterS = retry, headers = mapOf("Retry-After" to retry.toString()))
    }
}

/** Wraps every call: admitted calls hold their slot until the response is complete. Install after the platform's error handling. */
fun Application.installAdmissionControl(control: AdmissionControl) {
    intercept(ApplicationCallPipeline.Plugins) {
        val release = control.admit(control.classify(call.request.httpMethod.value, call.request.path()))
        try { proceed() } finally { release() }
    }
}
