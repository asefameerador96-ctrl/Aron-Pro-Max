package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.IngestRecord
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.RecordHandler
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.RecordRefusal
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.RecordOutcomeCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jdbi.v3.core.Handle
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID

/** Contract OutletRequest.events[]. */
@Serializable
data class OutletRequestEventDto(val event: String, val actor_user_id: Long, val at: String, val note: String? = null)

/** Contract OutletRequest. */
@Serializable
data class OutletRequestDto(
    val request_uuid: String, val request_type: String, val status: String, val outlet_id: Long?, val proposed: JsonObject,
    val route_id: Long?, val cluster_id: Long?, val requested_by_user_id: Long, val requested_at: String, val request_fix: JsonObject?,
    val moved_m: Double?, val requires_tso: Boolean, val flags: List<String>, val photos: List<String>, val possible_duplicate_of: String? = null,
    val verified_by_user_id: Long?, val verified_at: String?, val verified_via: String?, val approved_by_user_id: Long?, val approved_at: String?,
    val rejection_reason: String?, val resulting_outlet_id: Long?, val events: List<OutletRequestEventDto>,
    /** Contract 1.16.0: the cluster an approved `cluster_create` request made; null for every other request. */
    val resulting_cluster_id: Long? = null,
)

/** Contract OutletRequestSummary. */
@Serializable
data class OutletRequestSummaryDto(
    val request_uuid: String, val request_type: String, val status: String, val outlet_id: Long?, val outlet_name: String?, val route_id: Long?,
    val cluster_id: Long?, val requested_by_user_id: Long, val requested_at: String, val rejection_reason: String?,
    /** Contract 1.40.0: the server flags of the request (`provisional_base`, `possible_duplicate`, `cluster_dropped`), so the portal queue can mark them. */
    val flags: List<String> = emptyList(),
)

/** Contract OutletRequestPage. */
@Serializable
data class OutletRequestPageDto(val items: List<OutletRequestSummaryDto>, val next_cursor: String?)

/** Contract OutletRequestCreateRequest. */
@Serializable
data class OutletRequestCreateDto(val request_uuid: String, val request_type: String, val outlet_id: Long, val proposed: JsonObject, val note: String? = null)

/** Contract OutletRequestVerifyRequest. */
@Serializable
data class OutletRequestVerifyDto(val sub_channel_id: Long, val geo_class: String? = null, val note: String? = null)

/** Contract OutletRequestApproveRequest. */
@Serializable
data class OutletRequestApproveDto(val outlet_code: String? = null, val route_id: Long? = null, val change_reason: String, val cluster_id: Long? = null)

/** Contract ReasonRequest. */
@Serializable
data class OutletRequestReasonDto(val reason: String)

/**
 * F-API-055 (contract listOutletRequests, getOutletRequest, createOutletRequest, verifyOutletRequest, approveOutletRequest,
 * rejectOutletRequest; docs/24 s12.2, BC-84). One table for app and web requests (`app.outlet_change_request`, keyed by
 * the request uuid) and one trail (`app.outlet_request_event`). Life cycle: pending -> verified (AMO, in the app or here)
 * -> approved or rejected. Vendor rule (D-WEBPORTAL-10, supersedes D-111; reconcile rows 53, 68, 93): the TSO of the territory (from the token's reach) verifies
 * and decides new, close and info-change requests (the DMO and the admins keep the decision); a base location update needs the AMO to verify and the TSO to approve,
 * at any distance; Verify is only on a pending request, Reject and Approve only on a verified one; the requester is never the verifier or the decider, and
 * outside the TSO's own two roles the verifier and the decider differ too (409 `ERR_SEPARATION_OF_DUTIES`). The contract's decision bodies carry no event uuid, so a decision is idempotent by
 * state: the same person repeating the decision the request already has gets it back unchanged; any other decision on a
 * decided request is 409 `ERR_CONFLICT`. An approval applies the change to the outlet master through the admin outlet
 * entity (validation, audit, placement and location history) in the same transaction.
 */
fun Route.outletRequestRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/outlet-requests") {
            val q = OutletRequestQuery.parse(call.request.queryParameters)
            call.respond(withContext(Dispatchers.IO) { OutletRequests(d).page(call, call.principal, q) })
        }
        get("/outlet-requests/{request_uuid}") {
            val u = requestUuid(call)
            call.respond(withContext(Dispatchers.IO) { OutletRequests(d).get(call, call.principal, u) })
        }
        post("/outlet-requests") {
            val req = call.receiveStrict(OutletRequestCreateDto.serializer())
            val (status, dto) = withContext(Dispatchers.IO) { OutletRequests(d).create(call, call.principal, req) }
            call.respond(status, dto)
        }
        post("/outlet-requests/{request_uuid}/verify") {
            val u = requestUuid(call)
            val req = call.receiveStrict(OutletRequestVerifyDto.serializer())
            call.respond(withContext(Dispatchers.IO) { OutletRequests(d).verify(call, call.principal, u, req) })
        }
        post("/outlet-requests/{request_uuid}/approve") {
            val u = requestUuid(call)
            val req = call.receiveStrict(OutletRequestApproveDto.serializer())
            call.respond(withContext(Dispatchers.IO) { OutletRequests(d).approve(call, call.principal, u, req) })
        }
        post("/outlet-requests/{request_uuid}/reject") {
            val u = requestUuid(call)
            val req = call.receiveStrict(OutletRequestReasonDto.serializer())
            call.respond(withContext(Dispatchers.IO) { OutletRequests(d).reject(call, call.principal, u, req) })
        }
    }
}

private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

private fun requestUuid(call: ApplicationCall): UUID =
    call.parameters["request_uuid"]?.takeIf { UUID_V4.matches(it) }?.let(UUID::fromString)
        ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "request_uuid", errors = listOf(FieldError("path.request_uuid", "invalid_value")))

private fun bad(pointer: String, code: String = "invalid_value"): Nothing =
    throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, code)))

internal data class OutletRequestQuery(
    val status: String?, val type: String?, val zoneId: Long?, val territoryId: Long?, val from: LocalDate?, val to: LocalDate?,
    val limit: Int, val after: Pair<OffsetDateTime, Long>?,
    /** Contract 1.40.0: only requests carrying this server flag. */
    val flag: String? = null,
) {
    companion object {
        val STATUSES = setOf("pending", "verified", "approved", "rejected", "lapsed", "discarded")
        val TYPES = setOf("new", "close", "info", "cluster", "location", "route_add", "cluster_create")
        val SERVER_FLAGS = setOf("possible_duplicate", "cluster_dropped", "provisional_base")
        private val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
        private val CURSOR = Regex("^[A-Za-z0-9_-]{1,512}$")

        private fun id(q: Parameters, n: String): Long? = q[n]?.let { it.toLongOrNull()?.takeIf { v -> v > 0 } ?: bad("query.$n") }
        private fun date(q: Parameters, n: String): LocalDate? =
            q[n]?.let { s -> s.takeIf { DATE.matches(it) }?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: bad("query.$n") }

        fun parse(q: Parameters): OutletRequestQuery {
            val status = q["status"]?.also { if (it !in STATUSES) bad("query.status") }
            val type = q["request_type"]?.also { if (it !in TYPES) bad("query.request_type") }
            val from = date(q, "from"); val to = date(q, "to")
            if (from != null && to != null && from.isAfter(to)) bad("query.from", "out_of_range")
            val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..500 } ?: bad("query.limit", "out_of_range") } ?: 100
            val after = q["cursor"]?.let { c ->
                runCatching {
                    require(CURSOR.matches(c)); val p = String(Base64.getUrlDecoder().decode(c)).split('|'); require(p.size == 3 && p[0] == "o1")
                    OffsetDateTime.parse(p[1]) to p[2].toLong()
                }.getOrNull() ?: bad("query.cursor")
            }
            val flag = q["flag"]?.also { if (it !in SERVER_FLAGS) bad("query.flag") }
            return OutletRequestQuery(status, type, id(q, "zone_id"), id(q, "territory_id"), from, to, limit, after, flag)
        }

        fun cursor(at: OffsetDateTime, id: Long): String = Base64.getUrlEncoder().withoutPadding().encodeToString("o1|$at|$id".toByteArray())
    }
}

internal class OutletRequests(private val d: AdminMasterDeps) {
    private val today: LocalDate get() = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
    private fun reachOf(p: AronPrincipal): Reach = d.reach.reach(p.userId, p.role, p.scopeVersion, today)

    /** The request's zone: its outlet's, else its route's, else the cluster it proposes, else its requester's home zone. */
    private val zoneExpr = "coalesce(o.zone_id, rt.zone_id, pc.zone_id, ru.home_zone_id)"
    private val from = """
        FROM app.outlet_change_request q LEFT JOIN app.outlet o ON o.id = q.outlet_id LEFT JOIN app.route rt ON rt.id = q.route_id
        LEFT JOIN app.cluster pc ON pc.id = CASE WHEN q.proposed ->> 'cluster_id' ~ '^[0-9]{1,18}$' THEN (q.proposed ->> 'cluster_id')::bigint END
        LEFT JOIN app.app_user ru ON ru.id = q.user_id
    """.trimIndent()

    /** Field reps see their own requests; everyone else the requests whose zone or route is in their reach. */
    private fun reachClause(reach: Reach): String = when {
        reach.ownRecordsOnly -> "q.user_id = :me"
        reach.national -> "true"
        else -> "($zoneExpr = ANY(:zones) OR q.route_id = ANY(:routes))"
    }

