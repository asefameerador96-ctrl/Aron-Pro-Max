package com.aktcl.aron.core.sync

import com.aktcl.aron.contract.RecordAck
import com.aktcl.aron.contract.SyncBatchResponse
import com.aktcl.aron.contract.RecordOutcomeCode
import com.aktcl.aron.core.database.entity.OutboxState
import kotlinx.serialization.json.jsonObject
import kotlin.math.min
import kotlin.random.Random

/** Sync limits of the docs/24 s9.5 registry (`cfg.sync.*`) with their Phase 1 defaults; config delivery is F-SYS-053. */
data class SyncPolicy(
    /** `cfg.sync.batch_max_rows` (D24-30). */
    val batchMaxRows: Int = 200,
    /** `cfg.sync.batch_max_kb_raw`: uncompressed record bytes per batch. */
    val batchMaxRawBytes: Int = 256 * 1024,
    /** `cfg.sync.family_skip_after`: definitive failures after which a row moves behind the others. */
    val familySkipAfter: Int = 5,
    /** `cfg.sync.row_max_retries`: definitive failures after which a row is `rejected(retry_exhausted)` locally. */
    val rowMaxRetries: Int = 10,
    /** Batches per run: bounds one run (and its wake lock, `cfg.sync.wakelock_max_s`); the next trigger continues. */
    val maxBatchesPerRun: Int = 25,
    /** `cfg.sync.retry_backoff_s`. */
    val retryBackoffS: Int = 2,
    /** `cfg.sync.retry_cap_s`. */
    val retryCapS: Int = 300,
) {
    init {
        require(batchMaxRows in 1..500) { "batch_max_rows must be 1..500 (contract maxItems)" }
        require(batchMaxRawBytes > 0 && familySkipAfter > 0 && rowMaxRetries > 0 && maxBatchesPerRun > 0)
    }
}

/**
 * What one ack does to its outbox row (docs/24 s4.5, s4.6). [transient] (D-SCALE-01): the row goes back to `pending` for a fault of the
 * SERVER (a `server_error` ack, or a `parent_missing` answered while that fault lasts); it is not a failure of the row and never counts
 * toward `row_max_retries`.
 */
data class AckTarget(val state: String, val code: String?, val transient: Boolean = false)

object AckRules {
    const val RETRY_EXHAUSTED = "retry_exhausted"
    const val ATTENDANCE_DUPLICATE = "attendance_duplicate"
    val SERVER_ERROR = RecordOutcomeCode.SERVER_ERROR.wire
    val PARENT_MISSING = RecordOutcomeCode.PARENT_MISSING.wire

