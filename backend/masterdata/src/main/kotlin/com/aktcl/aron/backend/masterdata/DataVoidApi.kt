package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.IngestRecord
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.RecordHandler
import com.aktcl.aron.backend.platform.RecordRefusal
import com.aktcl.aron.backend.platform.RequestJson
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.RecordOutcomeCode
import com.aktcl.aron.contract.Role
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Serializable
data class DataVoidIn(val client_uuid: String, val route_id: Long, val business_date: String, val scope: String, val reason: String)

@Serializable
data class DataVoidOut(val route_id: Long, val business_date: String, val scope: String, val voided_at: String, val tombstoned_records: Int, val pending_rows_reported: Int?)

class DataVoidDeps(val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM, val dayInputs: com.aktcl.aron.backend.platform.DayInputsChanged? = null)

/** TSO (own scope) and the ops admins (docs/21 matrix `day.void`). */
private val VOID_ROLES = setOf(Role.TSO, Role.ADMIN, Role.SUPERADMIN)

/**
 * Record tables a data void tombstones: every table that carries `route_id`, `business_date`, `client_uuid` and `voided_at`
 * (docs/24 s4.9 rule 5). Those of the web back office are listed in [WEB_TABLES] and are voided when their migration exists.
 */
// gift_choice is deliberately NOT here (C-R5, D-LOY-API-26): a choice is the outlet's standing pick of its quarterly gift (app.gift_assignment carries the state), not a sale of the route-day; a void of a
// day's sales must not reset what an outlet chose, and tombstoning the choice rows would not revert the assignment anyway. Redemptions and gift photos of the day are voided as before.
internal val APP_VOID_TABLES = listOf(
    "attendance_event", "route_day_event", "day_exception", "stock_movement", "visit", "visit_skip", "memo", "memo_line", "memo_discount",
    "qc_entry_line", "print_event", "memo_void", "due_collection", "survey_response", "distribution_check", "distribution_check_line",
    "call_assessment", "call_assessment_answer", "outlet_change_request", "content_view", "redemption", "redemption_line", "gift_photo",
    "price_compliance_check", "sale_abort",
)

/** Back-office entry tables (docs/24 s11); absent until the db lane ships them (docs/requests/backend-admin-web-entry-tables.md). */
internal val WEB_TABLES = listOf("web_entry_route_day", "web_entry_line", "web_entry_category_memo", "qc_summary_entry")

/** `POST /v1/admin/data-void` (F-API-048, F-ADM-058). */
fun Route.dataVoidRoutes(d: DataVoidDeps) {
    authenticated(d.guard) { post("/admin/data-void") { call.respond(voidDay(call, d)) } }
}

private fun bad(pointer: String, code: String = "invalid_value"): Nothing = AdminSupport.bad(pointer, code)