    private fun bindReach(st: org.jdbi.v3.core.statement.SqlStatement<*>, reach: Reach) {
        if (reach.ownRecordsOnly) st.bind("me", reach.userId)
        else if (!reach.national) st.bindArray("zones", Long::class.javaObjectType, reach.zoneIds.toList()).bindArray("routes", Long::class.javaObjectType, reach.routeIds.toList())
    }

    fun page(call: ApplicationCall, p: AronPrincipal, q: OutletRequestQuery): OutletRequestPageDto {
        val reach = reachOf(p)
        if (q.zoneId != null && !reach.coversZone(q.zoneId) && !reach.ownRecordsOnly) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "zone_id is outside your reach")
        val sql = StringBuilder(
            "SELECT q.id, q.client_uuid::text AS u, q.request_type, q.status, q.outlet_id, o.name AS outlet_name, q.route_id, " +
                "q.proposed ->> 'cluster_id' AS pcluster, o.cluster_id AS ocluster, q.user_id, q.captured_at, q.decision_reason, q.status AS st, " +
                // the server's own flag events only (via job, no actor), as the full read does
                "(SELECT coalesce(array_agg(DISTINCT substr(e.event, 6) ORDER BY substr(e.event, 6)), ARRAY[]::text[]) FROM app.outlet_request_event e " +
                "WHERE e.request_uuid = q.client_uuid AND e.voided_at IS NULL AND e.event ~ '^flag_' AND e.via = 'job' AND e.actor_user_id IS NULL) AS srv_flags " +
                "$from WHERE q.voided_at IS NULL AND ${reachClause(reach)}",
        )
        if (q.status != null) sql.append(" AND q.status = :status")
        if (q.type != null) sql.append(" AND q.request_type = :type")
        if (q.flag != null) sql.append(" AND EXISTS (SELECT 1 FROM app.outlet_request_event fe WHERE fe.request_uuid = q.client_uuid AND fe.voided_at IS NULL AND fe.event = :flagev AND fe.via = 'job' AND fe.actor_user_id IS NULL)")
        if (q.zoneId != null) sql.append(" AND $zoneExpr = :zone")
        if (q.territoryId != null) sql.append(" AND $zoneExpr IN (SELECT id FROM app.zone WHERE territory_id = :terr)")
        if (q.from != null) sql.append(" AND q.business_date >= :from")
        if (q.to != null) sql.append(" AND q.business_date <= :to")
        if (q.after != null) sql.append(" AND (q.captured_at, q.id) < (:at, :aid)")
        sql.append(" ORDER BY q.captured_at DESC, q.id DESC LIMIT :lim")
        val rows = d.db.readJdbi.withHandle<List<Pair<OffsetDateTime, Pair<Long, OutletRequestSummaryDto>>>, Exception> { h ->
            val st = h.createQuery(sql.toString()).bind("lim", q.limit + 1)
            bindReach(st, reach)
            q.status?.let { st.bind("status", it) }; q.type?.let { st.bind("type", it) }; q.flag?.let { st.bind("flagev", "flag_$it") }; q.zoneId?.let { st.bind("zone", it) }
            q.territoryId?.let { st.bind("terr", it) }; q.from?.let { st.bind("from", it) }; q.to?.let { st.bind("to", it) }
            q.after?.let { st.bind("at", it.first).bind("aid", it.second) }
            st.map { rs, _ ->
                val at = rs.getObject("captured_at", OffsetDateTime::class.java)
                val status = rs.getString("status")
                at to (rs.getLong("id") to OutletRequestSummaryDto(
                    rs.getString("u"), rs.getString("request_type"), status, rs.getObject("outlet_id") as Long?, rs.getString("outlet_name"),
                    rs.getObject("route_id") as Long?, rs.getString("pcluster")?.toLongOrNull() ?: rs.getObject("ocluster") as Long?,
                    rs.getLong("user_id"), at.toInstant().wire(), if (status == "rejected") rs.getString("decision_reason") else null,
                    (rs.getArray("srv_flags")?.array as Array<*>?)?.map { it.toString() }?.filter { it in OutletRequestQuery.SERVER_FLAGS } ?: emptyList(),
                ))
            }.list()
        }
        val items = rows.take(q.limit)
        val next = if (rows.size > q.limit) items.last().let { OutletRequestQuery.cursor(it.first, it.second.first) } else null
        return OutletRequestPageDto(items.map { it.second.second }, next)
    }

    fun get(call: ApplicationCall, p: AronPrincipal, u: UUID): OutletRequestDto =
        d.db.readJdbi.withHandle<OutletRequestDto, Exception> { h -> one(h, u, reachOf(p), lock = false)?.let { dto(h, it, p) } ?: admNotFound("request not found") }
            .also { com.aktcl.aron.backend.platform.PiiReadBudget.chargeRevealed(d.db, d.guard.config, d.clock, p, 1) }

    /** The request row when it is in reach (out of reach and unknown are the same 404). */
    private fun one(h: Handle, u: UUID, reach: Reach, lock: Boolean): Map<String, Any?>? {
        if (lock) h.createQuery("SELECT id FROM app.outlet_change_request WHERE client_uuid = :u FOR UPDATE").bind("u", u).mapTo(Long::class.java).findOne()
        val st = h.createQuery("SELECT q.*, $zoneExpr AS req_zone $from WHERE q.client_uuid = :u AND q.voided_at IS NULL AND ${reachClause(reach)}").bind("u", u)
        bindReach(st, reach)
        return st.mapToMap().findOne().orElse(null)
    }

    private fun ts(v: Any?): String? = when (v) {
        is OffsetDateTime -> v.toInstant().wire()
        is java.sql.Timestamp -> v.toInstant().wire()
        else -> null
    }

    private fun dto(h: Handle, r: Map<String, Any?>, viewer: AronPrincipal): OutletRequestDto {
        val u = r["client_uuid"].toString()
        val raw = Json.parseToJsonElement(r["proposed"].toString()).jsonObject
        // The owner's phone number only with the pii claim (as the admin outlet reads), or to the requester.
        val proposed = if (viewer.pii || (r["user_id"] as Number).toLong() == viewer.userId) raw else JsonObject(raw.filterKeys { it != "contact_number" })
        val events = h.createQuery("SELECT id, event, actor_user_id, at, note, via FROM app.outlet_request_event WHERE request_uuid = :u AND voided_at IS NULL ORDER BY at, id")
            .bind("u", UUID.fromString(u)).mapToMap().list()
        val trail = ArrayList<OutletRequestEventDto>()
        trail += OutletRequestEventDto("requested", (r["user_id"] as Number).toLong(), ts(r["captured_at"])!!, r["note"] as String?)
        // A `verified` event counts only from the recorded verifier, a `discarded` one only on a discarded request and
        // only the first stored (the one that moved it): an AMO's offline record that reached a request already moved on
        // stays stored but is no step of the trail (BC-84).
        val verifier = (r["verified_by"] as Number?)?.toLong()
        val discardId = if (r["status"] == "discarded") events.filter { it["event"] == "discarded" }.minOfOrNull { (it["id"] as Number).toLong() } else null
        events.filter { e ->
            e["actor_user_id"] != null && when (e["event"]) {
                "created" -> false
                "verified" -> (e["actor_user_id"] as Number).toLong() == verifier
                "discarded" -> (e["id"] as Number).toLong() == discardId
                else -> true
            }
        }.take(49).forEach {
            trail += OutletRequestEventDto(it["event"] as String, (it["actor_user_id"] as Number).toLong(), ts(it["at"])!!, it["note"] as String?)
        }
        // The request row keeps only the fix's status, position and mock flag; the full contract GeoFix is rebuilt from
        // the request's own app.geo_fix row (BC-84). A web request carries no fix, so the member is null.
        val fix = requestFix(h, r, viewer.pii || (r["user_id"] as Number).toLong() == viewer.userId)
        val (moved, _) = movement(h, r)
        val tso = r["request_type"] == "location"   // a base location update is always approved by the TSO (vendor rule)
        // Only the server's own flag events (via job, no actor) are flags; a device record can never write one.
        val flagEvents = events.filter { (it["event"] as String).startsWith("flag_") && it["via"] == "job" && it["actor_user_id"] == null }.map { (it["event"] as String).removePrefix("flag_") to it["note"] as String? }
        val status = r["status"] as String
        val verifiedVia = events.lastOrNull { it["event"] == "verified" }?.get("via")?.let { if (it == "device") "app" else "web" }
        val photos = (r["photo_uuids"] as java.sql.Array?)?.let { a -> (a.array as Array<*>).map { it.toString() } } ?: emptyList()
        return OutletRequestDto(
            u, r["request_type"] as String, status, (r["outlet_id"] as Number?)?.toLong(), proposed, (r["route_id"] as Number?)?.toLong(),
            proposed["cluster_id"]?.jsonPrimitive?.longOrNull, (r["user_id"] as Number).toLong(), ts(r["captured_at"])!!, fix, moved, tso,
            (if (r["fix_is_mock"] == true) listOf("mocked_fix") else emptyList()) + flagEvents.map { it.first }, photos, flagEvents.firstOrNull { it.first == "possible_duplicate" }?.second,
            (r["verified_by"] as Number?)?.toLong(), ts(r["verified_at"]), verifiedVia,
            if (status == "approved") (r["decided_by"] as Number?)?.toLong() else null, if (status == "approved") ts(r["decided_at"]) else null,
            if (status == "rejected" || status == "discarded") r["decision_reason"] as String? else null, (r["created_outlet_id"] as Number?)?.toLong() ?: if (status == "approved") (r["outlet_id"] as Number?)?.toLong() else null,
            trail, (r["created_cluster_id"] as Number?)?.toLong(),
        )
    }

    /**
     * The contract GeoFix of a phone request, from the app.geo_fix row its record wrote (slot `fix`, same user, the
     * request's business date or the phone's own date when the server re-dated it), or null when there is none or it is
     * voided. The radio environment (cell ids, hashed Wi-Fi) is given only with [radio] (pii claim or the requester).
     */
    private fun requestFix(h: Handle, r: Map<String, Any?>, radio: Boolean): JsonObject? {
        val dates = listOfNotNull(r["business_date"], r["business_date_device"]).map { it.toString() }.distinct()
        val f = h.createQuery(
            "SELECT * FROM app.geo_fix WHERE source_client_uuid = :u AND source_type = 'outlet_change_request' AND slot = 'fix' " +
                "AND user_id = :usr AND business_date IN (<d>) AND voided_at IS NULL LIMIT 1",
        ).bind("u", UUID.fromString(r["client_uuid"].toString())).bind("usr", (r["user_id"] as Number).toLong())
            .bindList("d", dates.map { LocalDate.parse(it) }).mapToMap().findOne().orElse(null) ?: return null
        fun num(k: String): JsonPrimitive = when (val v = f[k]) {
            null -> JsonNull
            is Double -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v.toLong())
            else -> JsonNull
        }
        // Ingest checks only the fix's own members, so the stored gnss and radio objects are cut to their schemas here
        // (additionalProperties false) and dropped when a required member is missing.
        fun obj(k: String, keys: Set<String>, required: Set<String>): JsonObject? =
            (f[k]?.toString()?.let { Json.parseToJsonElement(it) } as? JsonObject)?.filterKeys { it in keys }?.takeIf { it.keys.containsAll(required) }?.let(::JsonObject)
        fun gnss() = obj("gnss", GNSS_KEYS, setOf("window_ms", "satellites_visible", "satellites_used", "constellations_used")) ?: JsonNull
        fun radio(): kotlinx.serialization.json.JsonElement {
            val o = obj("radio", setOf("cells", "wifi_hashes"), setOf("cells", "wifi_hashes")) ?: return JsonNull
            val cells = (o["cells"] as? kotlinx.serialization.json.JsonArray ?: return JsonNull).mapNotNull { c ->
                (c as? JsonObject)?.filterKeys { it in CELL_KEYS }?.takeIf { it.keys.containsAll(CELL_KEYS - "rsrp_dbm") }?.let(::JsonObject)
            }
            val wifi = (o["wifi_hashes"] as? kotlinx.serialization.json.JsonArray ?: return JsonNull)
                .filter { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.matches(WIFI_HASH) == true }
            return JsonObject(mapOf("cells" to kotlinx.serialization.json.JsonArray(cells), "wifi_hashes" to kotlinx.serialization.json.JsonArray(wifi)))
        }
        val m = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        m["purpose"] = JsonPrimitive(f["purpose"] as String)
        m["fix_status"] = JsonPrimitive(f["fix_status"] as String)
        for (k in listOf("lat", "lng", "accuracy_m", "altitude_m", "vertical_accuracy_m", "speed_mps", "bearing_deg")) m[k] = num(k)
        m["provider"] = JsonPrimitive(f["provider"] as String)
        m["fix_time"] = ts(f["fix_time"])?.let { JsonPrimitive(it) } ?: JsonNull
        for (k in listOf("fix_elapsed_realtime_ms", "fix_age_ms", "time_to_fix_ms")) m[k] = num(k)
        (f["request_priority"] as String?)?.let { m["request_priority"] = JsonPrimitive(it) }
        m["is_mock"] = JsonPrimitive(f["is_mock"] as Boolean)
        m["reused"] = JsonPrimitive(f["reused"] as Boolean)
        (f["refresh_count"] as Number?)?.let { m["refresh_count"] = JsonPrimitive(it.toLong()) }
        m["gnss"] = gnss()
        m["radio"] = if (radio) radio() else JsonNull
        m["device"] = JsonObject(
            linkedMapOf(
                "device_owner" to JsonPrimitive(f["device_owner"] as Boolean),
                "dev_options_enabled" to JsonPrimitive(f["dev_options_enabled"] as Boolean),
                "adb_enabled" to JsonPrimitive(f["adb_enabled"] as Boolean),
                "auto_time_enabled" to JsonPrimitive(f["auto_time_enabled"] as Boolean),
                "mock_app_present" to JsonPrimitive(f["mock_app_present"] as Boolean),
                "integrity_ref" to (f["integrity_ref"]?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            ),
        )
        return JsonObject(m)
    }

    /** For a location request on a confirmed outlet: the move in metres and whether it is above the TSO threshold. */
    private fun movement(h: Handle, r: Map<String, Any?>): Pair<Double?, Boolean> {
        if (r["request_type"] != "location" || r["outlet_id"] == null) return null to false
        val p = Json.parseToJsonElement(r["proposed"].toString()).jsonObject
        val lat = p["lat"]?.jsonPrimitive?.doubleOrNull; val lng = p["lng"]?.jsonPrimitive?.doubleOrNull
        if (lat == null || lng == null) return null to false
        val o = h.row("SELECT lat, lng, location_confirmed FROM app.outlet WHERE id = :o", "o" to r["outlet_id"]) ?: return null to false
        val ol = o["lat"] as Double? ?: return null to false
        val m = Math.round(com.aktcl.aron.rules.Geo.haversineM(ol, o["lng"] as Double, lat, lng) * 10) / 10.0
        val limit = runCatching { d.config?.int("cfg.sec.fraud.location_move_alert_m") }.getOrNull() ?: 300
        return m to (o["location_confirmed"] == true && m > limit)
    }

    /**
     * Update Base guards on a location request (D-95, D-111; docs/19 s4 `cfg.geo.update_base_*`;
     * docs/requests/android-amo-update-base-server-guards.md), enforced when it is approved so the outlet never moves on
     * a request that breaks one; the phone checks the same limits offline, and the stored request is never refused at
     * ingest (sync stays idempotent). A mocked request fix; the proposed point farther than `update_base_max_distance_m`
     * (100) from the request's own fix; a move farther than `update_base_max_move_m` (1000) from the stored point; or
     * `update_base_max_per_outlet_month` (1) location changes already approved for the outlet in this Dhaka month: 409.
     * A key not yet in the registry reads its documented default.
     */
    private fun updateBaseGuards(h: Handle, r: Map<String, Any?>) {
        if (r["request_type"] != "location") return
        fun cfg(key: String, default: Int) = runCatching { d.config?.int(key) }.getOrNull() ?: default
        fun refuse(guard: String, msg: String): Nothing =
            throw ApiProblem(ProblemCode.ERR_CONFLICT, msg, context = mapOf("guard" to JsonPrimitive(guard)))
        if (r["fix_is_mock"] == true) refuse("mocked_fix", "a location change from a mocked fix is not applied")
        val p = Json.parseToJsonElement(r["proposed"].toString()).jsonObject
        val lat = p["lat"]?.jsonPrimitive?.doubleOrNull ?: return
        val lng = p["lng"]?.jsonPrimitive?.doubleOrNull ?: return
        val fixLat = r["fix_lat"] as Double?; val fixLng = r["fix_lng"] as Double?
        if (fixLat != null && fixLng != null) {
            val maxFix = cfg("cfg.geo.update_base_max_distance_m", 100)
            if (com.aktcl.aron.rules.Geo.haversineM(fixLat, fixLng, lat, lng) > maxFix) refuse("update_base_distance", "the new point is more than $maxFix m from where the request was made")
        }
        val outletId = (r["outlet_id"] as Number?)?.toLong() ?: return
        val o = h.row("SELECT lat, lng FROM app.outlet WHERE id = :o", "o" to outletId)
        val ol = o?.get("lat") as Double?; val og = o?.get("lng") as Double?
        if (ol != null && og != null) {
            val maxMove = cfg("cfg.geo.update_base_max_move_m", 1000)
            if (com.aktcl.aron.rules.Geo.haversineM(ol, og, lat, lng) > maxMove) refuse("update_base_move", "a move of more than $maxMove m is not applied")
        }
        val cap = cfg("cfg.geo.update_base_max_per_outlet_month", 1)
        val month = java.time.LocalDate.ofInstant(d.clock.now(), java.time.ZoneId.of("Asia/Dhaka")).withDayOfMonth(1)
        val done = h.createQuery(
            "SELECT count(*) FROM app.outlet_change_request WHERE outlet_id = :o AND request_type = 'location' AND status = 'approved' AND voided_at IS NULL " +
                "AND decided_at >= (CAST(:m AS date)::timestamp AT TIME ZONE 'Asia/Dhaka') AND decided_at < ((CAST(:m AS date) + interval '1 month')::timestamp AT TIME ZONE 'Asia/Dhaka')",
        ).bind("o", outletId).bind("m", month).mapTo(Int::class.java).one()
        if (done >= cap) refuse("update_base_monthly_cap", "the outlet's location was already changed $done time(s) this month (limit $cap)")
    }

    // ---- web create ----------------------------------------------------------------------------------------------------

    fun create(call: ApplicationCall, p: AronPrincipal, req: OutletRequestCreateDto): Pair<HttpStatusCode, OutletRequestDto> {
        if (p.role !in setOf(Role.TSO, Role.DMO)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "web outlet requests are raised by a TSO or DMO")
        if (!UUID_V4.matches(req.request_uuid)) bad("/request_uuid")
        if (req.request_type !in setOf("info", "location", "cluster", "close")) bad("/request_type")
        if ((req.note?.length ?: 0) > 500) bad("/note")
        // The phone is repaired the way the field stores it before it is checked and kept (D-MD-08); the stored proposal is the repaired one.
        val proposed = repairedProposal(req.proposed)
        validateProposal(req.request_type, proposed)
        val u = UUID.fromString(req.request_uuid)
        val reach = reachOf(p)
        return admWrite {
            d.db.jdbi.inTransaction<Pair<HttpStatusCode, OutletRequestDto>, Exception> { h ->
                h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 4))", "outlet_request:$u")
                h.row("SELECT user_id, outlet_id, request_type, proposed = CAST(:p AS jsonb) AS same FROM app.outlet_change_request WHERE client_uuid = :u", "u" to u, "p" to proposed.toString())?.let { prior ->
                    if ((prior["user_id"] as Number).toLong() != p.userId || (prior["outlet_id"] as Number?)?.toLong() != req.outlet_id || prior["request_type"] != req.request_type || prior["same"] != true) {
                        throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid is already used for another request")
                    }
                    // Replay: the caller's own request is read by requester, not by today's reach (an outlet re-zoned since the first
                    // send must not turn a retry into 404); it is the caller's own record, so nothing outside the reach is new to them.
                    return@inTransaction HttpStatusCode.Created to dto(h, one(h, u, reach.copy(ownRecordsOnly = true), lock = false) ?: admNotFound("request not found"), p)
                }
                val outlet = h.row("SELECT zone_id, route_id, status FROM app.outlet WHERE id = :o", "o" to req.outlet_id) ?: admNotFound("outlet not found")
                if (!reach.coversZone((outlet["zone_id"] as Number).toLong())) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "the outlet is outside your reach")
                if (outlet["status"] != "active") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the outlet is not active")
                val now = d.clock.now()
                h.createUpdate(
                    """
                    INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, note, external_ref)
                    VALUES (:u, :u, :bd, :me, :route, :at, :cv, :t, :o, CAST(:p AS jsonb), :note, :ref)
                    """.trimIndent(),
                ).bind("u", u).bind("bd", today).bind("me", p.userId).bindAny("route", outlet["route_id"]).bind("at", odt(now))
                    .bind("cv", runCatching { d.config?.configVersion() }.getOrNull() ?: 0L).bind("t", req.request_type).bind("o", req.outlet_id)
                    .bind("p", proposed.toString()).bindAny("note", req.note).bind("ref", u.toString()).execute()
                h.createUpdate("INSERT INTO app.outlet_request_event (request_uuid, event, actor_user_id, via, business_date, at, note) VALUES (:u, 'created', :me, 'web', :bd, :at, :note)")
                    .bind("u", u).bind("me", p.userId).bind("bd", today).bind("at", odt(now)).bindAny("note", req.note).execute()
                HttpStatusCode.Created to dto(h, one(h, u, reach, lock = false)!!, p)
            }
        }
    }

    private fun repairedProposal(p: JsonObject): JsonObject {
        val c = p["contact_number"] as? JsonPrimitive ?: return p
        if (!c.isString) return p
        val v = ImportRules.phone(c.content).value ?: return p
        return JsonObject(p + ("contact_number" to JsonPrimitive(v)))
    }

    /** The members each web request type requires (docs/24 s12.2); closed objects: unknown members are refused. */
    private fun validateProposal(type: String, p: JsonObject) {
        val allowed = mapOf(
            "info" to setOf("name", "name_bn", "owner_name", "contact_number", "address", "sub_channel_id", "cluster_id"),
            "location" to setOf("lat", "lng"), "cluster" to setOf("cluster_id"), "close" to setOf("close_reason_code"),
        ).getValue(type)
        p.keys.firstOrNull { it !in allowed }?.let { bad("/proposed/$it", "not_allowed") }
        if (p.isEmpty()) bad("/proposed", "required")
        fun str(k: String, min: Int, max: Int, nullable: Boolean = false) = p[k]?.let { v ->
            if (v is JsonNull) { if (!nullable) bad("/proposed/$k") } else {
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("/proposed/$k")
                if (s.length !in min..max) bad("/proposed/$k")
            }
        }
        str("name", 2, 120); str("name_bn", 0, 120, true); str("owner_name", 2, 120); str("address", 0, 300, true)
        p["contact_number"]?.let { if (!Regex("^01[3-9][0-9]{8}$").matches((it as? JsonPrimitive)?.contentOrNull ?: "")) bad("/proposed/contact_number") }
        p["sub_channel_id"]?.let { if (it !is JsonNull && ((it as? JsonPrimitive)?.longOrNull ?: 0) < 1) bad("/proposed/sub_channel_id") }
        when (type) {
            "location" -> {
                val lat = p["lat"]?.jsonPrimitive?.doubleOrNull ?: bad("/proposed/lat", "required"); val lng = p["lng"]?.jsonPrimitive?.doubleOrNull ?: bad("/proposed/lng", "required")
                if (lat !in -90.0..90.0) bad("/proposed/lat"); if (lng !in -180.0..180.0) bad("/proposed/lng")
            }
            "cluster" -> if ((p["cluster_id"]?.jsonPrimitive?.longOrNull ?: 0) < 1) bad("/proposed/cluster_id", "required")
            "close" -> if (!Regex("^[a-z][a-z0-9_]{1,40}$").matches(p["close_reason_code"]?.jsonPrimitive?.contentOrNull ?: "")) bad("/proposed/close_reason_code", "required")
        }
    }

    // ---- decisions -----------------------------------------------------------------------------------------------------

    private fun sod(p: AronPrincipal, r: Map<String, Any?>) {
        if ((r["user_id"] as Number).toLong() == p.userId) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "the requester cannot decide their own request")
        // The vendor's TSO verifies and decides the same request (a location request is split: the AMO verifies, so the TSO is never both there).
        if (p.role != Role.TSO && (r["verified_by"] as Number?)?.toLong() == p.userId) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "the verifier cannot also decide the request")
    }

    private fun event(h: Handle, u: UUID, event: String, p: AronPrincipal, note: String?, subChannel: Long? = null, geoClass: String? = null) {
        h.createUpdate(
            "INSERT INTO app.outlet_request_event (request_uuid, event, actor_user_id, via, business_date, at, note, sub_channel_id, geo_class) VALUES (:u, :e, :me, 'web', :bd, :at, :note, :sc, :gc)",
        ).bind("u", u).bind("e", event).bind("me", p.userId).bind("bd", today).bind("at", odt(d.clock.now())).bindAny("note", note)
            .bindAny("sc", subChannel).bindAny("gc", geoClass).execute()
    }

    fun verify(call: ApplicationCall, p: AronPrincipal, u: UUID, req: OutletRequestVerifyDto): OutletRequestDto {
        if (p.role !in VERIFIERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "requests are verified by the AMO or the TSO")
        if (req.sub_channel_id < 1) bad("/sub_channel_id")
        if (req.geo_class != null && req.geo_class !in setOf("Hill", "Urban", "SemiUrban", "Rural")) bad("/geo_class")
        if ((req.note?.length ?: 0) > 500) bad("/note")
        val reach = reachOf(p)
        return admWrite {
            d.db.jdbi.inTransaction<OutletRequestDto, Exception> { h ->
                val r = one(h, u, reach, lock = true) ?: admNotFound("request not found")
                if (r["status"] == "verified" && (r["verified_by"] as Number?)?.toLong() == p.userId) return@inTransaction dto(h, r, p)
                if (r["status"] != "pending") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the request is ${r["status"]}")
                if (r["request_type"] == "location" && p.role !in LOCATION_VERIFIERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a base location update is verified by the AMO")
                if ((r["user_id"] as Number).toLong() == p.userId) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "the requester cannot verify their own request")
                // A cluster proposal has no sub-channel: the value is required by the schema but ignored and not recorded for it.
                val shop = r["request_type"] != "cluster_create"
                if (shop && h.row("SELECT id FROM app.sub_channel WHERE id = :s AND status = 'active'", "s" to req.sub_channel_id) == null) bad("/sub_channel_id", "unknown_sub_channel")
                h.createUpdate("UPDATE app.outlet_change_request SET status = 'verified', status_changed_at = :at, verified_by = :me, verified_at = :at WHERE client_uuid = :u")
                    .bind("at", odt(d.clock.now())).bind("me", p.userId).bind("u", u).execute()
                event(h, u, "verified", p, req.note, if (shop) req.sub_channel_id else null, if (shop) req.geo_class else null)
                dto(h, one(h, u, reach, lock = false)!!, p)
            }
        }
    }

    fun reject(call: ApplicationCall, p: AronPrincipal, u: UUID, req: OutletRequestReasonDto): OutletRequestDto {
        if (p.role !in DECIDERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "this role cannot reject requests")
        if (req.reason.length !in 10..500) bad("/reason")
        val reach = reachOf(p)
        return admWrite {
            d.db.jdbi.inTransaction<OutletRequestDto, Exception> { h ->
                val r = one(h, u, reach, lock = true) ?: admNotFound("request not found")
                if (r["status"] == "rejected" && (r["decided_by"] as Number?)?.toLong() == p.userId) return@inTransaction dto(h, r, p)
                // Vendor rule (reconcile row 93): Reject, like Approve, is only on a verified request; a pending one is verified first.
                if (r["status"] != "verified") throw ApiProblem(ProblemCode.ERR_CONFLICT, "only a verified request can be rejected (it is ${r["status"]})")
                if (r["request_type"] == "location" && p.role !in LOCATION_DECIDERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a base location update is decided by the TSO")
                sod(p, r)
                h.createUpdate("UPDATE app.outlet_change_request SET status = 'rejected', status_changed_at = :at, decided_by = :me, decided_at = :at, decision_reason = :why WHERE client_uuid = :u")
                    .bind("at", odt(d.clock.now())).bind("me", p.userId).bind("why", req.reason).bind("u", u).execute()
                event(h, u, "rejected", p, req.reason)
                dto(h, one(h, u, reach, lock = false)!!, p)
            }
        }
    }

    fun approve(call: ApplicationCall, p: AronPrincipal, u: UUID, req: OutletRequestApproveDto): OutletRequestDto {
        if (p.role !in DECIDERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "requests are approved by the TSO, the DMO or an admin")
        if (req.change_reason.length !in 10..500) bad("/change_reason")
        req.outlet_code?.let { if (!Regex("^[0-9A-Za-z][0-9A-Za-z._/-]{0,31}$").matches(it)) bad("/outlet_code") }
        val ctx = d.ctx(call, p)
        val outcome = admWrite {
            d.db.jdbi.inTransaction<OutletRequestDto, Exception> { h ->
                val r = one(h, u, ctx.reach, lock = true) ?: admNotFound("request not found")
                if (r["status"] == "approved" && (r["decided_by"] as Number?)?.toLong() == p.userId) {
                    // A retry is the same call; the same approver naming ANOTHER cluster than the one the approval used is a conflict, never a silent 200 (review B4).
                    if (req.cluster_id != null && r["request_type"] in setOf("new", "cluster")) {
                        // Compared with the cluster the approval RECORDED (approved_cluster_id, V0191), never with the outlet's cluster now (a later move or info request must not turn a retry into a conflict).
                        val used = (r["approved_cluster_id"] as Number?)?.toLong()
                        if (used != null && used != req.cluster_id) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the request was already approved with cluster $used", context = mapOf("guard" to JsonPrimitive("already_approved_other_cluster")))
                    }
                    return@inTransaction dto(h, r, p)
                }
                if (r["status"] != "verified") throw ApiProblem(ProblemCode.ERR_CONFLICT, "only a verified request can be approved (it is ${r["status"]})")
                sod(p, r)
                updateBaseGuards(h, r)
                if (r["request_type"] == "location" && p.role !in LOCATION_DECIDERS) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a base location update is approved by the TSO")
                val created = apply(h, ctx, r, req)
                // The cluster the approval used, recorded with it (write-once): a retry that names another cluster is a conflict against THIS value.
                val usedCluster = if (r["request_type"] in setOf("new", "cluster")) (h.row("SELECT cluster_id FROM app.outlet WHERE id = :o", "o" to (created ?: r["outlet_id"]))?.get("cluster_id") as Number?)?.toLong() else null
                h.createUpdate("UPDATE app.outlet_change_request SET status = 'approved', status_changed_at = :at, decided_by = :me, decided_at = :at, decision_reason = :why, created_outlet_id = :co, approved_cluster_id = :ac WHERE client_uuid = :u")
                    .bind("at", odt(d.clock.now())).bind("me", p.userId).bind("why", req.change_reason).bindAny("co", created).bindAny("ac", usedCluster).bind("u", u).execute()
                // R3: a cluster the approver chose is part of the trail (who chose which cluster), not only of the new outlet.
                event(h, u, "approved", p, if (req.cluster_id != null) "cluster_id=${req.cluster_id} chosen by the approver; ${req.change_reason}" else req.change_reason)
                dto(h, one(h, u, ctx.reach, lock = false)!!, p)
            }
        }
        d.geo.invalidate()
        return outcome
    }

    /**
     * The cluster a new shop names by the client uuid of its own `cluster_create` request (contract 1.16.0): the live cluster that request made. Null when no uuid is given;
     * a request that is not approved yet is a 409 `cluster_request_pending` (approve the cluster first, or give `cluster_id`), an unknown one a 400.
     */
    private fun clusterOfRequest(h: Handle, uuid: String?, user: Long?, zone: Long?): Long? {
        if (uuid == null) return null
        val u = runCatching { UUID.fromString(uuid) }.getOrNull() ?: bad("/proposed/cluster_request_uuid")
        val q = h.row(
            "SELECT q.status, q.created_cluster_id, q.user_id, r.zone_id FROM app.outlet_change_request q LEFT JOIN app.route r ON r.id = q.route_id WHERE q.client_uuid = :u AND q.request_type = 'cluster_create' AND q.voided_at IS NULL", "u" to u,
        ) ?: throw noUsableCluster("the cluster request is unknown", "cluster_request_refused")
        // The same user and the same zone as the shop (the ingest drops a mismatch it can see; a request that arrived later is judged here).
        if ((q["user_id"] as Number?)?.toLong() != user || (zone != null && (q["zone_id"] as Number?)?.toLong() != zone))
            throw noUsableCluster("the cluster request is not this requester's in this zone", "cluster_request_refused")
        (q["created_cluster_id"] as Number?)?.let { made ->
            if (h.row("SELECT 1 AS x FROM app.cluster WHERE id = :c AND status = 'active'", "c" to made.toLong()) == null)
                throw noUsableCluster("the cluster made by the cluster request is no longer live", "cluster_request_refused")
            return made.toLong()
        }
        // A refused / lapsed / discarded cluster request will never make a cluster: the approver gives the shop a cluster on approval (`cluster_id`); a pending one is approved first (or the approver gives `cluster_id` now).
        val refused = q["status"] in setOf("rejected", "lapsed", "discarded")
        throw noUsableCluster(if (refused) "the cluster request was ${q["status"]}" else "the cluster request is ${q["status"]}; approve it first", if (refused) "cluster_request_refused" else "cluster_request_pending")
    }

    private fun noUsableCluster(why: String, guard: String) =
        ApiProblem(ProblemCode.ERR_CONFLICT, "$why: this request has no usable cluster; give `cluster_id` (a live cluster of the route's zone) on approval", context = mapOf("guard" to JsonPrimitive(guard)))

    /** The cluster the approver gives (review R3): must be a live cluster of [zone]; anything else is a 400 on `/cluster_id`. */
    private fun approverCluster(h: Handle, cluster: Long, zone: Long?): Long {
        val row = h.row("SELECT zone_id, status FROM app.cluster WHERE id = :c", "c" to cluster) ?: bad("/cluster_id", "unknown_cluster")
        if (row["status"] != "active") bad("/cluster_id", "cluster_not_live")
        if (zone == null || (row["zone_id"] as Number).toLong() != zone) bad("/cluster_id", "cluster_not_in_zone")
        return cluster
    }

    /** Applies an approved request to the outlet master; returns the new outlet's id for a `new` request. */
    private fun apply(h: Handle, ctx: AdminCtx, r: Map<String, Any?>, req: OutletRequestApproveDto): Long? {
        val p = Json.parseToJsonElement(r["proposed"].toString()).jsonObject
        fun s(k: String): Any? = p[k]?.let { v ->
            val prim = v as? JsonPrimitive ?: bad("/proposed/$k")
            when { prim is JsonNull -> null; prim.isString -> prim.content; else -> prim.longOrNull ?: prim.doubleOrNull ?: prim.booleanOrNull }
        }
        // Typed reads: an app proposal is not re-validated at ingest, so a wrong type is a 400, never a cast failure.
        fun id(k: String): Long? = s(k)?.let { v -> (v as? Long) ?: (v as? Double)?.takeIf { it % 1.0 == 0.0 }?.toLong() ?: bad("/proposed/$k") }
        fun num(k: String): Double? = s(k)?.let { v -> (v as? Number)?.toDouble() ?: bad("/proposed/$k") }
        fun text(k: String): String? = s(k)?.let { v -> v as? String ?: bad("/proposed/$k") }
        val verification = h.row(
            "SELECT sub_channel_id, geo_class FROM app.outlet_request_event WHERE request_uuid = :u AND event = 'verified' AND voided_at IS NULL " +
                "AND actor_user_id IS NOT DISTINCT FROM :v ORDER BY at DESC, id DESC LIMIT 1",
            "u" to r["client_uuid"], "v" to r["verified_by"],
        )
        val outletId = (r["outlet_id"] as Number?)?.toLong()
        val reason = req.change_reason
        if (req.cluster_id != null && r["request_type"] !in setOf("new", "cluster")) bad("/cluster_id", "not_applicable")
        fun update(vals: Map<String, Any?>) {
            val cur = h.row("SELECT version, status FROM app.outlet WHERE id = :o", "o" to outletId) ?: admNotFound("outlet not found")
            if (cur["status"] != "active") throw ApiProblem(ProblemCode.ERR_CONFLICT, "the outlet is ${cur["status"]}")
            adminUpdate(h, ctx, OUTLET, outletId!!, (cur["version"] as Number).toInt(), vals, null, reason)
        }
        when (r["request_type"]) {
            "new" -> {
                val sub = (verification?.get("sub_channel_id") as Number?)?.toLong() ?: id("sub_channel_id") ?: bad("/proposed/sub_channel_id", "required")
                val channel = h.row("SELECT channel FROM app.sub_channel WHERE id = :s", "s" to sub)?.get("channel") ?: bad("/proposed/sub_channel_id", "unknown_sub_channel")
                val route = req.route_id ?: (r["route_id"] as Number?)?.toLong() ?: bad("/route_id", "required")
                val routeZone = (h.row("SELECT zone_id FROM app.route WHERE id = :r", "r" to route) ?: bad("/route_id", "unknown_route"))["zone_id"] as Number
                // R3: the approver's cluster wins; else the proposal's own cluster (when it is still a live one), else the cluster of the shop's cluster request. Never stuck: no usable cluster is a 409 that says to give one.
                val cluster = req.cluster_id?.let { approverCluster(h, it, routeZone.toLong()) }
                    ?: id("cluster_id")?.takeIf { h.row("SELECT 1 AS x FROM app.cluster WHERE id = :c AND status = 'active'", "c" to it) != null }
                    ?: clusterOfRequest(h, text("cluster_request_uuid"), (r["user_id"] as Number?)?.toLong(), routeZone.toLong())
                    ?: throw noUsableCluster("the shop names no cluster", "cluster_required")
                val zone = h.row("SELECT zone_id FROM app.cluster WHERE id = :c", "c" to cluster)?.get("zone_id") ?: bad("/proposed/cluster_id", "unknown_cluster")
                val vals = linkedMapOf<String, Any?>(
                    "name" to text("name"), "name_bn" to text("name_bn"), "owner_name" to text("owner_name"), "contact_number" to text("contact_number"),
                    "address" to text("address"), "zone_id" to (zone as Number).toLong(), "route_id" to route, "cluster_id" to cluster, "channel" to channel,
                    "sub_channel_id" to sub, "geo_class" to (verification?.get("geo_class") ?: text("geo_class")), "lat" to num("lat"), "lng" to num("lng"),
                    "outlet_kind" to "retail",
                )
                // F-ADM-037: the code of an approved outlet is the explicit one, else the next of its zone's sequence; it never changes afterwards (code is not patchable).
                vals["code"] = req.outlet_code ?: nextOutletCode(h, zone.toLong())
                val row = adminInsert(h, ctx, OUTLET, vals, null, reason)
                val id = (row["id"] as Number).toLong()
                // The pin was taken on site and verified: confirmed (docs/24 s12.2).
                if (row["lat"] != null) h.createUpdate("UPDATE app.outlet SET location_confirmed = true WHERE id = :o").bind("o", id).execute()
                return id
            }
            "close" -> update(mapOf("status" to "closed"))
            "cluster_create" -> {
                // Contract 1.16.0 (SRM-B-35): an approved cluster proposal is a LIVE cluster of the route's zone at once (owner default, part B question 3).
                val route = (r["route_id"] as Number?)?.toLong() ?: bad("/route_id", "required")
                val zone = (h.row("SELECT zone_id FROM app.route WHERE id = :r", "r" to route) ?: bad("/route_id", "unknown_route"))["zone_id"] as Number
                val name = (text("name") ?: bad("/proposed/name", "required")).trim().replace(Regex("\\s+"), " ")
                h.row("SELECT id, status FROM app.cluster WHERE zone_id = :z AND app.norm_cluster_name(name) = app.norm_cluster_name(:n)", "z" to zone.toLong(), "n" to name)?.let { hit ->
                    if (hit["status"] != "active") throw ApiProblem(ProblemCode.ERR_CONFLICT, "a cluster of this name exists in the zone but is inactive (cluster ${hit["id"]}): reactivate it in the cluster list instead of approving a new one", context = mapOf("guard" to JsonPrimitive("cluster_name_inactive")))
                    throw ApiProblem(ProblemCode.ERR_CONFLICT, "a cluster of this name already exists in the zone", context = mapOf("guard" to JsonPrimitive("cluster_name_exists")))
                }
                // A concurrent approval of the same name loses at the unique index (V0191) and answers like the check above.
                val row = try { adminInsert(h, ctx, CLUSTER, linkedMapOf("zone_id" to zone.toLong(), "name" to name), null, reason) } catch (e: Exception) {
                    if (generateSequence<Throwable>(e) { it.cause }.any { it is java.sql.SQLException && it.sqlState == "23505" && (it.message?.contains("cluster_zone_name_norm_key") == true || it.message?.contains("cluster_zone_id_name_key") == true) })
                        throw ApiProblem(ProblemCode.ERR_CONFLICT, "a cluster of this name already exists in the zone", context = mapOf("guard" to JsonPrimitive("cluster_name_exists")))
                    throw e
                }
                h.createUpdate("UPDATE app.outlet_change_request SET created_cluster_id = :c WHERE client_uuid = :u").bind("c", (row["id"] as Number).toLong()).bind("u", r["client_uuid"]).execute()
                return null
            }
            "info" -> {
                // Contract 1.14.0 (SRM-B-40): an info request may also carry the outlet's new cluster; it must be a cluster of the outlet's own zone.
                val newCluster = id("cluster_id")
                if (newCluster != null) {
                    val cz = h.row("SELECT zone_id FROM app.cluster WHERE id = :c", "c" to newCluster)?.get("zone_id") ?: bad("/proposed/cluster_id", "unknown_cluster")
                    val oz = h.row("SELECT zone_id FROM app.outlet WHERE id = :o", "o" to outletId)?.get("zone_id")
                    if (oz != null && (oz as Number).toLong() != (cz as Number).toLong()) bad("/proposed/cluster_id", "cluster_not_in_outlet_zone")
                }
                update(p.keys.filter { it in setOf("name", "name_bn", "owner_name", "contact_number", "address", "sub_channel_id", "cluster_id") }.associateWith { if (it == "sub_channel_id" || it == "cluster_id") id(it) else text(it) })
            }
            "cluster" -> {
                val ownZone = (h.row("SELECT zone_id FROM app.outlet WHERE id = :o", "o" to outletId)?.get("zone_id") as Number?)?.toLong()
                val cluster = req.cluster_id?.let { approverCluster(h, it, ownZone) }
                    ?: id("cluster_id")?.takeIf { h.row("SELECT 1 AS x FROM app.cluster WHERE id = :c AND status = 'active'", "c" to it) != null }
                    ?: throw noUsableCluster("the request names no live cluster", "cluster_required")
                update(mapOf("cluster_id" to cluster))
            }
            "route_add" -> update(mapOf(
                // SRM-B-42: a route_add from the SR app may carry no cluster; then the outlet keeps the cluster it has (never a 400 that strands the request).
                "cluster_id" to (id("cluster_id") ?: (h.row("SELECT cluster_id FROM app.outlet WHERE id = :o", "o" to outletId)?.get("cluster_id") as Number?)?.toLong() ?: bad("/proposed/cluster_id", "required")), "route_id" to (req.route_id ?: (r["route_id"] as Number?)?.toLong() ?: bad("/route_id", "required"))))
            "location" -> {
                update(mapOf("lat" to (num("lat") ?: bad("/proposed/lat", "required")), "lng" to (num("lng") ?: bad("/proposed/lng", "required"))))
                h.createUpdate("UPDATE app.outlet SET location_confirmed = true WHERE id = :o").bind("o", outletId).execute()
            }
        }
        return null
    }

    companion object {
        val VERIFIERS = setOf(Role.AMO, Role.TSO, Role.ADMIN, Role.SUPERADMIN)
        val DECIDERS = setOf(Role.DMO, Role.TSO, Role.ADMIN, Role.SUPERADMIN)
        /** A base location update needs the AMO to verify and the TSO to approve, always (vendor rule, reconcile row 68). */
        val LOCATION_VERIFIERS = setOf(Role.AMO, Role.ADMIN, Role.SUPERADMIN)
        val LOCATION_DECIDERS = setOf(Role.TSO, Role.ADMIN, Role.SUPERADMIN)
    }
}