    /** True for an `attendance_event` row whose payload says `closed_by = "phone"` (the phone closed a forgotten day). */
    fun isPhoneClose(recordType: String, payloadJson: String): Boolean = recordType == "attendance_event" && runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(payloadJson).jsonObject["payload"]?.jsonObject?.get("closed_by") as? kotlinx.serialization.json.JsonPrimitive)?.content == "phone"
    }.getOrDefault(false)

    /**
     * Maps the server's ack of a row that has already failed [failures] times (`outbox.attempts`). `accepted` and `duplicate` are stored; a
     * server fault ([isServerFault]; a `parent_missing` while [serverFault] says the run met one: the parent was held back by it) goes back
     * to `pending` uncounted; any other
     * retryable reject goes back to `pending` until [rowMaxRetries], then is `rejected(retry_exhausted)` locally (still
     * counted in reconciliation); a final reject and a quarantine are terminal for the phone. A status this build does
     * not know keeps the row pending: it is never marked stored on a guess, and it is never dropped.
     */
    fun target(ack: RecordAck, failures: Int, rowMaxRetries: Int, phoneClose: Boolean = false, serverFault: Boolean = false): AckTarget = when (ack.status) {
        "accepted", "duplicate" -> AckTarget(OutboxState.ACKED, null)
        // contract 1.19.0: the server already holds a check-out for that day (the rep's own, or another phone's close): the phone's close is DONE, never an error shown to the rep
        // D-AGATE-24 (item 10): the row is kept with `last_code = attendance_duplicate` on its ACKED state, so the phone's sync digest can leave it out (the server's registry does not count it: it
        // holds another close, not this row); no refusal is shown for an acked row
        "rejected" -> if (phoneClose && ack.code == ATTENDANCE_DUPLICATE) AckTarget(OutboxState.ACKED, ATTENDANCE_DUPLICATE)
            // D-SCALE-01: a fault of the server is not a failure of the row: kept pending, nothing counted, never parked by it
            else if (isServerFault(ack) || (serverFault && ack.code == PARENT_MISSING && isRetryable(ack))) AckTarget(OutboxState.PENDING, ack.code, transient = true)
            else if (isRetryable(ack)) retry(ack.code, failures + 1, rowMaxRetries) else AckTarget(OutboxState.REJECTED, ack.code)
        "quarantined" -> AckTarget(OutboxState.QUARANTINED, ack.code)
        else -> retry("unknown_status:${ack.status}".take(60), failures + 1, rowMaxRetries)
    }

    /** True when [target] counts as one more definitive failure of the row (it goes back, or is exhausted); a server fault never does. */
    fun isFailure(t: AckTarget): Boolean = !t.transient && (t.state == OutboxState.PENDING || t.code == RETRY_EXHAUSTED)

    /**
     * D-SCALE-01: a retryable `server_error` ack: the record's family failed on the server with an unexpected error (a database stall, a
     * lock pile-up). The record itself is healthy, so the answer says nothing about the row.
     */
    fun isServerFault(ack: RecordAck): Boolean = ack.status == "rejected" && ack.code == SERVER_ERROR && isRetryable(ack)

    /** `retryable` as sent; when absent, the code catalogue decides; an unknown code is retried (it is never lost). */
    fun isRetryable(ack: RecordAck): Boolean =
        ack.retryable ?: RecordOutcomeCode.entries.firstOrNull { it.wire == ack.code }?.retryable ?: true

    /** [failuresAfter] includes the failure being recorded now. */
    fun retry(code: String?, failuresAfter: Int, rowMaxRetries: Int): AckTarget =
        if (failuresAfter >= rowMaxRetries) AckTarget(OutboxState.REJECTED, RETRY_EXHAUSTED) else AckTarget(OutboxState.PENDING, code)

    /** A quarantine resolution (s4.5): accepted counts as stored, discarded as rejected; null for an unknown value. */
    fun resolution(value: String): AckTarget? = when (value) {
        "accepted", "accepted_with_fix" -> AckTarget(OutboxState.ACKED, "resolved_$value")
        "discarded" -> AckTarget(OutboxState.REJECTED, "discarded")
        else -> null
    }
}

/** Retry delays of docs/24 s4.7. */
object Backoff {
    /** min(cap, base × 2^(attempt−1)) × U(0.5, 1.0): full jitter on the upper half. */
    fun delayMs(attempt: Int, policy: SyncPolicy, random: Random = Random.Default): Long {
        val exp = min(30, (attempt - 1).coerceAtLeast(0))
        val raw = min(policy.retryCapS.toLong() * 1000, policy.retryBackoffS.toLong() * 1000 * (1L shl exp))
        return (raw * random.nextDouble(0.5, 1.0)).toLong()
    }

    /** A server `Retry-After` replaces the computed delay: × U(0.8, 1.2), capped at 900 s. */
    fun retryAfterMs(retryAfterS: Int, random: Random = Random.Default): Long =
        min(900_000L, (retryAfterS.coerceAtLeast(0) * 1000L * random.nextDouble(0.8, 1.2)).toLong())

    /** A batch response's `hold_s` pauses automatic triggers for hold_s × U(1.0, 1.2). */
    fun holdMs(holdS: Int, random: Random = Random.Default): Long =
        (holdS.coerceAtLeast(0) * 1000L * random.nextDouble(1.0, 1.2)).toLong()
}

/**
 * Server resolutions of quarantined records (s4.5), stashed by client_uuid until the row is quarantined on the phone; they
 * arrive in batch answers and bundle deltas. [drain] applies every stash entry it can and keeps the rest.
 */
internal object ResolutionStash {
    suspend fun drain(db: com.aktcl.aron.core.database.AronDatabase, now: String) {
        val meta = db.referenceDao()
        val outbox = db.outboxDao()
        val prefix = com.aktcl.aron.core.database.repo.ReferenceRepository.KEY_RESOLUTION_PREFIX
        for (stash in meta.metaWithPrefix(prefix)) {
            val uuid = stash.key.removePrefix(prefix)
            val t = AckRules.resolution(stash.value) ?: run { meta.deleteMeta(stash.key); null } ?: continue
            val row = outbox.byClientUuid(uuid)
            val done = row == null || outbox.applyResolution(uuid, t.state, t.code!!, now) > 0 ||
                row.state == com.aktcl.aron.core.database.entity.OutboxState.ACKED || row.state == com.aktcl.aron.core.database.entity.OutboxState.REJECTED
            if (done) meta.deleteMeta(stash.key)
        }
    }
}
