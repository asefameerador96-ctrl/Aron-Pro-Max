package com.aktcl.aron.feature.programmes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The read-only Astha months of a supervisor (the AMO, D-OWNER-FOLLOW-APSIS-01 item 38): ONE request per page for the whole quarter, with no route id. The server picks the routes
 * from the caller's token (`GET /v1/programmes/astha/targets?quarter=`), so the phone never names a place; every row carries its own `route_id` and `month`.
 *
 * The months are kept in the same [AsthaMonthCache] files the SR path uses (`r<route>_<month>.json`), one file per route and month, so [AsthaFetched.merge] and the screens read them
 * unchanged. [routeIds] are the routes of the phone's own downloaded bundle: a route the server sent nothing for is written as an empty month (so an older answer cannot outlive a newer one),
 * and a route the server sent that the bundle does not list is kept too. Nothing is written unless every page came, so the cache never holds half a quarter.
 */
class AsthaZoneFetcher(private val cache: AsthaMonthCache, private val fetchPage: suspend (quarter: String, cursor: String?) -> PageOutcome) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Null when the whole quarter was read and kept; else why not ([QuarterFetch.OFFLINE] is "connect once", [QuarterFetch.FAILED] a refusal or an unreadable body). */
    suspend fun fetch(quarter: String, routeIds: Collection<Long>, months: List<String>, side: ReadSide = ReadSide(true, 0)): QuarterFetch? {
        val items = ArrayList<JsonObject>()
        var asOf: String? = null
        var cursor: String? = null
        val seen = HashSet<String>()
        var pages = 0
        while (true) {
            if (pages++ >= MAX_PAGES) return QuarterFetch.FAILED // more pages than any real quarter has
            val body = when (val p = fetchPage(quarter, cursor)) {
                is PageOutcome.Page -> p.body
                PageOutcome.Offline -> return QuarterFetch.OFFLINE
                PageOutcome.Failed -> return QuarterFetch.FAILED
            }
            val o = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return QuarterFetch.FAILED
            val page = o["items"] as? JsonArray ?: return QuarterFetch.FAILED
            page.forEach { e -> val ro = e as? JsonObject; if (ro != null && AsthaModel.row(ro) != null) items += ro } // a row that does not parse is skipped, as the bundle reader does
            asOf = asOf ?: (o["as_of"] as? JsonPrimitive)?.contentOrNull
            val next = (o["next_cursor"] as? JsonPrimitive)?.contentOrNull ?: break
            if (!seen.add(next)) return QuarterFetch.FAILED // a cursor that repeats would loop for ever
            cursor = next
        }
        val byKey = items.groupBy { (AsthaModel.row(it)!!.routeId) to AsthaModel.row(it)!!.month }
        val routes = (routeIds + byKey.keys.map { it.first }).distinct()
        val allMonths = (months + byKey.keys.map { it.second }).distinct()
        for (r in routes) for (m in allMonths) {
            cache.put(r, m, asOf, JsonArray(byKey[r to m].orEmpty()), clean = side.clean, awaiting = side.awaiting)
        }
        return null
    }

    companion object { const val MAX_PAGES = 40 }
}
