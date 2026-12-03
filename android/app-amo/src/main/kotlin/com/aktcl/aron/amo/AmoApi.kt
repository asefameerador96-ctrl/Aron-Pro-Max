package com.aktcl.aron.amo

import android.content.Context
import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.AronApiClient
import com.aktcl.aron.core.network.CallAuth
import com.aktcl.aron.core.network.Grant
import com.aktcl.aron.feature.amo.TaskDelegation
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** What an online read gave: fresh from the server, the last answer kept on this phone, or nothing. */
sealed interface AmoFetch {
    data class Fresh(val json: String) : AmoFetch
    data class Cached(val json: String) : AmoFetch
    data object Unavailable : AmoFetch
    /** The server refuses or does not offer it (403, 404, 501): no old copy is served and the screen says so instead of "offline". On a ROUTE targets read only 403 is Gone ([RouteTargetsRead] maps 400, 404 and 501 to "not offered"). */
    data object Gone : AmoFetch
}

/** A route's targets: the read, and [notOffered] when the server answered 400, 404 or 501 (it has no route level, or no node_id was understood); a 403 is [AmoFetch.Gone] for that route alone. */
class RouteTargetsRead(val fetch: AmoFetch, val notOffered: Boolean)

fun AmoFetch.jsonOrNull(): String? = when (this) { is AmoFetch.Fresh -> json; is AmoFetch.Cached -> json; else -> null }

/** Nothing to show: offline with no kept copy, or refused. */
fun AmoFetch.isMissing(): Boolean = this is AmoFetch.Unavailable || this is AmoFetch.Gone

/**
 * The AMO's online reads (docs/24 s3: the zone's lists that are not in the bundle). Every read keeps its last answer per user on this
 * phone so the screen still shows something offline; nothing here is ever in the way of a sale and no token is logged.
 */
class AmoApi(private val client: AronApiClient, context: Context, userId: Long) {
    private val dir = java.io.File(context.cacheDir, "amo_api_$userId")

    /** `GET /v1/outlets/{id}/sales-by-date` (contract 1.11.0, F2): every sale to the outlet on [businessDate], any SR; the last answer per outlet and date is kept. */
    suspend fun salesByDate(outletId: Long, businessDate: String): AmoFetch = get("/v1/outlets/$outletId/sales-by-date", "sales_${outletId}_$businessDate", mapOf("business_date" to businessDate))

    /**
     * `GET /v1/supervisor/call-targets?month=YYYY-MM` (contract 1.11.1, AMO only): the four Home cards. No file copy is kept here: the kept
     * copy per month lives in Room (`RoomCallTargetsStore`) behind `CachedCallTargets`, so this answers Fresh, Gone (403/404/501) or Unavailable.
     */
    suspend fun callTargets(month: String): AmoFetch = get("/v1/supervisor/call-targets", null, mapOf("month" to month))

    /**
     * `GET /v1/programmes/astha/targets?quarter=` (D-OWNER-FOLLOW-APSIS-01, item 38): one page of the quarter's Astha target rows of the AMO's whole reach. NO route or zone id is sent:
     * the server derives the routes from the token. Not kept as a file here (the months live in the Astha month cache); a refusal is Failed, a missing connection is Offline.
     */
    suspend fun asthaTargetsPage(quarter: String, cursor: String?): com.aktcl.aron.feature.programmes.PageOutcome {
        val query = linkedMapOf("quarter" to quarter, "limit" to "500").also { if (cursor != null) it["cursor"] = cursor }
        val (fetch, status) = getRaw("/v1/programmes/astha/targets", null, query)
        return when {
            fetch is AmoFetch.Fresh -> com.aktcl.aron.feature.programmes.PageOutcome.Page(fetch.json)
            fetch is AmoFetch.Gone || status != null -> com.aktcl.aron.feature.programmes.PageOutcome.Failed
            else -> com.aktcl.aron.feature.programmes.PageOutcome.Offline
        }
    }

    suspend fun outletRequest(uuid: String): AmoFetch = get("/v1/outlet-requests/$uuid", "req_$uuid")

    /** `GET /v1/team/locations` (F-API-023): the last synced fix of each SR of the zone. */
    suspend fun teamLocations(businessDate: String): AmoFetch = get("/v1/team/locations", "team_loc_$businessDate", mapOf("business_date" to businessDate))

    /**
     * `GET /v1/dashboards/login-submit` (Bikroy Joma status): the day's full KPI block (sales, calls, location checks, login and submit)
     * and the route lists behind the counts, in one answer (F-API-016). [zoneId] null is the caller's whole reach.
     */
    suspend fun liveDashboard(date: String, zoneId: Long?): AmoFetch = get("/v1/dashboards/login-submit", "live_${zoneId ?: 0}_$date", mapOf("business_date" to date) + zoneQuery(zoneId))

    private fun zoneQuery(zoneId: Long?) = if (zoneId == null) emptyMap() else mapOf("level" to "zone", "node_id" to zoneId.toString())

