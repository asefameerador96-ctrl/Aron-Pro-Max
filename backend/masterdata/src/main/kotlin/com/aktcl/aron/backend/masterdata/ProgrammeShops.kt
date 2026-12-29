package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.math.BigDecimal
import java.time.LocalDate

// ---------------------------------------------------------------------------------------------------------------------
// PUT /v1/admin/programmes/{id}/shops (contract putProgrammeShops, 1.78.0; D-CAMPAIGN-SHOPS-01): the shop list of a programme as the business keeps it, one row per
// outlet CODE with the slab and, for a campaign or a Super Star, the stick and memo target of a month. One upload enrols the shops and stores their targets.
//  - `dry_run` judges every row and writes nothing: the counts and up to 1,000 problems, each with its row, column and code.
//  - a commit with a problem is refused, unless `skip_errors` leaves those rows out.
//  - the slab is a tier's code or its label, any case; without one the highest tier whose threshold the stick target (or the base target) reaches is taken.
//  - a shop that is already enrolled in the programme's period is corrected in place, never enrolled twice; a shop that is not in the list keeps what it has.
//  - idempotent by `batch_uuid` (app.programme_enrolment_batch), all or nothing, one audit row.
// ---------------------------------------------------------------------------------------------------------------------

private const val MAX_SHOPS = 20_000
private const val MAX_SHOWN = 1_000
private val SHOP_MEMBERS = setOf("outlet_code", "slab", "base_target", "std_target", "memo_target", "month")
private val QTY_RE = Regex("^\\d{1,13}(\\.\\d{1,3})?$")
private val YM_RE = Regex("^\\d{4}-(0[1-9]|1[0-2])$")

private class ShopRow(val i: Int, val code: String?, val slab: String?, val base: BigDecimal?, val std: BigDecimal?, val memo: Int?, val month: LocalDate?)
private class ShopErr(val i: Int, val column: String, val code: String)
private class Tier(val code: String, val label: String, val threshold: BigDecimal?)
private class Ready(val row: ShopRow, val outlet: Long, val tier: String?, val month: LocalDate)
private class Enrolled(val id: Long, val tier: String?, val base: BigDecimal?)

private fun JsonObject.text(k: String): String? = when (val v = this[k]) { null, is JsonNull -> null; is JsonPrimitive -> v.content.trim().ifEmpty { null }; else -> "\u0000" }

private fun readShops(o: JsonObject, errors: MutableList<ShopErr>): List<ShopRow> {
    val a = o["rows"] as? JsonArray ?: adminBad("body.rows", "required")
    if (a.isEmpty() || a.size > MAX_SHOPS) adminBad("body.rows", "out_of_range")
    return a.mapIndexed { i, e ->
        val r = e as? JsonObject ?: adminBad("body.rows[$i]", "not_an_object")
        r.keys.firstOrNull { it !in SHOP_MEMBERS }?.let { adminBad("body.rows[$i].$it", "unknown_member") }
        fun qty(k: String): BigDecimal? = r.text(k)?.let { s -> if (QTY_RE.matches(s)) BigDecimal(s) else { errors += ShopErr(i, k, "invalid"); null } }
        val memo = r.text("memo_target")?.let { s -> s.toIntOrNull()?.takeIf { it in 0..1_000_000 } ?: run { errors += ShopErr(i, "memo_target", "invalid"); null } }
        val month = r.text("month")?.let { s -> if (YM_RE.matches(s)) LocalDate.parse("$s-01") else { errors += ShopErr(i, "month", "invalid"); null } }
        val code = r.text("outlet_code"); if (code == null) errors += ShopErr(i, "outlet_code", "required")
        if (r.text("std_target") != null && r.text("memo_target") == null) errors += ShopErr(i, "memo_target", "required")
        if (r.text("memo_target") != null && r.text("std_target") == null) errors += ShopErr(i, "std_target", "required")
        ShopRow(i, code, r.text("slab"), qty("base_target"), qty("std_target"), memo, month)
    }
}

private fun tierOf(row: ShopRow, tiers: List<Tier>): String? {
    if (row.slab != null) return tiers.firstOrNull { it.code.equals(row.slab, true) || it.label.trim().equals(row.slab, true) }?.code
    val reach = row.std ?: row.base ?: return null
    return tiers.filter { it.threshold != null && it.threshold <= reach }.maxByOrNull { it.threshold!! }?.code
}