private suspend fun voidDay(call: ApplicationCall, d: DataVoidDeps): DataVoidOut {
    val p = call.principal
    if (p.role !in VOID_ROLES) throw AdminSupport.forbidden("a data void is not available to this role")
    val req = try { RequestJson.decodeFromString<DataVoidIn>(call.receiveText()) } catch (e: kotlinx.serialization.SerializationException) {
        bad("body", "invalid_body")
    }
    val id = AdminSupport.uuid(req.client_uuid, "body.client_uuid")
    if (req.route_id < 1) bad("body.route_id")
    val date = AdminSupport.date(req.business_date, "body.business_date")
    if (req.scope !in setOf("web_entry", "app_memos", "all")) bad("body.scope")
    // docs/24 s8.5 and docs/15 F-ADM-058: voiding app memos needs a role above TSO; a TSO may void web entry only (docs/21 day.void, own scope).
    if (req.scope != "web_entry" && p.role == Role.TSO) throw AdminSupport.forbidden("voiding app memos needs an administrator")
    AdminSupport.noNul("body.reason", req.reason)
    val reason = req.reason.trim()
    if (reason.length > 500 || reason.length < 10) bad("body.reason", "length")
    if (date.isAfter(AdminSupport.today(d.clock))) bad("body.business_date", "future")
    val reach = AdminSupport.reach(d.reach, call, d.clock)
    val now = AdminSupport.utc(d.clock)
    return d.db.jdbi.inTransaction<DataVoidOut, Exception> { h ->
        // One void per client_uuid, and no ingest of this route-day in flight while the barrier is written (shared lock in the barrier handler).
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "void:" + req.client_uuid).mapTo(String::class.java).findOne()
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "voidday:${req.route_id}:$date").mapTo(String::class.java).findOne()
        // Replay first: the caller's own stored void answers before reach is re-judged (a route moved out of the caller's
        // reach since must not turn a retry into 403). It reports no live pending rows when the route is out of reach now.
        val own = h.createQuery("SELECT route_id, business_date, barrier_at, affected FROM app.route_day_void_barrier WHERE client_uuid = :u AND voided_by = :me")
            .bind("u", id).bind("me", p.userId)
            .map { rs, _ -> Triple(rs.getLong(1), rs.getObject(2, java.time.LocalDate::class.java), rs.getObject(3, OffsetDateTime::class.java)) to rs.getString(4) }.findOne().orElse(null)
        if (own != null) {
            val (key, affected) = own
            if (key.first != req.route_id || key.second != date) throw ApiProblem(ProblemCode.ERR_CONFLICT, "client_uuid already voids a different route-day")
            val o = kotlinx.serialization.json.Json.parseToJsonElement(affected) as kotlinx.serialization.json.JsonObject
            if (o["scope"]?.let { (it as JsonPrimitive).content } != req.scope) throw ApiProblem(ProblemCode.ERR_CONFLICT, "client_uuid already voided another scope")
            val z = h.createQuery("SELECT zone_id FROM app.route WHERE id = :r").bind("r", req.route_id).mapTo(Long::class.java).findOne().orElse(null)
            val pendingNow = if (z != null && reach.coversRoute(req.route_id, z)) pendingRows(h, req.route_id) else null
            return@inTransaction DataVoidOut(req.route_id, date.toString(), req.scope, key.third.toInstant().wire(), (o["total"] as JsonPrimitive).content.toInt(), pendingNow)
        }
        // One void per route at a time: the route row is the lock.
        val zone = h.createQuery("SELECT zone_id FROM app.route WHERE id = :r FOR UPDATE").bind("r", req.route_id).mapTo(Long::class.java).findOne().orElse(null)
        if (zone == null || !reach.coversRoute(req.route_id, zone)) throw AdminSupport.outOfScope("route outside your reach")
        val pending = pendingRows(h, req.route_id)
        val prior = h.createQuery("SELECT route_id, business_date, barrier_at, affected FROM app.route_day_void_barrier WHERE client_uuid = :u").bind("u", id)
            .map { rs, _ -> Triple(rs.getLong(1), rs.getObject(2, java.time.LocalDate::class.java), rs.getObject(3, OffsetDateTime::class.java)) to rs.getString(4) }.findOne().orElse(null)
        if (prior != null) {
            // A replay returns the first answer; the same uuid for another day is a conflict.
            val (key, affected) = prior
            if (key.first != req.route_id || key.second != date) throw ApiProblem(ProblemCode.ERR_CONFLICT, "client_uuid already voids a different route-day")
            val o = kotlinx.serialization.json.Json.parseToJsonElement(affected) as kotlinx.serialization.json.JsonObject
            if (o["scope"]?.let { (it as JsonPrimitive).content } != req.scope) throw ApiProblem(ProblemCode.ERR_CONFLICT, "client_uuid already voided another scope")
            return@inTransaction DataVoidOut(req.route_id, date.toString(), req.scope, key.third.toInstant().wire(), (o["total"] as JsonPrimitive).content.toInt(), pending)
        }
        val finalSubmitted = h.createQuery("SELECT count(*) FROM app.final_submit WHERE zone_id = :z AND business_date = :d AND reopened_at IS NULL").bind("z", zone).bind("d", date).mapTo(Int::class.java).one()
        if (finalSubmitted > 0) throw ApiProblem(ProblemCode.ERR_DAY_ALREADY_FINAL_SUBMITTED, "the zone-day is Final Submitted; a data void is not allowed")
        val tables = (if (req.scope != "web_entry") APP_VOID_TABLES else emptyList()) + (if (req.scope != "app_memos") WEB_TABLES.filter { exists(h, it) } else emptyList())
        val counts = linkedMapOf<String, Int>()
        val voidedUuids = mutableListOf<String>()
        val voidedMemos = mutableListOf<String>()
        for (t in tables) {
            // Lock order advisory, then rows (V0193): a gift photo's key locks are taken before its rows are updated, so a void and a concurrent photo insert cannot deadlock.
            if (t == "gift_photo") h.createQuery("SELECT app.gift_photo_lock_keys(:r, :d)").bind("r", req.route_id).bind("d", date).mapTo(Int::class.java).one()
            val uuids = h.createQuery("UPDATE app.$t SET voided_at = :now WHERE route_id = :r AND business_date = :d AND voided_at IS NULL RETURNING client_uuid").bind("now", now).bind("r", req.route_id).bind("d", date)
                .map { rs, _ -> rs.getString(1) }.list()
            if (uuids.isNotEmpty()) counts[t] = uuids.size
            voidedUuids += uuids
            if (t == "memo") voidedMemos += uuids
        }
        // B4: the rows and the Sales Submit anchor of the route-day are tombstoned; its derived late-row count follows, in this transaction.
        d.dayInputs?.changed(h, listOf(req.route_id), date)
        // An approved dues correction attached to a tombstoned memo would survive the void and leave the balance wrong: refuse the whole void
        // (smallest safe version; reversal through a ledger row is a later row, DECISIONS.md). Read after the tombstoning UPDATE, which waited
        // for any approval holding the memo row, so a concurrent approval is seen (the approval takes FOR SHARE on the memo).
        if (voidedMemos.isNotEmpty()) {
            val attached = h.createQuery("SELECT a.id FROM app.dues_adjustment a WHERE a.status = 'approved' AND a.memo_client_uuid IN (<u>) LIMIT 1")
                .bindList("u", voidedMemos.map { java.util.UUID.fromString(it) }).mapTo(Long::class.java).findOne().orElse(null)
            if (attached != null) throw ApiProblem(ProblemCode.ERR_DAY_DATA_VOID_NOT_ALLOWED, "a memo of this route-day has an approved dues adjustment (#$attached); a data void is not allowed")
        }
        // geo_fix has no client_uuid of its own: it follows its route-day.
        val fixes = h.createUpdate("UPDATE app.geo_fix SET voided_at = :now WHERE route_id = :r AND business_date = :d AND voided_at IS NULL").bind("now", now).bind("r", req.route_id).bind("d", date).execute()
        if (fixes > 0) counts["geo_fix"] = fixes
        if (voidedUuids.isNotEmpty()) {
            h.createUpdate("UPDATE app.ingest_registry SET status = 'voided' WHERE client_uuid IN (<u>) AND status = 'accepted'").bindList("u", voidedUuids.map { java.util.UUID.fromString(it) }).execute()
            reverseDues(h, voidedUuids, req.client_uuid)
        }
        if (voidedMemos.isNotEmpty()) {
            // The projector takes a voided memo out of the day aggregates (event catalogue: memo.voided v1).
            h.createUpdate(
                "INSERT INTO app.domain_event (event_type, payload_version, aggregate_type, aggregate_id, business_date, payload, source_client_uuid) " +
                    "SELECT 'memo.voided', 1, 'memo', m.client_uuid::text, m.business_date, jsonb_build_object('memo_uuid', m.client_uuid, 'route_id', m.route_id, 'voided_at', CAST(:at AS timestamptz), 'reason_code', 'data_void'), CAST(:src AS uuid) " +
                    "FROM app.memo m WHERE m.client_uuid IN (<u>)",
            ).bind("at", now).bind("src", req.client_uuid).bindList("u", voidedMemos.map { java.util.UUID.fromString(it) }).execute()
        }
        val total = counts.values.sum()
        val affected = buildJsonObject { put("scope", req.scope); put("total", total); counts.forEach { (k, v) -> put(k, v) } }
        h.createUpdate("INSERT INTO app.route_day_void_barrier (client_uuid, route_id, business_date, barrier_at, voided_by, reason, affected) VALUES (:u, :r, :d, :at, :by, :why, CAST(:a AS jsonb))")
            .bind("u", id).bind("r", req.route_id).bind("d", date).bind("at", now).bind("by", p.userId).bind("why", reason).bind("a", affected.toString()).execute()
        // F-SYS-086: the day tile follows every void, not only memo voids (those also reach the projector as memo.voided events).
        h.execute("SELECT app.mark_dirty('route_day_agg', ?, ?, 'data_void')", req.route_id, date)
        AuditWriter.write(h, p, "data_void", req.client_uuid, "void", null, buildJsonObject { put("route_id", req.route_id); put("business_date", date.toString()); put("scope", req.scope); put("tombstoned", total) }, reason, call.requestId)
        DataVoidOut(req.route_id, date.toString(), req.scope, now.toInstant().wire(), total, pending)
    }
}

