package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ResponseJson
import com.aktcl.aron.backend.platform.approval.ApprovalEngine
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.SubmitInput
import com.aktcl.aron.backend.platform.approval.SubmitOutcome
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.put
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// PUT /v1/programmes/astha/targets (contract putAsthaTargets, 1.15.0; lane portal-loyalty-api, train 3, push B): the Astha target upload.
// Idempotent by `batch_uuid` (app.astha_target_batch holds the first counts and a fingerprint of the normalised rows: a replay answers the first
// counts, the same UUID with other rows is 409), all-or-nothing in one transaction, rows validated with indexed pointers, targets never negative
// (the -37,500% bug), `value_target_mtk` integer milli-taka text, the route derived from the outlet on the server, scope from the token only.
// Who may upload: SUPERADMIN and the roles of `cfg.astha.target_entry_roles` (default ADMIN, TSO); a TSO only for outlets of routes in the reach.
// Units: std_target is STD in base units (sticks, pieces) with up to 3 decimals, memo_target a count, value_target_mtk integer milli-taka.
// ---------------------------------------------------------------------------------------------------------------------

class AsthaTargetUploadDeps(
    val db: Database, val reach: ReachResolver, val config: ServerConfig, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM,
    /** D-TARGET-PORTAL-07: the approval engine; null (tests, old wiring) or a direct policy = the upload is written at once, as it always was. */
    val approvals: ApprovalEngine? = null,
)