/**
 * The AMO app's `outlet_request_verification` record (stored as an `outlet_request_event` by the generic writer) moves
 * the request on: `verified` sets it verified, `discarded` discards it, only while it is pending and only when the
 * verifier is not the requester (otherwise the event stays in the trail and the request is unchanged). A guarded UPDATE
 * in the record's transaction, so a resend or a second verification never moves it twice.
 */
/**
 * The SR app's `outlet_change_request` record (contract 1.14.0, SRM-B-35, SRM-B-40, SRM-B-42). A request is never lost for an optional label:
 * - a proposed `cluster_id` that names no cluster, or (on an `info` request) a cluster outside the outlet's zone, is DROPPED from the stored
 *   proposal ([rewrite]) and the request carries the flag `cluster_dropped` (an `outlet_request_event` of kind `flag_cluster_dropped`, note =
 *   the cluster id sent), so the approver sees it; the name, phone and address change are stored as sent;
 * - a `new` request that looks like the user's own earlier live request for the same shop (same normalised name and mobile number in the 7
 *   business days up to the record's date, another client_uuid) is STORED as its own request and carries the flag `possible_duplicate`
 *   (event `flag_possible_duplicate`, note = the earlier request's uuid) for the AMO / approver; the phone's ack stays `accepted`. Only the same
 *   client_uuid is a replay (the registry answers `duplicate`).
 * The flag events are server events (`via = job`, no actor), written once per request in [afterStored], and read by [dto] as `flags` and
 * `possible_duplicate_of`.
 */