internal suspend fun putProgrammeShops(call: ApplicationCall, d: AdminLoyaltyDeps): JsonObject {
    val p = call.loyaltyWriter()
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("batch_uuid", "rows", "dry_run", "skip_errors", "change_reason"))
    val batch = loyaltyRequestUuid(o, "batch_uuid")
    fun flag(k: String) = o[k]?.let { (it as? JsonPrimitive)?.booleanOrNull ?: adminBad("body.$k", "invalid_type") } ?: false
    val dry = flag("dry_run"); val skip = flag("skip_errors")
    val reason = if (dry) null else loyaltyReason(o)
    val errors = ArrayList<ShopErr>()
    val rows = readShops(o, errors)
    val fp = loyaltyFingerprint("shops", id, o)
    return mapDb {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            if (!dry) {
                h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "enrol_batch:$batch").mapTo(String::class.java).findOne()
                h.createQuery("SELECT programme_id, request_fingerprint, row_count, inserted, updated, unchanged FROM app.programme_enrolment_batch WHERE batch_uuid = :b").bind("b", batch)
                    .map { rs, _ -> arrayOf<Any>(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)) }.findOne().orElse(null)?.let { r ->
                        if (r[0] != id || r[1] != fp) throw ApiProblem(ProblemCode.ERR_CONFLICT, "batch_uuid already used for a different batch", errors = listOf(FieldError("body.batch_uuid", "reused")))
                        return@inTransaction result(batch.toString(), r[2] as Int, r[3] as Int, r[4] as Int, r[5] as Int, 0, 0, replayed = true)
                    }
            }
            val prog = h.createQuery("SELECT kind, status, active_from, active_to, current_version_id FROM app.programme WHERE id = :p" + if (dry) "" else " FOR UPDATE").bind("p", id)
                .map { rs, _ -> arrayOf<Any?>(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate::class.java), rs.getObject(4, LocalDate::class.java), rs.getObject(5)) }
                .findOne().orElse(null) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no loyalty programme with this id")
            if (prog[1] == "inactive") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "an ended programme takes no new enrolments")
            val from = prog[2] as LocalDate; val to = prog[3] as LocalDate
            val targets = prog[0] == "campaign" || prog[0] == "superstar"
            val tiers = h.createQuery("SELECT tier_code, label_en, threshold FROM app.programme_version_tier WHERE programme_version_id = :v ORDER BY sort_order").bind("v", prog[4] as Long?)
                .map { rs, _ -> Tier(rs.getString(1), rs.getString(2), rs.getBigDecimal(3)) }.list()
            val outlets = h.createQuery("SELECT code, id FROM app.outlet WHERE code = ANY(:c)").bindArray("c", String::class.java, rows.mapNotNull { it.code }.distinct())
                .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap()
            val bad = errors.mapTo(HashSet()) { it.i }
            fun err(i: Int, column: String, code: String) { errors += ShopErr(i, column, code); bad += i }
            val seen = HashSet<Pair<String, LocalDate>>(); val enrolledBy = HashMap<String, String?>()
            val good = ArrayList<Ready>(rows.size)
            for (r in rows) {
                if (r.code == null || r.i in bad) continue
                val outlet = outlets[r.code]; if (outlet == null) { err(r.i, "outlet_code", "unknown_outlet"); continue }
                val month = r.month ?: from.withDayOfMonth(1)
                if (month < from.withDayOfMonth(1) || month > to) { err(r.i, "month", "outside_period"); continue }
                if (r.std != null && !targets) { err(r.i, "std_target", "no_targets_here"); continue }
                val tier = tierOf(r, tiers)
                if (tier == null && r.slab != null && tiers.isNotEmpty()) { err(r.i, "slab", "unknown_tier"); continue }
                if (!seen.add(r.code to month)) { err(r.i, "outlet_code", "duplicate_row"); continue }
                // The months of a longer campaign may repeat a shop, but a shop has one slab.
                if (r.code in enrolledBy && enrolledBy[r.code] != tier) { err(r.i, "slab", "two_slabs"); continue }
                enrolledBy[r.code] = tier
                good += Ready(r, outlet, tier, month)
            }
            errors.sortWith(compareBy({ it.i }, { it.column }))
            if (!dry && errors.isNotEmpty() && !skip)
                throw ApiProblem(ProblemCode.ERR_VALIDATION, "${bad.size} rows cannot be loaded", errors = errors.take(MAX_SHOWN).map { FieldError("body.rows/${it.i}/${it.column}", it.code) })
            if (!dry && good.isEmpty()) adminBad("body.rows", "no_rows")

            val shops = good.distinctBy { it.outlet }
            val stored = current(h, id, shops, from)
            fun same(s: Ready): Boolean = stored.getValue(s.outlet).let { e -> e.tier == s.tier && (s.row.base == null || (e.base != null && e.base.compareTo(s.row.base) == 0)) }
            val fresh = shops.filter { it.outlet !in stored }; val changed = shops.filter { it.outlet in stored && !same(it) }
            val withTarget = good.filter { it.row.std != null }
            if (!dry) {
                enrol(h, id, fresh, from, p.userId); correct(h, changed, stored)
                if (withTarget.isNotEmpty()) {
                    h.createUpdate("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES (:u, decode(:h, 'hex'), :n, :by)")
                        .bind("u", batch).bind("h", fp).bind("n", withTarget.size).bind("by", p.userId).execute()
                    h.createUpdate(
                        """INSERT INTO app.outlet_campaign_target (programme_id, month, outlet_id, std_target, memo_target, batch_uuid, updated_by)
                           SELECT :p, m, o, s, t, :u, :by FROM unnest(CAST(:m AS date[]), CAST(:o AS bigint[]), CAST(:s AS numeric[]), CAST(:t AS int[])) x(m, o, s, t)
                           ON CONFLICT (programme_id, month, outlet_id) DO UPDATE SET std_target = EXCLUDED.std_target, memo_target = EXCLUDED.memo_target, batch_uuid = EXCLUDED.batch_uuid,
                             updated_by = EXCLUDED.updated_by, updated_at = now()""",
                    ).bind("p", id).bind("u", batch).bind("by", p.userId).bindArray("m", String::class.java, withTarget.map { it.month.toString() })
                        .bindArray("o", Long::class.javaObjectType, withTarget.map { it.outlet }).bindArray("s", String::class.java, withTarget.map { it.row.std!!.toPlainString() })
                        .bindArray("t", Int::class.javaObjectType, withTarget.map { it.row.memo!! }).execute()
                }
                val unchanged = shops.size - fresh.size - changed.size
                h.createUpdate("INSERT INTO app.programme_enrolment_batch (batch_uuid, programme_id, request_fingerprint, row_count, inserted, updated, unchanged, reason, actor) VALUES (:b, :p, :fp, :n, :i, :u, :c, :r, :a)")
                    .bind("b", batch).bind("p", id).bind("fp", fp).bind("n", good.size).bind("i", fresh.size).bind("u", changed.size).bind("c", unchanged).bind("r", reason!!).bind("a", p.userId).execute()
                AuditWriter.write(
                    h, p, "programme", id.toString(), "shops", null,
                    auditObj("batch_uuid" to batch.toString(), "rows" to good.size, "inserted" to fresh.size, "updated" to changed.size, "unchanged" to unchanged, "targets" to withTarget.size, "skipped" to bad.size), reason, call.requestId,
                )
            }
            result(batch.toString(), good.size, fresh.size, changed.size, shops.size - fresh.size - changed.size, withTarget.size, bad.size, errors = errors)
        }
    }
}