fun Route.asthaTargetUploadRoutes(d: AsthaTargetUploadDeps) {
    authenticated(d.guard) {
        put("/programmes/astha/targets") { call.respond(putAsthaTargets(call, d)) }
    }
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class AsthaBatchResultOut(
    val batch_uuid: String, val inserted: Int, val updated: Int, val unchanged: Int,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val shops_changed: Int? = null,
)

private const val MAX_ROWS = 50_000
private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
private val STD_RE = Regex("^\\d{1,13}(\\.\\d{1,3})?$")
private val MTK_RE = Regex("^(0|[1-9][0-9]{0,17})$")
private val MONTH_RE = Regex("^(\\d{4})-(0[1-9]|1[0-2])$")

private class TargetRow(val outlet: Long, val brand: Long?, val month: LocalDate, val std: BigDecimal, val memo: Int, val value: Long, val tier: String? = null)

/**
 * Roles that may enter targets: SUPERADMIN always, plus the roles named in `cfg.astha.target_entry_roles`, matched exactly as the contract enum spells them (upper case).
 * A malformed, missing or empty list FAILS CLOSED: SUPERADMIN only, never a fallback list (B4 of the Opus pass). Unknown names are ignored.
 */
internal fun asthaEntryRoles(config: ServerConfig): Set<Role> {
    val configured = runCatching { config.value("cfg.astha.target_entry_roles").jsonArray.mapNotNull { e -> Role.entries.firstOrNull { it.wire == e.jsonPrimitive.content } }.toSet() }.getOrNull().orEmpty()
    return configured + Role.SUPERADMIN
}

private fun readTargetRows(o: JsonObject, quarter: AsthaQuarter): List<TargetRow> {
    val a = o["rows"] as? JsonArray ?: adminBad("body.rows", "required")
    if (a.isEmpty() || a.size > MAX_ROWS) adminBad("body.rows", "out_of_range")
    val seen = HashSet<Triple<Long, Long, LocalDate>>()
    val months = quarter.months.map { it.toString().substring(0, 7) }.toSet()
    return a.mapIndexed { i, e ->
        val r = e as? JsonObject ?: adminBad("body.rows[$i]", "not_an_object")
        atElement("body.rows[$i]") {
            r.only(setOf("outlet_id", "brand_id", "month", "std_target", "memo_target", "value_target_mtk", "tier"))
            val outlet = r.id("outlet_id", required = true)!!
            val brand = r.id("brand_id", required = false, nullable = true)
            val monthText = r.str("month", 7, 7, required = true)!!
            if (!MONTH_RE.matches(monthText)) adminBad("body.month", "pattern")
            if (monthText !in months) adminBad("body.month", "outside_quarter")
            val stdText = (r["std_target"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: adminBad("body.std_target", if (r.containsKey("std_target")) "not_a_decimal" else "required")
            if (!STD_RE.matches(stdText)) adminBad("body.std_target", if (stdText.startsWith("-")) "negative" else "not_a_decimal")   // never negative: the -37,500% bug
            val memo = r.int("memo_target", 0, 1_000_000, required = true)!!
            val value = when (val v = r["value_target_mtk"]) {
                null -> 0L
                is JsonNull -> adminBad("body.value_target_mtk", "null_not_allowed")
                else -> {
                    val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: adminBad("body.value_target_mtk", "not_a_string")
                    if (!MTK_RE.matches(s)) adminBad("body.value_target_mtk", if (s.startsWith("-")) "negative" else "not_an_integer")
                    s.toLongOrNull() ?: adminBad("body.value_target_mtk", "out_of_range")
                }
            }
            val month = LocalDate.parse("$monthText-01")
            if (!seen.add(Triple(outlet, brand ?: 0L, month))) adminBad("body.rows[$i]", "duplicate")
            TargetRow(outlet, brand, month, BigDecimal(stdText).setScale(3), memo, value, r.str("tier", 1, 60, required = false)?.trim()?.lowercase())
        }
    }
}

private fun fingerprint(quarter: String, rows: List<TargetRow>, reason: String): String {
    val text = buildString {
        append("astha_targets|").append(quarter).append('|').append(reason.trim())
        rows.map { "${it.outlet}:${it.brand ?: 0}:${it.month}:${it.std.toPlainString()}:${it.memo}:${it.value}${it.tier?.let { t -> ":$t" } ?: ""}" }.sorted().forEach { append('|').append(it) }
    }
    return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

private fun forbidden(msg: String, pointer: String? = null) =
    ApiProblem(ProblemCode.ERR_FORBIDDEN, msg, errors = pointer?.let { listOf(FieldError(it, "out_of_reach")) } ?: emptyList())

/** A sheet names shops and brands by code (`outlet_code`, `brand_code`, contract 1.78.0): each is turned into its id here, and every unknown code is reported with its row. */
private fun asthaIds(h: Handle, o: JsonObject): JsonObject {
    val rows = (o["rows"] as? JsonArray)?.takeIf { it.size <= MAX_ROWS } ?: return o
    fun codes(k: String) = rows.mapNotNull { ((it as? JsonObject)?.get(k) as? JsonPrimitive)?.takeIf { v -> v.isString }?.content?.trim() }.distinct()
    val outletCodes = codes("outlet_code"); val brandCodes = codes("brand_code")
    if (outletCodes.isEmpty() && brandCodes.isEmpty()) return o
    fun ids(sql: String, c: List<String>) = h.createQuery(sql).bindArray("c", String::class.java, c).map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
    val outlets = ids("SELECT code, id FROM app.outlet WHERE code = ANY(:c)", outletCodes)
    // Many brands carry no code, so a brand is known by its name too, in any case. A name of two brands is not a name.
    val brands = ids(
        "SELECT x.c, min(b.id) FROM unnest(CAST(:c AS text[])) AS x(c) JOIN app.product_node b ON b.level = 'brand' AND (lower(b.code) = lower(x.c) OR lower(b.name) = lower(x.c)) GROUP BY x.c HAVING count(*) = 1", brandCodes,
    )
    val errors = ArrayList<FieldError>()
    val out = rows.mapIndexed { i, e ->
        val r = e as? JsonObject ?: return@mapIndexed e
        val m = LinkedHashMap(r)
        for ((from, to, known) in listOf(Triple("outlet_code", "outlet_id", outlets), Triple("brand_code", "brand_id", brands))) {
            val v = m.remove(from) ?: continue
            if (to in m) { errors += FieldError("body.rows/$i/$from", "two_names"); continue }
            val c = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (c.isNullOrEmpty()) { if (from == "outlet_code") errors += FieldError("body.rows/$i/$from", "required"); continue }
            known[c]?.let { m[to] = JsonPrimitive(it) } ?: run { errors += FieldError("body.rows/$i/$from", if (from == "outlet_code") "unknown_outlet" else "unknown_brand") }
        }
        JsonObject(m)
    }
    if (errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "the sheet names shops or brands that do not exist", errors = errors.take(1_000))
    return JsonObject(o + ("rows" to JsonArray(out)))
}

/** Subject type key of the Astha target upload in the approval engine. */
const val ASTHA_TARGET_SUBJECT = "astha_target_upload"

/** outlet id to (route id, zone id), judged by [inScope]: an unknown outlet is a 400, an outlet outside the territory a 403 (pointer per row). */
private fun asthaRoutes(h: Handle, rows: List<TargetRow>, inScope: (Long, Long) -> Boolean): Map<Long, Pair<Long, Long>> {
    val outlets = rows.map { it.outlet }.distinct()
    val route = h.createQuery("SELECT o.id, o.route_id, r.zone_id FROM app.outlet o JOIN app.route r ON r.id = o.route_id WHERE o.id IN (<ids>)").bindList("ids", outlets)
        .map { rs, _ -> rs.getLong(1) to (rs.getLong(2) to rs.getLong(3)) }.list().toMap()
    rows.forEachIndexed { i, r ->
        val (routeId, zoneId) = route[r.outlet] ?: adminBad("body.rows[$i].outlet_id", "not_found")
        if (!inScope(routeId, zoneId)) throw forbidden("outlet ${r.outlet} is not in your territory", "body.rows[$i].outlet_id")
    }
    return route
}

private fun asthaBrands(h: Handle, rows: List<TargetRow>) {
    val brands = rows.mapNotNull { it.brand }.distinct()
    if (brands.isEmpty()) return
    val known = h.createQuery("SELECT id FROM app.product_node WHERE level = 'brand' AND id IN (<ids>)").bindList("ids", brands).mapTo(Long::class.java).list().toSet()
    rows.forEachIndexed { i, r -> if (r.brand != null && r.brand !in known) adminBad("body.rows[$i].brand_id", "not_a_brand") }
}

/**
 * The Astha category of the listed shops (contract 1.79.0, D-ASTHA-LIST-02): outlet id to the sub-channel of its `tier`. An unknown tier, or two tiers for one shop, is a 400 that names the row.
 * A list without tiers changes no shop.
 */
private fun asthaTiers(h: Handle, rows: List<TargetRow>): Map<Long, Long> {
    if (rows.none { it.tier != null }) return emptyMap()
    val known = h.createQuery("SELECT id, lower(code) AS c, lower(name) AS n FROM app.sub_channel WHERE channel = 'Astha' AND status = 'active'")
        .map { rs, _ -> listOf(rs.getString("c") to rs.getLong("id"), rs.getString("n") to rs.getLong("id")) }.list().flatten().toMap()
    val out = HashMap<Long, Long>()
    val errors = ArrayList<FieldError>()
    rows.forEachIndexed { i, r ->
        val tier = r.tier ?: return@forEachIndexed
        val id = known[tier]
        if (id == null) errors += FieldError("body.rows/$i/tier", "unknown_category") else if (out.getOrPut(r.outlet) { id } != id) errors += FieldError("body.rows/$i/tier", "two_categories")
    }
    if (errors.isNotEmpty()) throw ApiProblem(ProblemCode.ERR_VALIDATION, "the list names an Astha category that does not exist, or two for one shop", errors = errors.take(1_000))
    return out
}

private const val ASTHA_SHOPS = "app.outlet o JOIN unnest(CAST(:o AS bigint[]), CAST(:s AS bigint[])) AS x(outlet_id, sub_channel_id) ON x.outlet_id = o.id " +
    "WHERE o.status <> 'merged' AND (o.channel, o.sub_channel_id) IS DISTINCT FROM ('Astha', x.sub_channel_id)"

private fun asthaShopsToChange(h: Handle, tiers: Map<Long, Long>): Int = if (tiers.isEmpty()) 0 else h.createQuery("SELECT count(*) FROM $ASTHA_SHOPS")
    .bindArray("o", Long::class.javaObjectType, tiers.keys.toList()).bindArray("s", Long::class.javaObjectType, tiers.values.toList()).mapTo(Int::class.java).one()

/** Makes each listed shop an Astha shop of its category; the class history of the outlet keeps the old channel and category for the days before. Locked in id order. */
private fun asthaActivate(h: Handle, tiers: Map<Long, Long>, by: Long): Int = if (tiers.isEmpty()) 0 else h.createUpdate(
    "WITH c AS (SELECT o.id, x.sub_channel_id FROM $ASTHA_SHOPS ORDER BY o.id FOR UPDATE OF o) UPDATE app.outlet t SET channel = 'Astha', sub_channel_id = c.sub_channel_id, updated_by = :by FROM c WHERE t.id = c.id",
).bindArray("o", Long::class.javaObjectType, tiers.keys.toList()).bindArray("s", Long::class.javaObjectType, tiers.values.toList()).bind("by", by).execute()

/** The Astha programme the rows bind to: exactly one active in the quarter binds; none or several leave the rows programme-less (the bundle reads by route and month), which the preview reports. */
private fun asthaProgramme(h: Handle, quarter: AsthaQuarter): Pair<Long?, String> {
    val programmes = h.createQuery("SELECT id FROM app.programme WHERE kind = 'astha' AND status = 'active' AND active_from <= :last AND active_to >= :first ORDER BY id LIMIT 2")
        .bind("first", quarter.months.first()).bind("last", quarter.months.last().plusMonths(1).minusDays(1)).mapTo(Long::class.java).list()
    return programmes.singleOrNull() to when (programmes.size) { 0 -> "none"; 1 -> "single"; else -> "ambiguous" }
}

private const val ASTHA_INP = "SELECT * FROM unnest(CAST(:months AS date[]), CAST(:routes AS bigint[]), CAST(:outlets AS bigint[]), CAST(:brands AS bigint[]), CAST(:std AS numeric[]), CAST(:memo AS int[]), CAST(:val AS bigint[])) " +
    "AS t(month, route_id, outlet_id, brand0, std_target, memo_target, value_target_mtk)"

private fun <Q : org.jdbi.v3.core.statement.SqlStatement<Q>> Q.bindAsthaRows(rows: List<TargetRow>, route: Map<Long, Pair<Long, Long>>): Q =
    bindArray("months", String::class.java, rows.map { it.month.toString() }).bindArray("routes", Long::class.javaObjectType, rows.map { route.getValue(it.outlet).first })
        .bindArray("outlets", Long::class.javaObjectType, rows.map { it.outlet }).bindArray("brands", Long::class.javaObjectType, rows.map { it.brand ?: 0L })
        .bindArray("std", String::class.java, rows.map { it.std.toPlainString() }).bindArray("memo", Int::class.javaObjectType, rows.map { it.memo }).bindArray("val", Long::class.javaObjectType, rows.map { it.value })

/** (inserted, updated) against the rows stored now; the rest is unchanged. */
private fun asthaCounts(h: Handle, rows: List<TargetRow>, route: Map<Long, Pair<Long, Long>>): Pair<Int, Int> = h.createQuery(
    "WITH inp AS ($ASTHA_INP) SELECT count(*) FILTER (WHERE a.id IS NULL), " +
        "count(*) FILTER (WHERE a.id IS NOT NULL AND (a.route_id <> i.route_id OR a.std_target <> i.std_target OR a.memo_target <> i.memo_target OR a.value_target_mtk <> i.value_target_mtk)) " +
        "FROM inp i LEFT JOIN app.astha_target a ON a.month = i.month AND coalesce(a.brand_id, 0) = i.brand0 AND a.outlet_id = i.outlet_id",
).bindAsthaRows(rows, route).map { rs, _ -> rs.getInt(1) to rs.getInt(2) }.one()

/** The stored cell of every (month, outlet, brand) of the batch, for the before/after history. */
private fun asthaSnapshot(h: Handle, rows: List<TargetRow>, route: Map<Long, Pair<Long, Long>>): Map<Triple<LocalDate, Long, Long>, JsonObject> = h.createQuery(
    "WITH inp AS ($ASTHA_INP) SELECT a.month, a.outlet_id, coalesce(a.brand_id, 0), a.std_target, a.memo_target, a.value_target_mtk FROM inp i JOIN app.astha_target a ON a.month = i.month AND coalesce(a.brand_id, 0) = i.brand0 AND a.outlet_id = i.outlet_id",
).bindAsthaRows(rows, route).map { rs, _ ->
    Triple(rs.getDate(1).toLocalDate(), rs.getLong(2), rs.getLong(3)) to TargetPortal.obj("std_target" to rs.getBigDecimal(4).setScale(3).toPlainString(), "memo_target" to rs.getInt(5), "value_target_mtk" to rs.getLong(6).toString())
}.list().toMap()

/** The write itself, shared by the direct path and the apply of an approved request: the upsert, the batch record, the history and the audit row. [makerId] authors the rows; [actor] is the audit actor. */
private fun asthaWrite(h: Handle, actor: AronPrincipal, makerId: Long, batch: UUID, quarterLabel: String, quarter: AsthaQuarter, rows: List<TargetRow>, route: Map<Long, Pair<Long, Long>>, fp: String, reason: String, requestId: String?, lc: LogCtx): AsthaBatchResultOut {
    // Serialise the quarter's batches: the counts below are computed against the rows this transaction is about to write.
    h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "astha_quarter:$quarterLabel").mapTo(String::class.java).findOne()
    asthaBrands(h, rows)
    val programmeId = asthaProgramme(h, quarter).first   // bound only when exactly one Astha programme is active in the quarter; otherwise the row is programme-less (the bundle reads by route and month)
    val n = rows.size
    val tiers = asthaTiers(h, rows)
    val shops = asthaActivate(h, tiers, makerId)
    val before = asthaSnapshot(h, rows, route)
    val counts = asthaCounts(h, rows, route)
    h.createUpdate(
        "INSERT INTO app.astha_target (programme_id, month, route_id, outlet_id, brand_id, std_target, memo_target, value_target_mtk, batch_uuid, created_by) " +
            "SELECT CAST(:prog AS bigint), month, route_id, outlet_id, NULLIF(brand0, 0), std_target, memo_target, value_target_mtk, :batch, :by FROM ($ASTHA_INP) AS x " +
            "ON CONFLICT (month, outlet_id, coalesce(brand_id, 0)) WHERE outlet_id IS NOT NULL DO UPDATE SET route_id = EXCLUDED.route_id, std_target = EXCLUDED.std_target, memo_target = EXCLUDED.memo_target, " +
            "value_target_mtk = EXCLUDED.value_target_mtk, batch_uuid = EXCLUDED.batch_uuid, updated_at = now() " +
            "WHERE app.astha_target.route_id <> EXCLUDED.route_id OR app.astha_target.std_target <> EXCLUDED.std_target OR app.astha_target.memo_target <> EXCLUDED.memo_target OR app.astha_target.value_target_mtk <> EXCLUDED.value_target_mtk",
    ).bind("prog", programmeId as Any?).bind("batch", batch).bind("by", makerId).bindAsthaRows(rows, route).execute()
    val inserted = counts.first; val updated = counts.second; val unchanged = n - inserted - updated
    h.createUpdate(
        "INSERT INTO app.astha_target_batch (batch_uuid, quarter, request_fingerprint, row_count, inserted, updated, unchanged, reason, actor) VALUES (:b, :q, :fp, :n, :i, :u, :c, :r, :a)",
    ).bind("b", batch).bind("q", quarterLabel).bind("fp", fp).bind("n", n).bind("i", inserted).bind("u", updated).bind("c", unchanged).bind("r", reason).bind("a", makerId).execute()
    val after = asthaSnapshot(h, rows, route)
    val codes = h.createQuery("SELECT id, code FROM app.outlet WHERE id IN (<ids>)").bindList("ids", rows.map { it.outlet }.distinct()).map { rs, _ -> rs.getLong(1) to rs.getString(2) }.list().toMap()
    TargetPortal.log(
        h,
        after.map { (k, v) -> TargetPortal.Change("astha", "${codes[k.second]}|${k.third}|${java.time.YearMonth.from(k.first)}", before[k], v, lc.correction(k.first)) },
        batch, lc.requestRowId, makerId, actor.userId, reason, lc.today,
    )
    AuditLog.write(
        h, actor, "astha_target", quarterLabel, "upload", null,
        auditObj("batch_uuid" to batch.toString(), "rows" to n, "inserted" to inserted, "updated" to updated, "unchanged" to unchanged, "shops_changed" to shops), reason, requestId, via = if (actor.isPhone) "api" else "web",
    )
    return AsthaBatchResultOut(batch.toString(), inserted, updated, unchanged, if (tiers.isEmpty()) null else shops)
}

/** Total of the value targets in integer milli-taka, saturating at Long.MAX_VALUE (the value band of an approval policy compares it; it never wraps). */
private fun asthaValue(rows: List<TargetRow>): Long = rows.fold(0L) { a, r -> if (a > Long.MAX_VALUE - r.value) Long.MAX_VALUE else a + r.value }

private suspend fun putAsthaTargets(call: ApplicationCall, d: AsthaTargetUploadDeps): JsonElement {
    val p: AronPrincipal = call.principal
    if (p.role !in asthaEntryRoles(d.config)) throw forbidden("Astha targets are entered by the roles of cfg.astha.target_entry_roles")
    val given = call.bodyObject()
    val o = mapDb { d.db.jdbi.withHandle<JsonObject, Exception> { h -> asthaIds(h, given) } }
    o.only(setOf("batch_uuid", "quarter", "rows", "change_reason", "preview_sha256"))
    val preview = TargetPortal.previewHashOf(o)
    val hash = TargetPortal.contentHash("quarter" to o["quarter"], "rows" to o["rows"])
    val batch = o.str("batch_uuid", 36, 36, required = true)!!.also { if (!UUID_V4.matches(it)) adminBad("body.batch_uuid", "not_a_uuid") }.let(UUID::fromString)
    val quarterLabel = o.str("quarter", 7, 7, required = true)!!
    val startMonth = runCatching { d.config.int("cfg.astha.quarter_start_month") }.getOrDefault(1)
    val quarter = AsthaQuarter.parse(quarterLabel, startMonth) ?: adminBad("body.quarter", "pattern")
    val reason = o.str("change_reason", 10, 500, required = true)!!.trim().also { if (it.length < 10) adminBad("body.change_reason", "length") }
    val rows = readTargetRows(o, quarter)
    val dry = when (call.request.queryParameters["dry_run"]) { null, "false" -> false; "true" -> true; else -> adminBad("query.dry_run", "invalid_value") }
    val fp = fingerprint(quarterLabel, rows, reason)
    val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
    val reach: Reach = d.reach.reach(p.userId, p.role, p.scopeVersion, today)   // every role is judged by its reach (national roles pass BY reach, not by skipping the check)
    val lc = LogCtx(null, TargetPortal.lockAfterStart(d.config), today)
    return mapDb {
        d.db.jdbi.inTransaction<JsonElement, Exception> { h ->
            h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "astha_batch:$batch").mapTo(String::class.java).findOne()
            val route = asthaRoutes(h, rows) { rid, zid -> reach.coversRoute(rid, zid) }
            // The caller's reach is judged BEFORE a replay is answered: a replay never shows counts to someone who may no longer upload these outlets.
            if (!dry) h.createQuery("SELECT request_fingerprint, inserted, updated, unchanged FROM app.astha_target_batch WHERE batch_uuid = :b").bind("b", batch)
                .map { rs, _ -> arrayOf<Any>(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)) }.findOne().orElse(null)?.let { r ->
                    // The FIRST result answers a replay (role and reach were judged above).
                    if (r[0] != fp) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid already used for a different batch", errors = listOf(FieldError("body.batch_uuid", "reused")))
                    return@inTransaction ResponseJson.encodeToJsonElement(AsthaBatchResultOut.serializer(), AsthaBatchResultOut(batch.toString(), r[1] as Int, r[2] as Int, r[3] as Int))
                }
            asthaBrands(h, rows)
            val tiers = asthaTiers(h, rows)
            if (dry) {
                // The preview (D-TARGET-PORTAL-07): the counts the real call would give, and how the rows bind to a programme; nothing is written.
                val (ins, upd) = asthaCounts(h, rows, route)
                val (_, binding) = asthaProgramme(h, quarter)
                return@inTransaction buildJsonObject {
                    put("batch_uuid", batch.toString()); put("dry_run", true); put("inserted", ins); put("updated", upd); put("unchanged", rows.size - ins - upd)
                    put("programme_binding", binding); put("value_target_mtk", asthaValue(rows).toString()); put("content_sha256", hash)
                    if (tiers.isNotEmpty()) put("shops_changed", asthaShopsToChange(h, tiers))
                }
            }
            TargetPortal.requireSamePreview(preview, hash)   // D-TARGET-PORTAL-11: the commit carries exactly the content the preview judged
            val approvals = d.approvals
            if (approvals != null && approvals.requiresApproval(h, ASTHA_TARGET_SUBJECT)) {
                // D-TARGET-PORTAL-07: under a non-direct policy the upload waits as a request; its apply (AsthaTargetUploadSubject) makes the very same write.
                val o2 = approvals.submit(h, p, SubmitInput(batch, ASTHA_TARGET_SUBJECT, batch.toString(), null, JsonObject(o - "preview_sha256"), reason, asthaValue(rows)), call.requestId)
                val sub = o2 as? SubmitOutcome.Submitted
                if (sub != null) {
                    val (ins, upd) = asthaCounts(h, rows, route)
                    return@inTransaction buildJsonObject {
                        put("batch_uuid", batch.toString()); put("inserted", ins); put("updated", upd); put("unchanged", rows.size - ins - upd)
                        put("status", "pending_approval"); put("approval_request_id", sub.request.id); put("approval_request_uuid", sub.request.requestUuid.toString())
                    }
                }
            }
            val out = asthaWrite(h, p, p.userId, batch, quarterLabel, quarter, rows, route, fp, reason, call.requestId, lc)
            ResponseJson.encodeToJsonElement(AsthaBatchResultOut.serializer(), out)
        }
    }
}

/**
 * The approval subject of the Astha target upload (D-TARGET-PORTAL-07): under a non-direct policy `PUT /programmes/astha/targets` validates as before and
 * submits the batch (the request keeps the body); the final approval makes the same write (same tables, same batch record, `created_by` is the maker) in
 * the same transaction as the last decision. The value band of a policy compares the total value target in integer milli-taka.
 */
class AsthaTargetUploadSubject(private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null, private val reach: ReachResolver? = null) : ApprovalSubject {
    override val type: String = ASTHA_TARGET_SUBJECT

    private class Parsed(val quarterLabel: String, val quarter: AsthaQuarter, val rows: List<TargetRow>, val reason: String)

    private fun parsed(payload: JsonElement?): Parsed {
        val o = payload as JsonObject
        val label = (o["quarter"] as JsonPrimitive).content
        val start = runCatching { config?.int("cfg.astha.quarter_start_month") }.getOrNull() ?: 1
        val q = AsthaQuarter.parse(label, start) ?: adminBad("body.quarter", "pattern")
        return Parsed(label, q, readTargetRows(o, q), (o["change_reason"] as JsonPrimitive).content.trim())
    }

    private fun makerScope(request: ApprovalRequestView): (Long, Long) -> Boolean {
        val role = Role.entries.firstOrNull { it.wire == request.makerRole } ?: return { _, _ -> false }
        val r = TargetPortal.makerReach(reach, request.makerUserId, request.makerRole, AdminSupport.today(clock)) ?: return { _, _ -> false }
        return { rid, zid -> r.coversRoute(rid, zid) }
    }

    override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> {
        val rows = parsed(payload).rows
        return h.createQuery("SELECT DISTINCT r.zone_id FROM app.outlet o JOIN app.route r ON r.id = o.route_id WHERE o.id IN (<ids>)").bindList("ids", rows.map { it.outlet }.distinct()).mapTo(Long::class.java).list().toSet()
    }

    override fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject {
        val x = parsed(payload)
        return buildJsonObject {
            put("quarter", x.quarterLabel); put("rows", x.rows.size); put("outlets", x.rows.map { it.outlet }.distinct().size)
            put("total_value_target_mtk", asthaValue(x.rows).toString())
        }
    }

    override fun validateAtDecide(h: Handle, request: ApprovalRequestView) {
        val done = h.createQuery("SELECT EXISTS (SELECT 1 FROM app.astha_target_batch WHERE batch_uuid = :b)").bind("b", AdminSupport.uuid(request.subjectId, "subject_id")).mapTo(Boolean::class.java).one()
        if (done) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the batch was already committed")
        try {
            // D-TARGET-PORTAL-09: the quarter label is read again here, inside the try: a changed cfg.astha.quarter_start_month makes the stored label invalid and is the
            // same 409 as any other change since submitting (it was a 400 from the parse, outside the try).
            val x = parsed(request.payload)
            asthaRoutes(h, x.rows, makerScope(request))
            asthaBrands(h, x.rows)
            asthaTiers(h, x.rows)
        } catch (e: ApiProblem) {
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "the upload is no longer valid or no longer in the maker's territory; submit it again")
        }
    }

    override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
        val batch = AdminSupport.uuid(request.subjectId, "subject_id")
        h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "astha_batch:$batch").mapTo(String::class.java).findOne()
        validateAtDecide(h, request)
        val x = parsed(request.payload)
        val route = asthaRoutes(h, x.rows, makerScope(request))
        asthaWrite(h, actor, request.makerUserId, batch, x.quarterLabel, x.quarter, x.rows, route, fingerprint(x.quarterLabel, x.rows, x.reason), x.reason, null, LogCtx(request.id, TargetPortal.lockAfterStart(config), AdminSupport.today(clock)))
    }
}