private fun exists(h: Handle, table: String) = h.createQuery("SELECT to_regclass(:t) IS NOT NULL").bind("t", "app.$table").mapTo(Boolean::class.java).one()

/** Last X-Pending-Rows of the phones bound to the route's assigned users (the confirmation dialog shows it). */
private fun pendingRows(h: Handle, routeId: Long): Int? = h.createQuery(
    "SELECT d.pending_rows_reported FROM app.route_assignment a JOIN app.device_binding b ON b.user_id = a.user_id AND b.status = 'active' JOIN app.device d ON d.id = b.device_id " +
        "WHERE a.route_id = :r AND a.ended_at IS NULL AND d.pending_rows_reported IS NOT NULL ORDER BY d.last_contact_at DESC NULLS LAST LIMIT 1",
).bind("r", routeId).mapTo(Int::class.java).findOne().orElse(null)

/**
 * The dues ledger is append-only. A tombstoned memo is taken off it by ONE `adjustment` (source = the memo) that nets every
 * ledger row of that memo (its due, collections against it, an earlier `memo_void` or supersession, the late-collection give-backs; only a data void's own reversal row is left out), so a memo already
 * voided elsewhere nets to zero and posts nothing. A tombstoned collection whose memo is not tombstoned in this void is
 * reversed on its own. `memo_void` and supersession records are not reversed: the memo's status was set by them and stays.
 */