private fun result(batch: String, rows: Int, inserted: Int, updated: Int, unchanged: Int, targets: Int, skipped: Int, replayed: Boolean = false, errors: List<ShopErr> = emptyList()): JsonObject = buildJsonObject {
    put("batch_uuid", batch); put("rows", rows); put("inserted", inserted); put("updated", updated); put("unchanged", unchanged); put("targets", targets); put("skipped", skipped); put("replayed", replayed)
    put("errors", buildJsonArray { errors.take(MAX_SHOWN).forEach { e -> add(buildJsonObject { put("row", e.i + 1); put("column", e.column); put("code", e.code) }) } })
    put("errors_truncated", errors.size > MAX_SHOWN)
}

/** The enrolment of each shop that touches the programme's period, the newest when there are several. */
private fun current(h: Handle, programme: Long, shops: List<Ready>, from: LocalDate): Map<Long, Enrolled> = h.createQuery(
    "SELECT DISTINCT ON (outlet_id) outlet_id, id, tier_code, base_target FROM app.programme_enrolment WHERE programme_id = :p AND outlet_id = ANY(:o) AND (valid_to IS NULL OR valid_to > :f) ORDER BY outlet_id, valid_from DESC",
).bind("p", programme).bindArray("o", Long::class.javaObjectType, shops.map { it.outlet }).bind("f", from)
    .map { rs, _ -> rs.getLong(1) to Enrolled(rs.getLong(2), rs.getString(3), rs.getBigDecimal(4)) }.list().toMap()

private fun enrol(h: Handle, programme: Long, shops: List<Ready>, from: LocalDate, by: Long) {
    if (shops.isEmpty()) return
    h.createUpdate(
        "INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, base_target, valid_from, created_by) SELECT :p, o, t, b, :f, :by FROM unnest(CAST(:o AS bigint[]), CAST(:t AS text[]), CAST(:b AS numeric[])) x(o, t, b)",
    ).bind("p", programme).bind("f", from).bind("by", by).bindArray("o", Long::class.javaObjectType, shops.map { it.outlet })
        .bindArray("t", String::class.java, shops.map { it.tier }).bindArray("b", String::class.java, shops.map { it.row.base?.toPlainString() }).execute()
}

private fun correct(h: Handle, shops: List<Ready>, stored: Map<Long, Enrolled>) {
    if (shops.isEmpty()) return
    h.createUpdate(
        "UPDATE app.programme_enrolment e SET tier_code = x.t, base_target = coalesce(x.b, e.base_target) FROM unnest(CAST(:i AS bigint[]), CAST(:t AS text[]), CAST(:b AS numeric[])) x(i, t, b) WHERE e.id = x.i",
    ).bindArray("i", Long::class.javaObjectType, shops.map { stored.getValue(it.outlet).id }).bindArray("t", String::class.java, shops.map { it.tier })
        .bindArray("b", String::class.java, shops.map { it.row.base?.toPlainString() }).execute()
}
