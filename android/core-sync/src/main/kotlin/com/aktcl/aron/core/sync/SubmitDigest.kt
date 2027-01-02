package com.aktcl.aron.core.sync

import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.AronApiClient
import com.aktcl.aron.core.network.CallAuth
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * D-NIGHT-DAYCLOSE-01, contract 1.9 queue row 4 (shape fixed in docs/requests/contract-v1.9-shapes-backend-core.md on
 * lane/backend-core): the `digest` member of `GET /v1/sync/totals`. LANE-LOCAL PARSER until the generated 1.9 DTOs land
 * (then swap to `SyncTotalsResponse.digest`); a server without the member answers null and the screen keeps the login totals.
 */
data class SubmitDigest(
    /** Per record type, the rows of THIS phone the server holds an outcome for (`device.received`); null without a phone token. */
    val deviceReceived: Map<String, Int>?,
    val rejected: List<Rejected>,
    val truncated: Boolean,
    /** M-13: the server's business figures for the login and date (`business_totals`, contract 1.14.0); null from an older server or when unreadable. */
    val businessTotals: ServerBusinessTotals? = null,
) {
    /** `RejectedRecordView`: a row of this login and date the server did not store. */
    data class Rejected(
        val clientUuid: String,
        val type: String,
        val businessDate: String,
        /** `rejected`, `parked` or `quarantined`. */
        val status: String,
        val code: String,
        val final: Boolean,
        val fromThisDevice: Boolean,
        val memoNo: String?,
        val outletId: Long?,
    )

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** The `digest` of a totals answer; null when absent or unreadable (never throws). */
        fun parse(body: String): SubmitDigest? = runCatching {
            val d = (JSON.parseToJsonElement(body) as JsonObject)["digest"] as? JsonObject ?: return null
            val byType = d["by_type"] as? JsonObject
            val device = byType?.let { m ->
                val out = HashMap<String, Int>()
                var any = false
                m.forEach { (t, v) ->
                    val dev = (v as? JsonObject)?.get("device") as? JsonObject
                    if (dev != null) { any = true; out[t] = (dev["received"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0 }
                }
                out.takeIf { any }
            }
            val rejected = (d["rejected"] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
                Rejected(
                    clientUuid = s("client_uuid") ?: return@mapNotNull null, type = s("type") ?: return@mapNotNull null,
                    businessDate = s("business_date") ?: return@mapNotNull null, status = s("status") ?: return@mapNotNull null,
                    code = s("code") ?: return@mapNotNull null,
                    final = (o["final"] as? JsonPrimitive)?.content == "true",
                    fromThisDevice = (o["from_this_device"] as? JsonPrimitive)?.content == "true",
                    memoNo = s("memo_no"), outletId = (o["outlet_id"] as? JsonPrimitive)?.content?.toLongOrNull(),
                )
            }
            SubmitDigest(device, rejected, (d["rejected_truncated"] as? JsonPrimitive)?.content == "true", parseBusinessTotals(d["business_totals"] as? JsonObject))
        }.getOrNull()

        /** `SubmitBusinessTotals`: every member is required by the contract, so one missing or unreadable member gives no figures at all (never half a column). */
        private fun parseBusinessTotals(b: JsonObject?): ServerBusinessTotals? {
            b ?: return null
            fun long(o: JsonObject, k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
            fun perSku(k: String): Map<Long, Long>? {
                val out = LinkedHashMap<Long, Long>()
                for (e in (b[k] as? JsonArray ?: return null)) {
                    val o = e as? JsonObject ?: return null
                    out[long(o, "sku_id") ?: return null] = long(o, "qty_base") ?: return null
                }
                return out
            }
            return ServerBusinessTotals(
                outletsVisited = long(b, "outlets_visited")?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null,
                sold = perSku("sold") ?: return null, stockIssued = perSku("stock_issued") ?: return null, qc = perSku("qc") ?: return null,
                promotionMtk = long(b, "promotion_mtk") ?: return null,
            )
        }
    }
}

/**
 * M-13: `SalesSubmitDigest.business_totals` as the server sends it: quantities in base units per SKU id (the phone turns them into the
 * category rows of its own column with its SKU master), the discount in integer milli-taka.
 */
data class ServerBusinessTotals(
    val outletsVisited: Int,
    val sold: Map<Long, Long>,
    val stockIssued: Map<Long, Long>,
    val qc: Map<Long, Long>,
    val promotionMtk: Long,
)

/** `GET /v1/sync/totals?business_date=` read for its `digest` only (the Server column keeps the stored `server_totals`). */
fun interface SubmitDigestApi {
    suspend fun fetch(token: String, businessDate: String): ApiResult<SubmitDigest?>
}

class SyncTotalsDigestApi(private val client: AronApiClient) : SubmitDigestApi {
    override suspend fun fetch(token: String, businessDate: String): ApiResult<SubmitDigest?> = client.call(
        path = PATH,
        auth = CallAuth.Bearer(token),
        build = { url(client.origin.path(PATH).newBuilder().addQueryParameter("business_date", businessDate).build()); get() },
        decode = { body, _ -> SubmitDigest.parse(body) },
    )

    companion object {
        const val PATH = "/v1/sync/totals"
    }
}

/**
 * One digest per user and date for the Sales Submit screen, read when the screen asks (open, Sync data, Submit) and kept
 * for [maxAgeMs] so a submit does not wait on a second round trip. Offline, refused or an older server: null (the screen
 * then compares with the login totals, D-TSO-DAYCLOSE-SCREEN-01). Never throws.
 */
class SubmitDigestSource(
    private val userId: Long,
    private val auth: UploadAuth,
    private val api: SubmitDigestApi,
    private val nowMs: () -> Long,
    private val maxAgeMs: Long = 30_000,
    /** The longest a read may take: the Sales Submit tap never waits on a weak link longer than this (checker). */
    private val timeoutMs: Long = 5_000,
) {
    /** Date, read time and answer; a failed or empty read is kept too, so a refresh and the Submit after it never retry it twice. */
    @Volatile private var cached: Triple<String, Long, SubmitDigest?>? = null
    @Volatile private var connection = 0

    /** D-SUBMIT-LIVE-01: the connection came back: a kept "no answer", or one still on its way from before, no longer stands for the server. */
    fun connectionReturned() { connection++; if (cached?.third == null) cached = null }

    suspend fun digest(businessDate: String): SubmitDigest? {
        cached?.let { (d, at, v) -> if (d == businessDate && nowMs() - at in 0 until maxAgeMs) return v }
        val asked = connection
        val answer = try {
            // the token read is inside the cap too (a refresh may touch the network)
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                withFreshToken(userId, auth) { token -> api.fetch(token, businessDate) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (answer != null || asked == connection) cached = Triple(businessDate, nowMs(), answer)
        return answer
    }

    companion object {
        /** A source that always answers [digest] (previews, and feature tests without the network module). */
        fun answering(digest: SubmitDigest?): SubmitDigestSource = SubmitDigestSource(
            0,
            object : UploadAuth { override suspend fun token(userId: Long) = "fixed"; override suspend fun refresh(userId: Long, rejected: String?) = false },
            { _, _ -> ApiResult.Success(digest, com.aktcl.aron.core.network.ResponseMeta(200, null, null, null, null, null, null, null)) },
            { 0L },
        )
    }
}

/**
 * One on-demand read with the upload token, renewed once when it is missing or the server answers 401 (field finding 2026-12-06: the
 * access token had run out and the Sales Submit Server column stayed empty, because only the upload path renewed it). A second
 * refusal, any other failure or no connection answers null; never retried further.
 */
internal suspend fun <T> withFreshToken(userId: Long, auth: UploadAuth, read: suspend (String) -> ApiResult<T>): T? {
    val token = auth.token(userId) ?: (if (auth.refresh(userId, null)) auth.token(userId) else null) ?: return null
    return when (val first = read(token)) {
        is ApiResult.Success -> first.value
        is ApiResult.Failure ->
            if (first.httpStatus == 401 && auth.refresh(userId, token)) auth.token(userId)?.let { fresh -> (read(fresh) as? ApiResult.Success)?.value } else null
        else -> null
    }
}
