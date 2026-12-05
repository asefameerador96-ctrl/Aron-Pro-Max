package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** The brand ids of a BRAND user (docs/34 s1, claim `brands`); null for every other level. Wired by the authz lane's token claims. */
fun interface BrandScopeResolver { fun brandIds(userId: Long, role: Role): Set<Long>? }

class NationalDeps(
    val service: NationalDashboardService, val reach: ReachResolver, val guard: AuthGuardDeps,
    val brands: BrandScopeResolver = BrandScopeResolver { _, _ -> null }, val clock: AronClock = AronClock.SYSTEM,
    /** D-SCALE-04: the short answer cache of the national cards; off unless the wiring turns it on. */
    val cards: NationalCardCache = NationalCardCache(0),
) {
    /** Lane national-tracking: the Daily Tracking grid and the Leaderboard (same reach, same short cache, same admission class as the cards). */
    val boards: TrackingBoards = TrackingBoards(service)
}

/**
 * D-SCALE-04 (scale audit finding 5): a short server-side cache of the national cards. Every open dashboard tab refetches each card on a timer, and every
 * user of one scope asks the same question, so without it each refetch is a database read. One entry per card, caller scope (the server-side reach: national
 * or not, zones, routes, top nodes, role, business date; the brands of a BRAND caller; the PII claim) and request body, kept [ttlMs]; the user id is not in the
 * key, so users of the same scope share an entry, and the cache never crosses scopes. A figure can therefore be up to [ttlMs] older than the database.
 * [ttlMs] 0 turns it off (every read computes). Time is the process's monotonic clock, not the business clock, so a test with a fixed clock still expires.
 */
class NationalCardCache(private val ttlMs: Long, private val nanos: () -> Long = System::nanoTime) {
    private data class Key(
        val card: String, val national: Boolean, val zoneIds: Set<Long>, val routeIds: Set<Long>, val ownRecordsOnly: Boolean, val role: Role,
        val topNodes: String, val businessDate: java.time.LocalDate, val brandIds: Set<Long>?, val pii: Boolean, val request: Any,
    )
    private val entries = java.util.concurrent.ConcurrentHashMap<Key, Pair<Long, Any>>()

    /** Computations that reached the database (for tests and the metrics of a later lane). */
    val computed = java.util.concurrent.atomic.AtomicLong()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(card: String, caller: NationalCaller, request: Any, compute: () -> T): T {
        if (ttlMs <= 0) { computed.incrementAndGet(); return compute() }
        val r = caller.reach
        val key = Key(card, r.national, r.zoneIds, r.routeIds, r.ownRecordsOnly, r.role, topNodesKey(r), r.businessDate, caller.brandIds, caller.pii, request)
        val now = nanos()
        entries[key]?.let { (at, v) -> if (now - at < ttlMs * 1_000_000) return v as T }
        val v = compute()   // a refused or failed read is never cached: it throws past the put
        computed.incrementAndGet()
        if (entries.size > MAX_ENTRIES) { entries.entries.removeIf { now - it.value.first >= ttlMs * 1_000_000 }; if (entries.size > MAX_ENTRIES) entries.clear() }
        entries[key] = now to v
        return v
    }

    private companion object { const val MAX_ENTRIES = 2_000 }
}

/** One cached card: the caller and the body are read first (auth, role and validation errors are never cached), then the answer is looked up or computed. */
private suspend fun <T : Any> NationalDeps.card(call: ApplicationCall, name: String, compute: (NationalCaller, NationalDashboardFilter) -> T): T {
    val caller = caller(call)
    val filter = call.receiveStrict(NationalDashboardFilter.serializer())
    return cards.get(name, caller, filter) { compute(caller, filter) }
}

private fun NationalDeps.caller(call: ApplicationCall): NationalCaller {
    val p = call.principal
    if (p.role !in DASHBOARD_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the dashboard is not available to this role")
    val today = service.run { dateOf(null as String?) }
    val brandIds = brands.brandIds(p.userId, p.role)
    // A BRAND user without brands must see nothing, never everything (fail closed).
    if (p.role.wire == "BRAND" && brandIds == null) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "no brand scope")
    return NationalCaller(reach.reach(p.userId, p.role, p.scopeVersion, today), brandIds, p.pii)
}