class OutletChangeRequestHandler : RecordHandler {
    override val types: Set<String> = setOf("outlet_change_request")

    private fun type(rec: IngestRecord) = rec.payload["request_type"]?.jsonPrimitive?.contentOrNull

    private fun proposedCluster(rec: IngestRecord): Long? =
        (rec.payload["proposed"] as? JsonObject)?.get("cluster_id")?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull

    /**
     * The zone the request is for: the outlet's (info, cluster), the envelope route's, else the requester's home zone (new). Null = unknown, no zone check.
     */
    private fun requestZone(h: Handle, rec: IngestRecord): Long? {
        val outlet = rec.payload["outlet_id"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull
        if (outlet != null) h.createQuery("SELECT zone_id FROM app.outlet WHERE id = :o").bind("o", outlet).mapTo(Long::class.java).findOne().orElse(null)?.let { return it }
        val route = rec.envelope["route_id"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull
        if (route != null) h.createQuery("SELECT zone_id FROM app.route WHERE id = :r").bind("r", route).mapTo(Long::class.java).findOne().orElse(null)?.let { return it }
        return h.createQuery("SELECT home_zone_id FROM app.app_user WHERE id = :u").bind("u", rec.userId).mapTo(Long::class.java).findOne().orElse(null)
    }

    /**
     * A `cluster` request exists to move the outlet to that cluster: a cluster that is gone leaves nothing to store, so it is refused for good (schema_invalid), as before train 1.
     * A `cluster_create` request (contract 1.16.0) proposes a NEW cluster for the route it was made on: it needs a name and the envelope's route, carries no outlet, and its name must
     * not repeat a cluster of the route's zone or another open cluster request of that zone (CLUSTER_NAME_EXISTS, final, the detail names the existing cluster: the SR uses it instead).
     */
    override fun check(h: Handle, rec: IngestRecord): RecordRefusal? {
        if (type(rec) == "cluster_create") return checkClusterCreate(h, rec)
        if (type(rec) != "cluster") return null
        val cluster = proposedCluster(rec) ?: return null
        val there = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.cluster WHERE id = :c)").bind("c", cluster).mapTo(Boolean::class.java).one()
        return if (there) null else RecordRefusal(com.aktcl.aron.contract.RecordOutcomeCode.SCHEMA_INVALID, "cluster $cluster")
    }

    private fun checkClusterCreate(h: Handle, rec: IngestRecord): RecordRefusal? {
        fun bad(why: String) = RecordRefusal(com.aktcl.aron.contract.RecordOutcomeCode.SCHEMA_INVALID, why)
        if (rec.payload["outlet_id"]?.takeIf { it !is JsonNull } != null) return bad("a cluster request names no outlet")
        val name = ((rec.payload["proposed"] as? JsonObject)?.get("name") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?.trim()?.replace(Regex("\\s+"), " ") ?: return bad("proposed.name is required")
        if (name.length !in 1..120) return bad("proposed.name must be 1 to 120 characters")
        val route = rec.envelope["route_id"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull ?: return bad("a cluster request is made on a route")
        val zone = h.createQuery("SELECT zone_id FROM app.route WHERE id = :r").bind("r", route).mapTo(Long::class.java).findOne().orElse(null) ?: return bad("unknown route $route")
        val taken = h.createQuery("SELECT id FROM app.cluster WHERE zone_id = :z AND status = 'active' AND app.norm_cluster_name(name) = app.norm_cluster_name(:n) LIMIT 1").bind("z", zone).bind("n", name).mapTo(Long::class.java).findOne().orElse(null)
        if (taken != null) return RecordRefusal(com.aktcl.aron.contract.RecordOutcomeCode.CLUSTER_NAME_EXISTS, "cluster $taken has this name in the zone")
        val open = h.createQuery(
            """
            SELECT q.client_uuid::text FROM app.outlet_change_request q JOIN app.route r ON r.id = q.route_id
             WHERE q.request_type = 'cluster_create' AND q.voided_at IS NULL AND q.status IN ('pending', 'verified') AND r.zone_id = :z
               AND q.client_uuid <> CAST(:c AS uuid) AND app.norm_cluster_name(q.proposed ->> 'name') = app.norm_cluster_name(:n) LIMIT 1
            """.trimIndent(),
        ).bind("z", zone).bind("c", rec.clientUuid).bind("n", name).mapTo(String::class.java).findOne().orElse(null)
        if (open != null) return RecordRefusal(com.aktcl.aron.contract.RecordOutcomeCode.CLUSTER_NAME_EXISTS, "request $open already proposes this name in the zone")
        return null
    }

    /**
     * The cluster id the server cannot honour, or null. Gone cluster: dropped on info / new / route_add (the `cluster` type is refused in [check]).
     * Another zone's cluster: dropped on info, new and cluster, judged against [requestZone].
     */
    private fun clusterDropped(h: Handle, rec: IngestRecord): Long? {
        val cluster = proposedCluster(rec) ?: return null
        val cz = h.createQuery("SELECT zone_id FROM app.cluster WHERE id = :c").bind("c", cluster).mapTo(Long::class.java).findOne().orElse(null) ?: return cluster
        if (type(rec) in setOf("info", "new", "cluster")) {
            val rz = requestZone(h, rec) ?: return null
            if (rz != cz) return cluster
        }
        return null
    }

    override fun rewrite(h: Handle, rec: IngestRecord): JsonObject? {
        val dropId = clusterDropped(h, rec) != null
        val dropLink = clusterLinkDropped(h, rec) != null
        if (!dropId && !dropLink) return null
        val proposed = rec.payload["proposed"] as JsonObject
        return JsonObject(rec.payload + ("proposed" to JsonObject(proposed - listOfNotNull("cluster_id".takeIf { dropId }, "cluster_request_uuid".takeIf { dropLink }).toSet())))
    }

    private fun proposedLink(rec: IngestRecord): String? =
        (rec.payload["proposed"] as? JsonObject)?.get("cluster_request_uuid")?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

    /**
     * The `cluster_request_uuid` of a new shop the server cannot honour (review R3, should-fix), or null. It must name a `cluster_create` request of the SAME user on a route of the
     * SAME zone as the shop; a request that exists but is another user's, another zone's, another type or voided, one the server already refused or quarantined (its
     * `outlet_change_request` was never stored), and a link sent together with a usable `cluster_id` (the cluster id WINS: the link is ignored and flagged) are dropped, the shop is stored.
     * A uuid the server has not seen at all is kept: the cluster request may arrive later in another batch (any order); the approval checks it again.
     */
    private fun clusterLinkDropped(h: Handle, rec: IngestRecord): String? {
        if (type(rec) != "new") return null
        val link = proposedLink(rec) ?: return null
        val u = runCatching { UUID.fromString(link) }.getOrNull() ?: return link
        if (proposedCluster(rec) != null && clusterDropped(h, rec) == null) return link   // both sent and the cluster id is usable: it wins
        val q = h.createQuery(
            "SELECT q.user_id, q.request_type, q.voided_at IS NOT NULL AS voided, r.zone_id FROM app.outlet_change_request q LEFT JOIN app.route r ON r.id = q.route_id WHERE q.client_uuid = :u",
        ).bind("u", u).map { rs, _ -> listOf(rs.getLong("user_id"), rs.getString("request_type"), rs.getBoolean("voided"), rs.getObject("zone_id")) }.findOne().orElse(null)
        if (q == null) {
            val refused = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.ingest_registry WHERE client_uuid = :u AND record_type = 'outlet_change_request' AND status IN ('rejected', 'quarantined'))")
                .bind("u", u).mapTo(Boolean::class.java).one()
            return if (refused) link else null
        }
        val zone = requestZone(h, rec)
        val sameZone = zone == null || (q[3] as Number?)?.toLong() == zone
        return if (q[0] == rec.userId && q[1] == "cluster_create" && q[2] == false && sameZone) null else link
    }

    private fun lookAlike(h: Handle, rec: IngestRecord): String? {
        if (rec.payload["request_type"]?.jsonPrimitive?.contentOrNull != "new") return null
        val proposed = rec.payload["proposed"] as? JsonObject ?: return null
        val name = proposed["name"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.replace(Regex("\\s+"), " ") ?: return null
        val phone = proposed["contact_number"]?.jsonPrimitive?.contentOrNull ?: return null
        return h.createQuery(
            """
            SELECT client_uuid::text FROM app.outlet_change_request
             WHERE user_id = :u AND request_type = 'new' AND voided_at IS NULL AND status IN ('pending', 'verified', 'approved')
               AND client_uuid <> CAST(:c AS uuid) AND business_date BETWEEN :since AND :today
               AND lower(regexp_replace(btrim(proposed ->> 'name'), '\s+', ' ', 'g')) = :n AND proposed ->> 'contact_number' = :p
             ORDER BY id LIMIT 1
            """.trimIndent(),
        ).bind("u", rec.userId).bind("c", rec.clientUuid).bind("since", rec.businessDate.minusDays(7)).bind("today", rec.businessDate)
            .bind("n", name).bind("p", phone).mapTo(String::class.java).findOne().orElse(null)
    }

    override fun afterStored(h: Handle, rec: IngestRecord, serverId: Long?) {
        fun flag(kind: String, note: String) = h.createUpdate(
            """
            INSERT INTO app.outlet_request_event (request_uuid, event, actor_user_id, via, business_date, at, note)
            SELECT CAST(:u AS uuid), :k, NULL, 'job', :bd, :at, :n
             WHERE NOT EXISTS (SELECT 1 FROM app.outlet_request_event WHERE request_uuid = CAST(:u AS uuid) AND event = :k)
            """.trimIndent(),
        ).bind("u", rec.clientUuid).bind("k", kind).bind("bd", rec.businessDate).bind("at", OffsetDateTime.ofInstant(rec.receivedAt, java.time.ZoneOffset.UTC)).bind("n", note).execute()
        val droppedId = clusterDropped(h, rec)
        val droppedLink = clusterLinkDropped(h, rec)
        if (droppedId != null || droppedLink != null) {
            flag("flag_cluster_dropped", listOfNotNull(droppedId?.toString(), droppedLink?.let { "cluster_request_uuid=$it" }).joinToString("; "))
        }
        lookAlike(h, rec)?.let { flag("flag_possible_duplicate", it) }
        provisionalBase(h, rec)?.let { flag("flag_provisional_base", it) }
    }

    /**
     * D-GEOCALL-02 (contract 1.37.0): an outlet with NO base point takes the SR's first good capture as a PROVISIONAL base at once, behind
     * `cfg.geo.provisional_base_on_first_capture` (default ON for the pilot), so the next calls are geo-validated against it instead of becoming force sales.
     * Only a `location` request of an SR/AMO phone for an ACTIVE outlet that has neither an approved point (`lat`) nor a provisional one qualifies, and only
     * when the capture is good: fix status ok, not mocked, accuracy within `cfg.geo.max_accuracy_m`, and the phone's anti-spoofing evidence PRESENT and EMPTY
     * (an older phone that sent none is unknown, not clean, so it never sets a base by itself; any code, hard or soft, blocks). The guard is in the UPDATE, so a
     * provisional point never overrides an approved one, a second capture never moves the first, and a replay changes nothing. The request itself is untouched: it
     * stays pending for AMO verification and DMO approval, and carries the flag `provisional_base` (event `flag_provisional_base`, note = the point) that the
     * portal queue shows; approval then sets the confirmed point as before (a confirmed `lat` outranks the provisional one everywhere). Returns the flag note, or null.
     */
    private fun provisionalBase(h: Handle, rec: IngestRecord): String? {
        if (type(rec) != "location") return null
        if (!HandleConfig.bool(h, "cfg.geo.provisional_base_on_first_capture", true)) return null
        val outlet = rec.payload["outlet_id"]?.jsonPrimitive?.longOrNull ?: return null
        val fix = rec.payload["fix"] as? JsonObject ?: return null
        fun num(k: String) = (fix[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull
        val lat = num("lat"); val lng = num("lng"); val acc = num("accuracy_m")
        if ((fix["fix_status"] as? JsonPrimitive)?.contentOrNull != "ok" || (fix["is_mock"] as? JsonPrimitive)?.booleanOrNull != false) return null
        if (lat == null || lng == null || acc == null || !com.aktcl.aron.rules.Geo.isValidCoordinate(lat, lng) || !acc.isFinite() || acc < 0) return null
        if (acc > HandleConfig.int(h, "cfg.geo.max_accuracy_m", 100)) return null
        val signals = fix["signals"] as? kotlinx.serialization.json.JsonArray ?: return null   // absent = an older phone: unknown, not clean
        if (signals.isNotEmpty()) return null
        val n = h.createUpdate(
            """
            UPDATE app.outlet SET provisional_lat = :la, provisional_lng = :ln, location_basis = 'provisional', location_accuracy_m = :acc
             WHERE id = :o AND status = 'active' AND lat IS NULL AND lng IS NULL AND provisional_lat IS NULL AND location_confirmed = false
            """.trimIndent(),
        ).bind("la", lat).bind("ln", lng).bind("acc", acc).bind("o", outlet).execute()
        if (n == 0) return null
        h.createUpdate(
            "INSERT INTO app.outlet_location_history (outlet_id, lat, lng, accuracy_m, source, basis, source_client_uuid) VALUES (:o, :la, :ln, :acc, 'capture', 'provisional', CAST(:u AS uuid))",
        ).bind("o", outlet).bind("la", lat).bind("ln", lng).bind("acc", acc).bind("u", rec.clientUuid).execute()
        return "provisional base ${"%.6f".format(java.util.Locale.ROOT, lat)},${"%.6f".format(java.util.Locale.ROOT, lng)} accuracy ${Math.round(acc)} m, awaiting AMO verification"
    }
}

class OutletRequestVerificationHandler(private val reach: ReachResolver? = null) : RecordHandler {
    override val types: Set<String> = setOf("outlet_request_verification")

    /**
     * BC-84: an AMO's verification of a request outside its reach on the record's business date is quarantined
     * `scope_out_of_reach` (stored nowhere, reviewable), as the web verify answers 404. The request's zone is the one
     * the web reads use (outlet, route, proposed cluster, requester's home zone); a request on one of the AMO's own
     * routes is in reach. An unknown request is left to the trail (nothing moves).
     */
    override fun check(h: Handle, rec: IngestRecord): RecordRefusal? {
        val resolver = reach ?: return null
        if (rec.role != Role.AMO) return null
        val u = rec.payload["request_uuid"]?.jsonPrimitive?.contentOrNull?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
        val where = h.createQuery(
            """
            SELECT coalesce(o.zone_id, rt.zone_id, pc.zone_id, ru.home_zone_id) AS zone_id, q.route_id
              FROM app.outlet_change_request q LEFT JOIN app.outlet o ON o.id = q.outlet_id LEFT JOIN app.route rt ON rt.id = q.route_id
              LEFT JOIN app.cluster pc ON pc.id = CASE WHEN q.proposed ->> 'cluster_id' ~ '^[0-9]{1,18}$' THEN (q.proposed ->> 'cluster_id')::bigint END
              LEFT JOIN app.app_user ru ON ru.id = q.user_id
             WHERE q.client_uuid = :u AND q.voided_at IS NULL
            """.trimIndent(),
        ).bind("u", u).map { rs, _ -> (rs.getObject("zone_id") as Long?) to (rs.getObject("route_id") as Long?) }.findOne().orElse(null) ?: return null
        val r = resolver.reach(rec.userId, rec.role, 0, rec.businessDate)
        val inReach = r.national || (where.first != null && where.first in r.zoneIds) || (where.second != null && where.second in r.routeIds)
        return if (inReach) null else RecordRefusal(com.aktcl.aron.contract.RecordOutcomeCode.SCOPE_OUT_OF_REACH, "outlet request $u is outside the AMO's reach")
    }

    override fun afterStored(h: Handle, rec: IngestRecord, serverId: Long?) {
        // Only the AMO verifies from the app (docs/24 s12.2); another role's record stays in the trail and moves nothing.
        if (rec.role != Role.AMO) return
        val u = rec.payload["request_uuid"]?.jsonPrimitive?.contentOrNull ?: return
        val decision = rec.payload["decision"]?.jsonPrimitive?.contentOrNull ?: return
        val at = rec.envelope["captured_at"]?.jsonPrimitive?.contentOrNull?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() } ?: return
        when (decision) {
            "verified" -> h.createUpdate(
                "UPDATE app.outlet_change_request SET status = 'verified', status_changed_at = :now, verified_by = :me, verified_at = :at WHERE client_uuid = CAST(:u AS uuid) AND status = 'pending' AND user_id <> :me",
            ).bind("at", at).bind("now", OffsetDateTime.ofInstant(rec.receivedAt, java.time.ZoneOffset.UTC)).bind("me", rec.userId).bind("u", u).execute()
            "discarded" -> h.createUpdate(
                "UPDATE app.outlet_change_request SET status = 'discarded', status_changed_at = :now WHERE client_uuid = CAST(:u AS uuid) AND status = 'pending' AND user_id <> :me",
            ).bind("now", OffsetDateTime.ofInstant(rec.receivedAt, java.time.ZoneOffset.UTC)).bind("me", rec.userId).bind("u", u).execute()
        }
    }
}

private val GNSS_KEYS = setOf(
    "window_ms", "satellites_visible", "satellites_used", "constellations_used", "cn0_used_mean_dbhz", "cn0_used_max_dbhz",
    "cn0_used_stddev_dbhz", "cn0_all_mean_dbhz", "ephemeris_share", "raw_supported", "raw_measurement_count", "agc_db_mean",
)
private val CELL_KEYS = setOf("mcc", "mnc", "tac", "ci", "rsrp_dbm", "serving")
private val WIFI_HASH = Regex("^[0-9a-f]{16}$")

/**
 * F-ADM-037 outlet code rule (the Apsis rule is unknown, docs/15; smallest correct version, logged in DECISIONS.md): `<ZONE CODE>-<NNN>`, NNN the next number
 * after the highest numeric suffix of the zone's codes with that prefix, three digits at least, under a per-zone lock so two approvals never take the same one.
 * A zone code that does not fit the outlet code form is cleaned (other characters become `-`) and the code is kept within 32 characters.
 */
internal fun nextOutletCode(h: Handle, zoneId: Long): String {
    h.execute("SELECT pg_advisory_xact_lock(hashtextextended(?, 7))", "outlet_code:$zoneId")
    val zoneCode = h.createQuery("SELECT code FROM app.zone WHERE id = :z").bind("z", zoneId).mapTo(String::class.java).one()
    val prefix = zoneCode.replace(Regex("[^0-9A-Za-z]"), "-").take(27)
    val used = h.createQuery("SELECT code FROM app.outlet WHERE code LIKE :p").bind("p", "$prefix-%").mapTo(String::class.java).list()
    val next = (used.mapNotNull { it.removePrefix("$prefix-").toIntOrNull()?.takeIf { n -> n >= 0 } }.maxOrNull() ?: 0) + 1
    return "$prefix-" + next.toString().padStart(3, '0')
}