private fun reverseDues(h: Handle, voided: List<String>, voidUuid: String) {
    val u = voided.map { java.util.UUID.fromString(it) }
    // 1. A tombstoned memo is netted whole: its due, closures, and the collections and give-backs that are tombstoned with it. A collection (and
    //    the give-back it caused) from a day this void does not touch is real cash and stays, so the balance does not depend on whether it synced
    //    before or after the void (it is reversed on its own if its own day is voided later, step 2).
    h.createUpdate(
        """
        INSERT INTO app.due_ledger (outlet_id, business_date, entry_kind, amount_mtk, memo_client_uuid, memo_no, source_client_uuid, note)
        SELECT l.outlet_id, min(l.business_date), 'adjustment', -sum(l.amount_mtk), l.memo_client_uuid, max(l.memo_no), l.memo_client_uuid, 'data void ' || CAST(:v AS text)
        FROM app.due_ledger l WHERE l.memo_client_uuid IN (<u>)
          AND NOT (l.entry_kind = 'adjustment' AND l.note LIKE 'data void %')
          AND NOT (l.entry_kind = 'collection' AND l.source_client_uuid NOT IN (<u>))
          AND NOT (l.entry_kind = 'adjustment' AND l.note = :late AND l.source_client_uuid NOT IN (<u>))
        GROUP BY l.outlet_id, l.memo_client_uuid HAVING sum(l.amount_mtk) <> 0
        ON CONFLICT (source_client_uuid, entry_kind) DO NOTHING
        """.trimIndent(),
    ).bind("v", voidUuid).bind("late", LATE_COLLECTION_NOTE).bindList("u", u).execute()
    // 2. A tombstoned collection whose memo is not tombstoned in this void: the collection and the give-back it caused (same source) are reversed
    //    together by ONE row of its own source (derived from the void and the collection), so neither unique key collides with the give-back row.
    h.createUpdate(
        """
        INSERT INTO app.due_ledger (outlet_id, business_date, entry_kind, amount_mtk, memo_client_uuid, memo_no, source_client_uuid, note)
        SELECT l.outlet_id, min(l.business_date), 'adjustment', -sum(l.amount_mtk), l.memo_client_uuid, max(l.memo_no),
               CAST(md5(CAST(:v AS text) || l.source_client_uuid::text) AS uuid), 'data void ' || CAST(:v AS text)
        FROM app.due_ledger l WHERE l.source_client_uuid IN (<u>) AND (l.entry_kind = 'collection' OR (l.entry_kind = 'adjustment' AND l.note = :late))
          AND (l.memo_client_uuid IS NULL OR l.memo_client_uuid NOT IN (<u>))
        GROUP BY l.outlet_id, l.memo_client_uuid, l.source_client_uuid HAVING sum(l.amount_mtk) <> 0
        ON CONFLICT (source_client_uuid, entry_kind) DO NOTHING
        """.trimIndent(),
    ).bind("v", voidUuid).bind("late", LATE_COLLECTION_NOTE).bindList("u", u).execute()
}

/** `DuesLedger.LATE_COLLECTION` (backend/sync); masterdata does not depend on sync. */
private const val LATE_COLLECTION_NOTE = "late_collection_reopens_closure"

/**
 * Late rows: a record captured before an admin data void of its route-day is refused `voided_by_admin`; one captured after
 * the barrier is accepted (D24-45). The phone is told once and drops it (final, not retryable).
 */
class DataVoidBarrierHandler(override val types: Set<String>) : RecordHandler {
    override fun checkEarly(h: Handle, rec: IngestRecord): RecordRefusal? {
        val route = (rec.envelope["route_id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return null
        val captured = (rec.envelope["captured_at"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        // Shared lock until the record's transaction ends: a void of this route-day waits for in-flight rows, and rows after it see the barrier.
        h.createQuery("SELECT pg_advisory_xact_lock_shared(hashtextextended(:k, 0))").bind("k", "voidday:$route:${rec.businessDate}").mapTo(String::class.java).findOne()
        val hit = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.route_day_void_barrier WHERE route_id = :r AND business_date = :d AND :c < barrier_at AND affected->>'scope' <> 'web_entry')")
            .bind("r", route).bind("d", rec.businessDate).bind("c", OffsetDateTime.ofInstant(captured, ZoneOffset.UTC)).mapTo(Boolean::class.java).one()
        return if (hit) RecordRefusal(RecordOutcomeCode.VOIDED_BY_ADMIN, "route-day voided by an administrator after this row was captured") else null
    }
}