private fun pathId(call: ApplicationCall, name: String): Long =
    call.parameters[name]?.toLongOrNull()?.takeIf { it > 0 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad $name", errors = listOf(FieldError("path.$name", "invalid_value")))

/**
 * The national dashboard (contract 1.4.0): twelve cards, FF Geo, route map, sale position, filter options, freshness; contract
 * 1.10.0 adds Brand CPR, segment share and the Login / Submit users. Every card answers the TSO role (the TSO app reads these
 * operations, D-TSO-MAN-09), a route-only TSO by its routes.
 */
fun Route.nationalDashboardRoutes(d: NationalDeps) {
    authenticated(d.guard) {
        post("/dashboards/national/sales") { call.respond(d.card(call, "sales") { c, f -> d.service.sales(c, f) }) }
        post("/dashboards/national/cpr") { call.respond(d.card(call, "cpr") { c, f -> d.service.cpr(c, f) }) }
        post("/dashboards/national/channel-calls") { call.respond(d.card(call, "channel-calls") { c, f -> d.service.channelCalls(c, f) }) }
        post("/dashboards/national/final-submit") { call.respond(d.card(call, "final-submit") { c, f -> d.service.finalSubmit(c, f) }) }
        post("/dashboards/national/login-submit") { call.respond(d.card(call, "login-submit") { c, f -> d.service.loginSubmit(c, f) }) }
        post("/dashboards/national/channel-std") { call.respond(d.card(call, "channel-std") { c, f -> d.service.channelStd(c, f) }) }
        post("/dashboards/national/breakdown") {
            val caller = d.caller(call)
            val req = call.receiveStrict(NationalBreakdownRequest.serializer())
            call.respond(d.cards.get("breakdown", caller, req) { d.service.breakdown(caller, req) })
        }
        post("/dashboards/national/geo-fencing") { call.respond(d.card(call, "geo-fencing") { c, f -> d.service.geoFencing(c, f) }) }
        post("/dashboards/national/ff-geo/pins") { call.respond(d.service.ffGeoPins(d.caller(call), call.receiveStrict(FfGeoPinsRequest.serializer()))) }
        get("/dashboards/national/ff-geo/routes/{route_id}") {
            call.respond(d.service.ffGeoRoutePopup(d.caller(call), pathId(call, "route_id"), call.request.queryParameters["date"]))
        }
        get("/dashboards/route-map/{route_id}") { call.respond(d.service.routeMap(d.caller(call), pathId(call, "route_id"), call.request.queryParameters["date"])) }
        get("/dashboards/sale-position/{outlet_id}") { call.respond(d.service.salePosition(d.caller(call), pathId(call, "outlet_id"), call.request.queryParameters["date"])) }
        // Contract 1.10.0, the TSO dashboard's cards (s5 B2): Brand CPR, segment shares, the Login / Submit users behind the status card.
        post("/dashboards/national/brand-cpr") { call.respond(d.card(call, "brand-cpr") { c, f -> d.service.brandCpr(c, f) }) }
        post("/dashboards/national/segment-share") { call.respond(d.card(call, "segment-share") { c, f -> d.service.segmentShare(c, f) }) }
        post("/dashboards/national/login-submit/users") {
            val caller = d.caller(call)
            val tab = call.request.queryParameters["tab"]
            call.respond(d.service.loginSubmitUsers(caller, tab, call.receiveStrict(NationalDashboardFilter.serializer())))
        }
        // Lane national-tracking (contract 1.69.0): reads sent as POST (the filter is the body), cached like the cards; the Excel file is never cached.
        post("/dashboards/tracking/route-brand-grid") {
            val caller = d.caller(call)
            val req = call.receiveStrict(TrackingGridRequest.serializer())
            call.respond(d.cards.get("tracking-grid", caller, req) { d.boards.grid(caller, req) })
        }
        post("/dashboards/tracking/route-brand-grid/xlsx") {
            val caller = d.caller(call)
            val req = call.receiveStrict(TrackingGridRequest.serializer())
            val grid = d.boards.grid(caller, req)
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"Daily-Tracking-Dashboard-(${grid.from}-to-${grid.to}).xlsx\"")
            call.respondBytes(d.boards.gridXlsx(grid), ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        }
        post("/leaderboard/performance") {
            val caller = d.caller(call)
            val req = call.receiveStrict(LeaderboardRequest.serializer())
            call.respond(d.cards.get("leaderboard", caller, req) { d.boards.performance(caller, req) })
        }
        post("/leaderboard/by-product") {
            val caller = d.caller(call)
            val req = call.receiveStrict(LbByProductRequest.serializer())
            call.respond(d.cards.get("leaderboard-by-product", caller, req) { d.boards.byProduct(caller, req) })
        }
        get("/dashboards/national/filter-options") { call.respond(d.service.filterOptions(d.caller(call))) }
        get("/dashboards/national/freshness") { d.caller(call); call.respond(d.service.freshness()) }
    }
}