    /** `GET /v1/team/stock` (F-API-024): issued, sold, returned and current stock per SR and SKU for [businessDate]. */
    suspend fun teamStock(businessDate: String): AmoFetch = get("/v1/team/stock", "team_stock_$businessDate", mapOf("business_date" to businessDate))

    /** `GET /v1/tasks` created from [fromDate] on (F-API-026), all pages up to a few; the caller keeps the ones it assigned. */
    /** `GET /v1/dashboards/targets` for [month] (`yyyy-MM`) at category level (F-API-021a); empty while targets are deferred (docs/27). */
    suspend fun targets(month: String): AmoFetch = get("/v1/dashboards/targets", "targets_$month", mapOf("month" to month, "product_level" to "category"))

    /** `GET /v1/team/members` (D-AMO-MAN-09): one row per SR and route of the zone, vacant routes included; the AMO's own zone carries the phones in clear. */
    suspend fun teamMembers(businessDate: String): AmoFetch = get("/v1/team/members", "team_members_$businessDate", mapOf("business_date" to businessDate))

    /** `GET /v1/team/journey` (screenshot 74): the SR's calls on [routeId] for the business date, computed by the server. */
    suspend fun teamJourney(userId: Long, routeId: Long, businessDate: String): AmoFetch =
        get("/v1/team/journey", "journey_${userId}_${routeId}_$businessDate", mapOf("user_id" to userId.toString(), "route_id" to routeId.toString(), "business_date" to businessDate))

    /**
     * `GET /v1/dashboards/targets` of one node at brand level (Team Performance, screenshots 34 to 36): [routeId] null is the caller's own
     * top node (the zone); a route is asked by `level=route&node_id=` (an id the server itself listed; see [routeTargets] for its 403 and 400).
     */
    suspend fun brandTargets(month: String, routeId: Long?): AmoFetch =
        get("/v1/dashboards/targets", "targets_brand_${routeId ?: 0}_$month", linkedMapOf("month" to month, "product_level" to "brand") + (routeId?.let { mapOf("level" to "route", "node_id" to it.toString()) } ?: emptyMap()))

    /** Drops the kept copies of these routes' targets (the zone itself was refused: nothing of that reach may still be shown from an old copy). */
    fun forgetRouteTargets(month: String, routeIds: List<Long>) = routeIds.forEach { forget("targets_brand_${it}_$month") }

    /**
     * One route of `GET /v1/dashboards/targets` (contract 1.11.2) with the two ways the server says no told apart: 403 (outside the reach, `ERR_OUT_OF_SCOPE`)
     * is [AmoFetch.Gone] for THAT route only; 400 (no node_id), 404 and 501 (the level is not offered) are [RouteTargetsRead.notOffered], a server that has no route level and not
     * an access problem. Neither serves an old copy.
     */
    suspend fun routeTargets(month: String, routeId: Long): RouteTargetsRead {
        val key = "targets_brand_${routeId}_$month"
        val (f, status) = getRaw("/v1/dashboards/targets", key, linkedMapOf("month" to month, "product_level" to "brand", "level" to "route", "node_id" to routeId.toString()))
        // 400 (no node_id), 404 and 501 (no such route level / not implemented) all say the server has no route detail; only 403 says "not yours"
        // (getRaw already forgot the copy of a 404 or 501, which it reads as Gone; a 400 it would have served from the copy, so that one is forgotten here)
        if (status == 400) forget(key)
        if (status == 400 || status == 404 || status == 501) return RouteTargetsRead(AmoFetch.Unavailable, true)
        return RouteTargetsRead(f, false)
    }

    /** The Live Dashboard of one route (`level=route`), or null from the server when it does not offer that level. */
    suspend fun liveDashboardRoute(date: String, routeId: Long): AmoFetch = get("/v1/dashboards/login-submit", "live_r${routeId}_$date", mapOf("business_date" to date, "level" to "route", "node_id" to routeId.toString()))

    /** A report page by page (a few pages of 500 rows), joined; the kept copy is the joined answer when it is complete and small enough. */
    suspend fun report(key: String, from: String, to: String): AmoFetch {
        val cacheKey = "rep_${key}_${from}_$to"
        val first = post("/v1/reports/$key/query", com.aktcl.aron.feature.amo.Reports.body(from, to, 1))
        if (first.refused) { forget(cacheKey); return AmoFetch.Gone }
        if (first.json == null) return cached(cacheKey)
        val pages = mutableListOf(first.json)
        val total = com.aktcl.aron.feature.amo.Reports.parse(first.json)?.totalRows ?: 0
        var page = 2
        var complete = true
        while ((pages.size * 500) < total) {
            if (pages.size >= MAX_PAGES) { complete = false; break }
            val next = post("/v1/reports/$key/query", com.aktcl.aron.feature.amo.Reports.body(from, to, page++)).json
            if (next == null) { complete = false; break }
            pages += next
        }
        val all = com.aktcl.aron.feature.amo.Reports.combine(pages, com.aktcl.aron.feature.amo.Reports.keptColumns(key))
        // A short list (pages missing because of a failure or the page cap) never replaces a complete kept copy.
        if (complete) remember(cacheKey, all)
        return AmoFetch.Fresh(all)
    }

    private class PostResult(val json: String?, val refused: Boolean)

    private suspend fun post(path: String, body: String): PostResult {
        val r = client.call(
            path = path, auth = CallAuth.Grant(Grant.FULL),
            build = { post(body.toRequestBody("application/json".toMediaType())) }, decode = { b, _ -> b },
        )
        return when {
            r is ApiResult.Success -> PostResult(r.value, false)
            r is ApiResult.Failure && (r.httpStatus == 403 || r.httpStatus == 404 || r.httpStatus == 501) -> PostResult(null, true) // out of reach: no old copy either
            else -> PostResult(null, false)
        }
    }

    suspend fun tasks(fromDate: String): AmoFetch {
        val first = get("/v1/tasks", null, mapOf("from" to fromDate, "limit" to "200"))
        if (first !is AmoFetch.Fresh) return cached("tasks")
        // The reach holds every task of the zone: follow the cursor (a few pages) so the AMO's own are not cut off at 200.
        val pages = mutableListOf(first.json)
        var cursor = TaskDelegation.nextCursor(first.json)
        while (cursor != null && pages.size < MAX_PAGES) {
            val next = get("/v1/tasks", null, mapOf("from" to fromDate, "limit" to "200", "cursor" to cursor)) as? AmoFetch.Fresh ?: break
            pages += next.json; cursor = TaskDelegation.nextCursor(next.json)
        }
        val all = TaskDelegation.combine(pages)
        remember("tasks", all)
        return AmoFetch.Fresh(all)
    }

    private suspend fun get(path: String, key: String?, query: Map<String, String> = emptyMap()): AmoFetch = getRaw(path, key, query).first

    /** The read and the HTTP status of a failure (null on success or when the network never answered). */
    private suspend fun getRaw(path: String, key: String?, query: Map<String, String> = emptyMap()): Pair<AmoFetch, Int?> {
        val r = client.call(
            path = path, auth = CallAuth.Grant(Grant.FULL),
            build = { url(query.entries.fold(client.origin.path(path).newBuilder()) { b, (k, v) -> b.addQueryParameter(k, v) }.build()); get() },
            decode = { body, _ -> body },
        )
        return when (r) {
            is ApiResult.Success -> { if (key != null) remember(key, r.value); AmoFetch.Fresh(r.value) to null }
            // Out of reach or gone: never serve an old copy of something the server now refuses.
            is ApiResult.Failure -> (if (r.httpStatus == 403 || r.httpStatus == 404 || r.httpStatus == 501) { key?.let(::forget); AmoFetch.Gone } else key?.let(::cached) ?: AmoFetch.Unavailable) to r.httpStatus
            else -> (key?.let(::cached) ?: AmoFetch.Unavailable) to null
        }
    }

    private fun file(key: String) = java.io.File(dir, key.replace(Regex("[^A-Za-z0-9_-]"), "_"))

    private fun cached(key: String): AmoFetch {
        val f = file(key)
        if (!f.isFile) return AmoFetch.Unavailable
        if (System.currentTimeMillis() - f.lastModified() > ttl(key)) { f.delete(); return AmoFetch.Unavailable } // an old copy is not shown
        return runCatching { AmoFetch.Cached(f.readText()) }.getOrDefault(AmoFetch.Unavailable)
    }

    private fun forget(key: String) { file(key).delete() }

    /** Logout or a switched user: nothing of this user's reads stays behind. */
    fun clear() { dir.deleteRecursively() }

    // Kept copies are files in the cache folder (not preferences, which load whole): bounded by age per family, by count and by size.
    private fun remember(key: String, json: String) {
        if (json.length > MAX_COPY_CHARS) { forget(key); return }
        runCatching {
            dir.mkdirs()
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { if (now - it.lastModified() > MAX_AGE_MS) it.delete() }
            dir.listFiles()?.sortedBy { it.lastModified() }?.let { all -> all.take((all.size - MAX_FILES + 1).coerceAtLeast(0)).forEach { it.delete() } }
            file(key).writeText(json)
        }
    }

    /** Dated lists (team, dashboard, stock) are useful for a few days; a request's details for a month. */
    private fun ttl(key: String) = if (key.startsWith("req_")) MAX_AGE_MS else DATED_AGE_MS

    private companion object {
        const val MAX_PAGES = 5; const val MAX_FILES = 150; const val MAX_COPY_CHARS = 600_000
        const val MAX_AGE_MS = 30L * 24 * 3600 * 1000; const val DATED_AGE_MS = 3L * 24 * 3600 * 1000
    }
}
